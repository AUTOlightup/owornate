package dev.codex.watchworkshop;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;
import dev.codex.watchworkshop.ModuleManagement.Action;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 插件主设置页（shell-v1 / 第三方 launcher-v1）及官方三件套/app-v1 的包详情与移除页（managementOnly=true）。
 */
public final class PluginActivity extends WatchActivity implements ModuleManagement {
    private ModuleManagementUi managementUi = new ModuleManagementUi();
    private PluginRepository repository;
    private PluginManifest manifest;
    private Map<String, String> config = new LinkedHashMap<>();
    private String selected = "", setting = "";
    private String error = "", operationError = "", notice = "";
    private String importError = "";
    private boolean busy, confirmed;
    private boolean managementOnly;
    private boolean descriptionExpanded, managementExpanded, technicalExpanded;
    private boolean configurationLoaded;
    private Boolean enabled;
    private LauncherPlugins.Snapshot launcherState;

    private boolean launcher() { return manifest != null && manifest.runtime.equals("launcher-v1"); }
    private boolean nativeFeature() { return launcher() && !manifest.launcherExtension(); }
    private boolean pagePlugin() { return manifest != null && manifest.app(); }
    private boolean packageOnly() { return nativeFeature() || pagePlugin(); }
    private boolean canConfigure() { return !busy && confirmed; }

    static Intent managementIntent(Context context, String id) {
        return new Intent(context, PluginActivity.class)
                .putExtra("pluginId", id)
                .putExtra("managementOnly", true);
    }

