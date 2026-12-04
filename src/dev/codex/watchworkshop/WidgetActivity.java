package dev.codex.watchworkshop;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import dev.codex.watchworkshop.ModuleManagement.Action;
import java.io.IOException;
import java.util.EnumSet;

/**
 * 负一屏小组件：接入状态、接入方案和管理页。
 */
public final class WidgetActivity extends WatchActivity implements ModuleManagement {
    private static final String PAGE_WIDGETS = "widgets";
    private static final String PAGE_PLAN = "wplan";
    private static final String PLUGIN_ID = "dev.owornate.widgets";

    private String page = PAGE_WIDGETS;
    private String host = "";
    private String keep = "";
    private String owner = "";
    private String readError = "";
    private String operationError = "";
    private String notice = "";
    private boolean refreshing;
    private boolean installing;
    private boolean repairing;
    private boolean breenoBusy;
    private boolean openingEditor;
    private boolean changing;
    private final ModuleManagementUi managementUi = new ModuleManagementUi();
    private StatusObservation<WidgetHostManager.Status> observation;
    private PluginManifest widgetPlugin;
    private boolean pluginLoading;

    private final SharedPreferences.OnSharedPreferenceChangeListener runtimeChanged = (store, key) -> {
        if (!destroyed() && "widgets".equals(key)) {
            sync();
            render();
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        observeWhileStarted(RuntimeStateStore.preferences(this), runtimeChanged);
        if (saved != null) {
            page = saved.getString("page", PAGE_WIDGETS);
        }
        sync();
        render();
        refresh(false);
    }

    @Override protected void onStart() {
        super.onStart();
        sync();
        loadWidgetPlugin();
        render();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("page", page);
    }

    @Override public void onBackPressed() {
        if (PAGE_PLAN.equals(page)) {
            if (installing) return;
            page = PAGE_WIDGETS;
            render();
            return;
        }
        super.onBackPressed();
    }

    private boolean on() { return "installed".equals(host) || "ready".equals(host); }
    private boolean installed() { return on() || "disabled".equals(host) || "update".equals(host); }
    private boolean known() { return !host.isEmpty(); }
    private boolean confirmed() { return observation != null && observation.confirmedAt > 0; }
    private boolean failed() { return !readError.isEmpty(); }
    private boolean available() {
        return "available".equals(host) && confirmed() && observation.error.isEmpty() && !failed();
    }
    private boolean busy() { return installing || repairing || breenoBusy || changing || openingEditor; }
    private boolean removable() { return installed() && "own".equals(owner); }

    private void sync() {
        observation = RuntimeStateStore.widgets(this);
        host = observation.value == null ? "" : observation.value.host;
        keep = observation.value == null ? "" : observation.value.keep;
        owner = observation.value == null ? "" : observation.value.owner;
        readError = observation.error;
    }

    private void loadWidgetPlugin() {
        if (pluginLoading) return;
        pluginLoading = true;
        Context app = getApplicationContext();
        inBackground(DeviceQueues.LOCAL,
                () -> ExternalPlugins.repository(app).load(PLUGIN_ID), (plugin, problem) -> {
            pluginLoading = false;
            if (problem == null) widgetPlugin = plugin;
            render();
        });
    }

    private ModuleManagementUi.PackageInfo packageInfo() {
        final PluginManifest plugin = widgetPlugin;
        if (plugin == null) return null;
        return new ModuleManagementUi.PackageInfo(plugin.versionName,
                () -> startActivity(new Intent(this, UpdateActivity.class).putExtra("pluginId", plugin.id)),
                () -> startActivity(PluginActivity.managementIntent(this, plugin.id)));
    }

    private String statusText() {
        if (failed()) return on() ? "缓存：" + shortState() : readError;
        if (refreshing && host.isEmpty()) return "读取中…";
        if (host.isEmpty()) return "未同步";
        if (!confirmed()) return "缓存：" + shortState();
        return shortState();
    }

    private String shortState() {
        if ("ready".equals(host)) return "shared".equals(owner) ? "已接入 · 共享" : "已接入";
        if ("installed".equals(host)) return "已接入 · 未就绪";
        if ("disabled".equals(host)) return "已停用";
        if ("update".equals(host)) return "可更新";
        if ("available".equals(host)) return "未接入";
        if ("setup".equals(host)) return "需电脑初始化";
        if ("conflict".equals(host)) return "组件冲突";
        return "未同步";
    }

    @Override public String moduleTitle() { return "负一屏小组件"; }

    @Override public ModuleManagement.State managementState() {
        EnumSet<Action> actions = EnumSet.of(Action.REFRESH);
        Boolean enabled = on() ? Boolean.TRUE : "disabled".equals(host) || "available".equals(host)
                ? Boolean.FALSE : null;
        String limitation = "";
        if (available() && ("own".equals(owner) || "shared".equals(owner))) actions.add(Action.INSTALL);
        if (installed()) {
            if ("own".equals(owner)) {
                actions.add(Action.UNINSTALL);
                if ("update".equals(host)) actions.add(Action.UPDATE);
                else {
                    actions.add(Action.ENABLE);
                    actions.add(Action.DISABLE);
                    actions.add(Action.RECONNECT);
                }
            } else if ("shared".equals(owner)) {
                actions.add(Action.RECONNECT);
                limitation = "共享环境不可单独启停或卸载";
            } else limitation = "组件来源未知，请刷新";
        } else if ("setup".equals(host)) limitation = "请先电脑初始化";
        else if ("conflict".equals(host)) limitation = "组件冲突，检查环境";
        String status = failed() ? known() ? "缓存：" + shortState() : "未同步" : statusText();
        return new ModuleManagement.State(installed(), enabled, confirmed(),
                busy() || refreshing, status, readError, operationError, notice,
                limitation, actions);
    }

    @Override public String uninstallMessage() {
        return "移除小组件并重载表盘，保留卡片配置";
    }

    @Override public void executeManagement(Action action) {
        switch (action) {
            case REFRESH: refresh(true); break;
            case INSTALL:
            case RECONNECT:
                page = PAGE_PLAN;
                render();
                break;
            case ENABLE: setWidgetEnabled(true); break;
            case DISABLE: setWidgetEnabled(false); break;
            case UPDATE: update(); break;
            case UNINSTALL: uninstall(); break;
            default: break;
        }
    }

    private static String describe(Exception e, String fallback) {
        return e instanceof IOException && e.getMessage() != null ? e.getMessage() : fallback;
    }

    private String operationErrorOf(Exception e) {
        return describe(e, "操作未完成，请重试");
    }

    private void beginOperation() {
        sync();
        operationError = "";
        notice = "";
    }

    private void refresh(boolean force) {
        if (destroyed()) return;
        sync();
        if (busy() || refreshing) return;
        if (!force && observation.fresh(System.currentTimeMillis(), MainActivity.FRESH_MS)) return;
        refreshing = true;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.WIDGETS, () -> WidgetHostManager.check(app), (status, problem) -> {
            refreshing = false;
            sync();
            if (problem != null && readError.isEmpty()) readError = describe(problem, "读取失败，请检查管理器首次授权");
            render();
        });
    }

