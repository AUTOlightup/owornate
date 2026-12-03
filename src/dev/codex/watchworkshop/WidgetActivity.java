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
        if (failed()) return on() ? "上次已接入 · 本次读取失败" : readError;
        if (refreshing && host.isEmpty()) return "正在读取…";
        if (host.isEmpty()) return "状态待确认";
        if (!confirmed()) return "上次：" + shortState();
        if (on()) return shortState();
        if ("disabled".equals(host)) return "已安装 · 已停用";
        if ("update".equals(host)) return "已安装 · 可更新";
        if ("available".equals(host)) return "未接入";
        if ("setup".equals(host)) return "首次使用需要部署管理器";
        if ("conflict".equals(host)) return "已有运行组件不兼容";
        return "状态待确认";
    }

    private String shortState() {
        if ("ready".equals(host)) return "shared".equals(owner) ? "已接入 · 共享组件" : "已接入";
        if ("installed".equals(host)) return "已接入（表盘加载未确认）";
        if ("disabled".equals(host)) return "已安装 · 已停用";
        if ("update".equals(host)) return "已安装 · 可更新";
        if ("setup".equals(host)) return "首次使用需要部署管理器";
        if ("conflict".equals(host)) return "已有运行组件不兼容";
        return "未接入";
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
                limitation = "共享运行组件没有小组件独立开关，不能单独启停或卸载；卡片配置保留。";
            } else limitation = "运行组件来源尚未确认，请重新读取状态。";
        } else if ("setup".equals(host)) limitation = "请先完成管理器首次部署。";
        else if ("conflict".equals(host)) limitation = "已有运行组件不兼容，请检查运行环境。";
        String status = failed() ? known() ? "上次：" + shortState() : "状态待确认" : statusText();
        return new ModuleManagement.State(installed(), enabled, confirmed(),
                busy() || refreshing, status, readError, operationError, notice,
                limitation, actions);
    }

    @Override public String uninstallMessage() {
        return "只移除小组件功能，保留管理器、莫奈和录屏及卡片配置；表盘会重新加载一次。";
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
        String lead = "ready".equals(host) ? "已接入，表盘已重新加载。" : "接入文件已安装，表盘加载未确认。";
        if ("added".equals(keep)) return lead + "已加入后台更新白名单，重启一次手表后生效。到负一屏的编辑页添加卡片。";
        if ("missing".equals(keep) || "unavailable".equals(keep)) return lead + "后台保活未完成，请在管理页点“修复后台更新”。";
        return lead + "到负一屏的编辑页添加卡片。";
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
                notice = "added".equals(keep) ? "后台保活已加入白名单，重启一次手表后生效。" : "后台保活已开启。";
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
                    if (problem == null) notice = enabled ? "小组件功能已启用。" : "小组件功能已停用，卡片配置保留。";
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
                    if (problem == null) notice = "小组件运行组件已更新，原有启停状态已保留。";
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
                    if (problem == null) notice = "小组件功能已卸载，已添加的卡片设置数据保留。";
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
        ui.hero("layers", again ? "重新接入" : "接入负一屏", "让原生负一屏能添加 OWOrnate 的卡片", "");
        if ("shared".equals(owner)) {
            ui.value("本次操作", "检查现有共享 v13，必要时替换并在替换前保留原 Hook 备份；然后重新加载表盘");
        } else if (again) {
            ui.value("本次操作", "检查本包独立运行组件，启用小组件并重新加载表盘；保留现有设置");
        } else {
            ui.value("本次操作", "准备本包独立运行组件，先保存为停用再启用小组件；保留现有设置");
        }
        if (on() && ("missing".equals(keep) || "unavailable".equals(keep))) {
            ui.value("后台更新", "白名单缺失时一并修复");
        }
        ui.value("不会改动", "应用数据、莫奈取色和其他已安装应用");
        ui.note("表盘会重新加载一次，屏幕可能短暂黑屏。", "warning");
        if (installing) ui.note("正在接入，请稍候，不要退出…");
        ui.button(again ? "重新接入" : "接入并重新加载表盘", true,
                managementState().can(again ? Action.RECONNECT : Action.INSTALL), this::install);
        ui.button("暂不接入", false, !busy(), this::onBackPressed);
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
        ui.title("添加或移除卡片");
        ui.note("在负一屏的编辑页添加或移除卡片，点卡片本身可以再次设置。每类卡片只有一份设置，同类卡片共用。");
        ui.button(openingEditor ? "正在打开…" : "打开系统卡片编辑页", false,
                on() && !busy() && !failed(), this::openEditor);
        if (on()) breenoSection();
        managementUi.section(ui, this, this::render, packageInfo());
    }

    private void hostNotes() {
        if ("installed".equals(host)) {
            ui.note("已接入 · 表盘加载状态未确认。负一屏里找不到卡片时，可在页底重新接入。");
        } else if ("update".equals(host)) {
            ui.note("现有小组件运行文件需要更新。更新会保留功能启停状态。", "warning");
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
            ui.note("missing".equals(keep)
                    ? "后台更新白名单未加入，息屏后卡片可能停止更新。"
                    : "无法确认后台更新白名单，请检查系统权限后重试。", "warning");
            ui.button("修复后台更新", true, !busy(), this::repairBackground);
            if (repairing) ui.note("正在修复后台更新…");
        }
        if (WidgetHostManager.keepPendingReboot(this)) {
            ui.note("已加入系统后台白名单。重启一次手表后，卡片在息屏后也会自动更新。", "warning");
        }
    }

    private void breenoSection() {
        ui.title("负一屏外观");
        boolean hidden = breenoHidden();
        ui.toggle("隐藏小布助手", hidden ? "负一屏不再显示小布那一行" : "负一屏顶部保留小布那一行",
                hidden, () -> setBreeno(!breenoHidden()));
        if (breenoBusy) ui.note("正在应用，下次打开负一屏生效…");
        else ui.note("隐藏后，下面的卡片会顶上来；需要小布时随时可以打开。");
    }
}