    /** 按插件类型路由到唯一的功能设置页。 */
    static Intent settingsIntent(Context context, PluginManifest plugin) {
        if (plugin.app()) return PluginPageActivity.intent(context, plugin.id);
        if (PluginManifest.LAUNCHER_RUNTIME.equals(plugin.runtime) && !plugin.launcherExtension()) {
            String feature = plugin.feature();
            if ("monet".equals(feature)) return new Intent(context, MonetActivity.class);
            if ("widgets".equals(feature)) return new Intent(context, WidgetActivity.class);
            if ("capture".equals(feature)) return new Intent(context, CaptureSetupActivity.class);
        }
        return new Intent(context, PluginActivity.class).putExtra("pluginId", plugin.id);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        repository = ExternalPlugins.repository(this);
        selected = saved == null ? getIntent().getStringExtra("pluginId") : saved.getString("pluginId", "");
        if (selected == null) selected = "";
        if (selected.isEmpty()) {
            finish();
            return;
        }
        managementOnly = saved == null ? getIntent().getBooleanExtra("managementOnly", false)
                : saved.getBoolean("managementOnly");
        if (saved != null) {
            setting = saved.getString("setting", "");
            descriptionExpanded = saved.getBoolean("descriptionExpanded");
            managementExpanded = saved.getBoolean("managementExpanded");
            technicalExpanded = saved.getBoolean("technicalExpanded");
        }
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!busy && !selected.isEmpty()) load();
    }

    @Override protected void onSaveInstanceState(Bundle saved) {
        super.onSaveInstanceState(saved);
        saved.putString("pluginId", selected);
        saved.putString("setting", setting);
        saved.putBoolean("managementOnly", managementOnly);
        saved.putBoolean("descriptionExpanded", descriptionExpanded);
        saved.putBoolean("managementExpanded", managementExpanded);
        saved.putBoolean("technicalExpanded", technicalExpanded);
    }

    @Override public void onBackPressed() {
        if (busy) return;
        if (!setting.isEmpty()) {
            setting = "";
            render();
            return;
        }
        super.onBackPressed();
    }

    private void load() {
        busy = true;
        configurationLoaded = false;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.LOCAL, () -> {
            String storedImportError = ExternalPlugins.importFailure(app, selected, "");
            return PluginImportState.load(repository, selected, "", storedImportError);
        }, (result, problem) -> {
            busy = false;
            if (problem != null) {
                error = message(problem);
                confirmed = false;
                render();
                return;
            }
            manifest = result.manifest;
            importError = result.importError;
            if (PluginImportState.shouldRedirect(packageOnly(), managementOnly, null, importError)) {
                startActivity(settingsIntent(this, manifest));
                finish();
                return;
            }
            if (manifest != null) {
                config = result.config;
                configurationLoaded = true;
            }
            error = result.pendingError;
            render();
            if (manifest != null) {
                if (launcher()) runLauncher(Action.REFRESH);
                else run("status", null);
            }
        });
    }

    @Override public String moduleTitle() { return manifest == null ? "本地插件" : manifest.name; }

    @Override public State managementState() {
        if (launcher()) {
            EnumSet<Action> actions = launcherState == null ? EnumSet.of(Action.REFRESH) : launcherState.actions();
            if (nativeFeature()) {
                actions.retainAll(EnumSet.of(Action.REFRESH, Action.UNINSTALL));
            }
            return new State(true, launcherState == null ? null : launcherState.enabled, confirmed, busy,
                    launcherState == null ? "载荷已导入 · 部署状态待确认" : launcherState.text,
                    error, operationError, notice, launcherState == null ? ""
                            : "shared".equals(launcherState.owner) ? "共享环境；导入包尚未部署。"
                            : launcherState.limitation(), actions);
        }
        EnumSet<Action> actions = EnumSet.of(Action.REFRESH);
        if (manifest != null) actions.addAll(EnumSet.of(Action.ENABLE, Action.DISABLE, Action.UNINSTALL));
        String status = !confirmed ? "状态待确认" : Boolean.TRUE.equals(enabled) ? "已启用" : "已停用";
        return new State(manifest != null, enabled, confirmed, busy, status, error, operationError,
                notice, "", actions, true);
    }

    @Override public String uninstallMessage() {
        if (launcher()) return launcherState != null && launcherState.installed && "own".equals(launcherState.owner)
                ? "先卸载此功能的自有运行载荷，确认后移除导入包。其他插件、主题、卡片和媒体保留。"
                : "移除此导入包，保留数据；当前共享运行组件不受影响。";
        return "先运行插件的停用与卸载清理，确认停用后移除安装包。插件配置和数据保留；清理失败则保留安装包。";
    }

    @Override public String actionLabel(Action action) {
        if (action == Action.UNINSTALL) {
            if (!launcher()) return "卸载插件";
            return launcherState != null && launcherState.installed && "own".equals(launcherState.owner)
                    ? "卸载插件及组件" : "移除插件包";
        }
        if (launcher() && action == Action.UPDATE) return "更新运行组件";
        if (launcher() && action == Action.INSTALL) return "部署运行组件";
        return action.label;
    }

    @Override public void executeManagement(Action action) {
        if (launcher()) { runLauncher(action); return; }
        switch (action) {
            case REFRESH: run("status", null); break;
            case ENABLE: run("enable", null); break;
            case DISABLE: run("disable", null); break;
            case UNINSTALL: run("uninstall", null); break;
            default: break;
        }
    }

    private void runLauncher(Action action) {
        if (busy || !launcher()) return;
        String feature = manifest.feature();
        busy = true; error = ""; operationError = ""; notice = "";
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.GENERAL, () -> LauncherPlugins.execute(app, feature, action), (result, problem) -> {
            busy = false; confirmed = problem == null;
            if (problem != null) {
                if (action == Action.REFRESH) error = message(problem);
                else operationError = message(problem);
            } else if (action == Action.UNINSTALL) {
                Toast.makeText(this, "本地插件包已移除，配置与数据保留。", Toast.LENGTH_LONG).show();
                finish();
                return;
            } else {
                launcherState = result;
                if (action != Action.REFRESH) notice = "操作已完成，状态已重新确认。";
            }
            render();
        });
    }

    private void run(String action, Map<String, String> next) {
        if (busy || manifest == null) return;
        String id = manifest.id;
        busy = true;
        error = "";
        operationError = "";
        render();
        Context app = getApplicationContext();
        boolean page = pagePlugin();
        inBackground(DeviceQueues.GENERAL, () -> ExternalPlugins.run(app, id, action, next), (state, problem) -> {
            busy = false;
            confirmed = problem == null;
            enabled = problem == null ? state : null;
            notice = "";
            if (problem != null) {
                if ("status".equals(action)) error = message(problem);
                else operationError = message(problem);
            } else if ("uninstall".equals(action)) {
                if (page) PluginPageActivity.forgetStorage(id);
                Toast.makeText(this, "插件已卸载，配置与数据保留。", Toast.LENGTH_LONG).show();
                finish();
                return;
            } else if ("configure".equals(action)) {
                config = new LinkedHashMap<>(next);
                notice = "设置已保存。";
            } else if (!"status".equals(action)) {
                notice = state ? "插件已启用。" : "插件已停用。";
            }
            render();
        });
    }

    private void render() {
        String page = manifest == null ? "plugin:loading" : "plugin:" + manifest.id + ":" + setting;
        rebuild(page, () -> {
            if (manifest != null && setting.isEmpty()) {
                if (packageOnly()) {
                    ui.header("管理与更新", false, this::onBackPressed, null);
                    if (!importError.isEmpty()) ui.note("插件导入失败：" + importError, "warning");
                    ui.caption(manifest.name);
                    ModuleManagementUi.status(ui, this);
                    ui.value("插件包版本", manifest.versionName);
                    checkUpdates();
                    managementUi.actions(ui, this, this::render);
                    description();
                    technical();
                    return;
                }
                ModuleManagementUi.header(ui, this::onBackPressed, this);
                if (!importError.isEmpty()) ui.note("插件导入失败：" + importError, "warning");
                ModuleManagementUi.status(ui, this);
                if (manifest.restoreOnBoot && !Boolean.TRUE.equals(enabled)) {
                    String restoreError = PluginBootJob.failure(this, manifest.id);
                    if (!restoreError.isEmpty()) ui.note("自动恢复未完成：" + restoreError, "warning");
                }
                for (PluginManifest.Setting item : manifest.settings) {
                    ui.row(item.title, configurationLoaded ? item.options.get(config.get(item.key)) : "待读取", "", () -> {
                        if (canConfigure()) { setting = item.key; render(); }
                    }).setEnabled(canConfigure());
                }
                description();
                ui.disclosure("管理与更新", manifest.versionName, managementExpanded, () -> {
                    managementExpanded = !managementExpanded; render();
                });
                if (managementExpanded) {
                    checkUpdates();
                    managementUi.actions(ui, this, this::render);
                }
                technical();
                return;
            }
            ui.header(settingTitle(), false, this::onBackPressed, null);
            if (!error.isEmpty()) ui.note(error, "warning");
            if (!importError.isEmpty()) ui.note("插件导入失败：" + importError, "warning");
            if (!notice.isEmpty()) ui.note(notice);
            if (busy) ui.note("正在处理，请稍候…");
            if (manifest != null && !setting.isEmpty()) {
                for (PluginManifest.Setting item : manifest.settings) {
                    if (!item.key.equals(setting)) continue;
                    for (Map.Entry<String, String> option : item.options.entrySet()) {
                        ui.choice(option.getValue(), "", option.getKey().equals(config.get(item.key)), () -> {
                            if (!canConfigure()) return;
                            Map<String, String> next = new LinkedHashMap<>(config);
                            next.put(item.key, option.getKey());
                            setting = "";
                            run("configure", next);
                        }).setEnabled(canConfigure());
                    }
                }
            }
        });
    }

    private String settingTitle() {
        if (manifest != null) for (PluginManifest.Setting item : manifest.settings) {
            if (item.key.equals(setting)) return item.title;
        }
        return "本地插件";
    }

    private void checkUpdates() {
        ui.button("检查插件包更新", false, !busy, () -> startActivity(
                new Intent(this, UpdateActivity.class).putExtra("pluginId", manifest.id)));
    }

    private void description() {
        ui.disclosure("插件说明", "", descriptionExpanded, () -> {
            descriptionExpanded = !descriptionExpanded; render();
        });
        if (descriptionExpanded) ui.caption(manifest.description);
    }

    private void technical() {
        ui.disclosure("技术信息", "", technicalExpanded, () -> {
            technicalExpanded = !technicalExpanded; render();
        });
        if (!technicalExpanded) return;
        ui.value("插件标识", manifest.id);
        ui.value("运行方式", manifest.runtime);
        ui.value("版本代码", String.valueOf(manifest.versionCode));
        if (manifest.restoreOnBoot) ui.caption("开启后记住状态，重启自动恢复；手动停用后不再恢复。");
        if (pagePlugin()) {
            ui.value("页面入口", manifest.pageEntry);
            ui.value("页面可调用的操作", manifest.operations.isEmpty() ? "无"
                    : android.text.TextUtils.join("、", manifest.operations));
            if (!manifest.targets.isEmpty()) {
                ui.value("驻留组件", android.text.TextUtils.join("、", manifest.targets));
            }
        }
        if (!manifest.updateUrl.isEmpty()) ui.value("更新源", manifest.updateUrl);
        if (launcher()) ui.caption("在 Launcher 内运行，启停与部署由管理器处理。");
        if (launcherState != null && !launcherState.limitation().isEmpty()) {
            ui.caption(launcherState.limitation());
        }
    }
}