    private static String installNotice(String host, String keep) {
        if (!"ready".equals(host)) return "表盘未就绪，去编辑页查看或重接";
        if ("added".equals(keep)) return "已接入，白名单重启生效";
        if ("missing".equals(keep) || "unavailable".equals(keep)) return "已接入，未加后台白名单";
        return "已接入，去负一屏编辑页添加卡片";
    }

    private void install() {
        if (destroyed() || busy()) return;
        if (!managementState().can(installed() ? Action.RECONNECT : Action.INSTALL)) return;
        beginOperation();
        installing = true;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.WIDGETS, () -> WidgetHostManager.install(app), (status, problem) -> {
            installing = false;
            sync();
            if (problem == null) notice = installNotice(host, keep);
            else operationError = operationErrorOf(problem);
            page = PAGE_WIDGETS;
            render();
            returnAfterLauncherReload();
        });
    }

    private void repairBackground() {
        if (destroyed() || busy()) return;
        beginOperation();
        repairing = true;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.WIDGETS, () -> WidgetHostManager.repairBackground(app), (status, problem) -> {
            repairing = false;
            sync();
            if (problem == null) {
                notice = "added".equals(keep) ? "已加白名单，重启生效" : "后台白名单已开启";
            } else {
                operationError = operationErrorOf(problem);
            }
            render();
        });
    }

    private void setWidgetEnabled(boolean enabled) {
        if (destroyed() || busy() || !removable()) return;
        if (!managementState().can(enabled ? Action.ENABLE : Action.DISABLE)) return;
        beginOperation();
        changing = true;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.WIDGETS, () -> WidgetHostManager.setEnabled(app, enabled),
                (status, problem) -> {
                    changing = false;
                    sync();
                    if (problem == null) notice = enabled ? "已启用" : "已停用，配置保留";
                    else operationError = operationErrorOf(problem);
                    render();
                    returnAfterLauncherReload();
                });
    }

    private void update() {
        if (destroyed() || busy()) return;
        if (!managementState().can(Action.UPDATE)) return;
        beginOperation();
        changing = true;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.WIDGETS, () -> WidgetHostManager.update(app),
                (status, problem) -> {
                    changing = false;
                    sync();
                    if (problem == null) notice = "组件已更新";
                    else operationError = operationErrorOf(problem);
                    render();
                    returnAfterLauncherReload();
                });
    }

    private void uninstall() {
        if (destroyed() || busy() || !removable()) return;
        if (!managementState().can(Action.UNINSTALL)) return;
        beginOperation();
        changing = true;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.WIDGETS, () -> WidgetHostManager.uninstall(app),
                (status, problem) -> {
                    changing = false;
                    sync();
                    if (problem == null) notice = "已卸载，配置保留";
                    else operationError = operationErrorOf(problem);
                    render();
                    returnAfterLauncherReload();
                });
    }

    private boolean breenoHidden() {
        try {
            return Settings.System.getInt(getContentResolver(), "codex_qc_hide_breeno", 0) == 1;
        } catch (Exception e) {
            return false;
        }
    }

    private void setBreeno(boolean hide) {
        if (destroyed() || busy()) return;
        beginOperation();
        breenoBusy = true;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.WIDGETS, () -> {
            WidgetHostManager.breeno(app, hide);
            return null;
        }, (unused, problem) -> {
            breenoBusy = false;
            sync();
            if (problem != null) operationError = operationErrorOf(problem);
            render();
        });
    }

    private void openEditor() {
        if (destroyed() || busy()) return;
        beginOperation();
        openingEditor = true;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.WIDGETS, () -> {
            WidgetHostManager.openEditor(app);
            return null;
        }, (unused, problem) -> {
            openingEditor = false;
            if (problem != null) operationError = operationErrorOf(problem);
            render();
        });
    }

    private void render() {
        rebuild("widgets:" + page, () -> {
            if (PAGE_PLAN.equals(page)) {
                ui.header(installed() ? "重新接入" : "接入方案", false, this::onBackPressed, null);
                plan();
                return;
            }
            ModuleManagementUi.header(ui, this::onBackPressed, this);
            manage();
        });
    }

    private void plan() {
        boolean again = installed();
        ui.hero("layers", again ? "重新接入" : "接入负一屏", "启用原生卡片宿主，保留原配置", "");
        ui.note("表盘将重载一次，会短暂黑屏。", "warning");
        if (installing) ui.note("接入中…");
        ui.button(again ? "重新接入" : "接入", true,
                managementState().can(again ? Action.RECONNECT : Action.INSTALL), this::install);
        ui.button("取消", false, !busy(), this::onBackPressed);
    }

    private void manage() {
        ModuleManagementUi.status(ui, this);
        hostNotes();
        backgroundNotes();
        ui.row("OWOrnate 信息", WidgetCards.infoSummary(this), "info",
                () -> startActivity(new Intent(this, OWOrnateWidgetSettingsActivity.class)));
        ui.row("倒计时", WidgetCards.countdownSummary(this), "clock",
                () -> startActivity(new Intent(this, CountdownSettingsActivity.class)));
        ui.row("课表", WidgetCards.timetableSummary(this), "book",
                () -> startActivity(new Intent(this, TimetableSettingsActivity.class)));
        ui.title("卡片");
        ui.caption("同类卡片共用一份配置");
        ui.button(openingEditor ? "打开中…" : "系统卡片编辑页", false,
                on() && !busy() && !failed(), this::openEditor);
        if (on()) breenoSection();
        managementUi.section(ui, this, this::render, packageInfo());
    }

    private void hostNotes() {
        if ("installed".equals(host)) {
            ui.note("表盘未就绪，找不到卡片请重新接入");
        } else if ("update".equals(host)) {
            ui.note("组件有更新", "warning");
        } else if ("setup".equals(host)) {
            ui.row("首次设置", "", "book",
                    () -> startActivity(SettingsActivity.intent(this, SettingsActivity.SECTION_GUIDE)));
        } else if ("conflict".equals(host)) {
            ui.row("运行环境", "", "shield",
                    () -> startActivity(SettingsActivity.intent(this, SettingsActivity.SECTION_CHECK)));
        }
    }

    private void backgroundNotes() {
        if (on() && ("missing".equals(keep) || "unavailable".equals(keep))) {
            boolean missing = "missing".equals(keep);
            ui.note(missing
                    ? "未加后台白名单，息屏可能停更"
                    : "无法读取后台白名单", "warning");
            ui.button(missing ? "加入白名单" : "重试", true, !busy(), this::repairBackground);
            if (repairing) ui.note("处理中…");
        }
        if (WidgetHostManager.keepPendingReboot(this)) {
            ui.note("已加白名单，重启手表生效", "warning");
        }
    }

    private void breenoSection() {
        ui.title("负一屏");
        boolean hidden = breenoHidden();
        ui.toggle("隐藏小布助手", hidden ? "已隐藏" : "显示中",
                hidden, () -> setBreeno(!breenoHidden()));
        if (breenoBusy) ui.note("应用中…");
    }
}
