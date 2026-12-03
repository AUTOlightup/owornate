package dev.codex.watchworkshop;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理器首页：展示已安装/已导入的功能与插件统一列表、异常提示及商店/设置入口。
 */
public final class MainActivity extends WatchActivity {
    /** 只读状态多久内算新鲜：回到首页时，这段时间内不重复读取。 */
    static final long FRESH_MS = 30_000;

    private interface ModuleProjection {
        boolean known();
        boolean installed();
        boolean refreshing();
        boolean failed();
        String error();
        boolean showOnHome();
        String homeWarning();
        void sync();
        void refresh(boolean force);
    }

    private static final class ModuleItem {
        final ModuleProjection status;
        final String title, icon, errorPrefix;
        final Class<?> activityClass;

        ModuleItem(ModuleProjection status, String title, String icon,
                String errorPrefix, Class<?> activityClass) {
            this.status = status;
            this.title = title;
            this.icon = icon;
            this.errorPrefix = errorPrefix;
            this.activityClass = activityClass;
        }
    }

    private final Map<String, ModuleItem> modules = new LinkedHashMap<>();
    private MonetProjection monetProjection;
    private WidgetProjection widgetProjection;
    private CaptureProjection captureProjection;
    private List<ModuleItem> homeModules;
    private List<PluginManifest> localPlugins = new ArrayList<>();
    private boolean pluginsLoaded, pluginsLoading;
    private String pluginsError = "";
    private SharedPreferences prefs;
    private boolean showWelcome;

    private final SharedPreferences.OnSharedPreferenceChangeListener runtimeChanged = (store, key) -> {
        if (destroyed()) return;
        syncModules();
        render();
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("workshop", MODE_PRIVATE);
        showWelcome = saved != null
                ? saved.getBoolean("showWelcome", false)
                : !prefs.getBoolean("welcomed", false);
        registerModules();
        observeWhileStarted(RuntimeStateStore.preferences(this), runtimeChanged);
        syncModules();
        render();
        inBackground(DeviceQueues.GENERAL, () -> {
            RootShell.prime(this);
            return null;
        }, (unused, problem) -> {});
        SetupCheck.requested(this, getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        SetupCheck.requested(this, intent);
    }

    @Override protected void onResume() {
        super.onResume();
        syncModules();
        render();
        refresh(false);
        loadPlugins();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("showWelcome", showWelcome);
    }

    @Override public void onBackPressed() {
        finish();
    }

    private void registerModules() {
        monetProjection = new MonetProjection();
        widgetProjection = new WidgetProjection();
        captureProjection = new CaptureProjection();
        ModuleItem monetItem = new ModuleItem(monetProjection, "莫奈取色", "palette", "", MonetActivity.class);
        ModuleItem widgetItem = new ModuleItem(widgetProjection, "负一屏小组件", "layers", "小组件：", WidgetActivity.class);
        ModuleItem captureItem = new ModuleItem(captureProjection, "截屏与录屏", "scan", "截屏与录屏：", CaptureSetupActivity.class);
        modules.put("monet", monetItem);
        modules.put("widgets", widgetItem);
        modules.put("capture", captureItem);
        homeModules = Arrays.asList(widgetItem, monetItem, captureItem);
    }

    private ModuleSummary summary() {
        return new ModuleSummary(monetProjection.obs, widgetProjection.obs, captureProjection.obs);
    }

    private void syncModules() {
        for (ModuleItem item : modules.values()) item.status.sync();
    }

    private void refresh(boolean force) {
        for (ModuleItem item : homeModules) item.status.refresh(force);
    }

    private void loadPlugins() {
        if (pluginsLoading) return;
        pluginsLoading = true;
        inBackground(DeviceQueues.LOCAL, () -> ExternalPlugins.repository(getApplicationContext()).list(),
                (result, problem) -> {
            pluginsLoading = false;
            pluginsLoaded = problem == null;
            pluginsError = problem == null ? "" : message(problem);
            if (problem == null) localPlugins = result;
            render();
        });
    }

    private boolean anyRefreshing() {
        for (ModuleItem item : modules.values()) {
            if (item.status.refreshing()) return true;
        }
        return false;
    }

    private boolean anyReadFailed() {
        return summary().anyReadFailed() || captureProjection.failed();
    }

    private void render() {
        rebuild(showWelcome ? "welcome" : "home", () -> {
            if (showWelcome) {
                ui.header("OWOrnate", true, null, null);
                ui.hero("spark", "让优化，留在腕上", "分类安装 · 随时管理", "");
                ui.button("开始检查", true, () -> {
                    prefs.edit().putBoolean("welcomed", true).apply();
                    showWelcome = false;
                    render();
                    startActivity(SettingsActivity.intent(this, SettingsActivity.SECTION_CHECK));
                });
                ui.button("先逛逛", false, () -> {
                    prefs.edit().putBoolean("welcomed", true).apply();
                    showWelcome = false;
                    render();
                });
                return;
            }
            ui.header("OWOrnate", true, null,
                    () -> startActivity(SettingsActivity.intent(this, SettingsActivity.SECTION_SETTINGS)));
            home();
        });
    }

    private void home() {
        ModuleSummary current = summary();
        Integer count = (pluginsLoaded && current.allModulesKnown())
                ? Integer.valueOf(current.installedCount(localPlugins))
                : null;
        ui.summary(count, "项功能", "");
        for (ModuleItem item : modules.values()) {
            String warning = item.status.homeWarning();
            if (!warning.isEmpty()) ui.note(warning, "warning");
        }
        for (ModuleItem item : homeModules) {
            if (item.status.showOnHome()) {
                ui.row(item.title, "", item.icon, () -> startActivity(new Intent(this, item.activityClass)));
            }
        }
        for (ModuleItem item : modules.values()) {
            if (item.status.failed()) ui.note(item.errorPrefix + item.status.error(), "warning");
        }
        for (PluginManifest plugin : localPlugins) {
            ModuleItem nativeModule = modules.get(plugin.feature());
            if (nativeModule != null && nativeModule.status.showOnHome()) continue;
            ui.row(plugin.name, "", "layers", () -> startActivity(PluginActivity.settingsIntent(this, plugin)));
        }
        if (!pluginsError.isEmpty()) {
            ui.note("本地插件列表读取失败：" + pluginsError, "warning");
            ui.button("重新读取插件列表", false, !pluginsLoading, this::loadPlugins);
        }
        if (anyReadFailed()) ui.button("重新读取状态", false, !anyRefreshing(), () -> refresh(true));
        ui.highlightedRow("插件商店", "compass", () -> startActivity(StoreActivity.intent(this)));
    }

    private final class MonetProjection implements ModuleProjection {
        private StatusObservation<ModuleState> obs;
        private boolean refreshing;

        @Override public void sync() { obs = RuntimeStateStore.monet(MainActivity.this); }
        @Override public boolean known() { return obs != null && obs.value != null; }
        @Override public boolean installed() { return known() && obs.value.installed(); }
        @Override public boolean refreshing() { return refreshing; }
        @Override public boolean failed() { return obs != null && !obs.error.isEmpty(); }
        @Override public String error() { return obs == null ? "" : obs.error; }
        @Override public boolean showOnHome() {
            return installed() || (known() && ("conflict".equals(obs.value.kind) || "setup".equals(obs.value.kind)));
        }
        @Override public String homeWarning() {
            if (!known()) return "";
            if ("conflict".equals(obs.value.kind)) return "莫奈组件不兼容，请检查环境";
            if ("setup".equals(obs.value.kind)) return "莫奈管理通道需要检查";
            return "";
        }
        @Override public void refresh(boolean force) {
            sync();
            if (destroyed() || refreshing) return;
            if (!force && obs.fresh(System.currentTimeMillis(), FRESH_MS)) return;
            refreshing = true;
            render();
            inBackground(DeviceQueues.GENERAL, () -> ModuleManager.read(MainActivity.this), (r, p) -> {
                refreshing = false;
                sync();
                render();
            });
        }
    }

    private final class WidgetProjection implements ModuleProjection {
        private StatusObservation<WidgetHostManager.Status> obs;
        private boolean refreshing;

        @Override public void sync() { obs = RuntimeStateStore.widgets(MainActivity.this); }
        @Override public boolean known() { return obs != null && obs.value != null && !obs.value.host.isEmpty(); }
        @Override public boolean installed() {
            return known() && ModuleSummary.isWidgetHostInstalled(obs.value.host);
        }
        @Override public boolean refreshing() { return refreshing; }
        @Override public boolean failed() { return obs != null && !obs.error.isEmpty(); }
        @Override public String error() { return obs == null ? "" : obs.error; }
        @Override public boolean showOnHome() {
            return installed() || failed() || (known() && ("setup".equals(obs.value.host) || "conflict".equals(obs.value.host)));
        }
        @Override public String homeWarning() { return ""; }
        @Override public void refresh(boolean force) {
            sync();
            if (destroyed() || refreshing) return;
            if (!force && obs.fresh(System.currentTimeMillis(), FRESH_MS)) return;
            refreshing = true;
            render();
            inBackground(DeviceQueues.WIDGETS, () -> WidgetHostManager.check(getApplicationContext()), (r, p) -> {
                refreshing = false;
                sync();
                render();
            });
        }
    }

    private final class CaptureProjection implements ModuleProjection {
        private StatusObservation<CaptureModuleState> obs;
        private String error = "";
        private boolean refreshing;

        @Override public void sync() {
            obs = RuntimeStateStore.capture(MainActivity.this);
            error = obs.error;
        }
        @Override public boolean known() { return obs != null && obs.value != null; }
        @Override public boolean installed() { return known() && obs.value.installed(); }
        @Override public boolean refreshing() { return refreshing; }
        @Override public boolean failed() { return !error.isEmpty(); }
        @Override public String error() { return error; }
        @Override public boolean showOnHome() {
            return installed() || failed()
                    || (known() && ("setup".equals(obs.value.kind) || "conflict".equals(obs.value.kind)));
        }
        @Override public String homeWarning() { return ""; }
        @Override public void refresh(boolean force) {
            sync();
            if (destroyed() || refreshing) return;
            if (!force && obs.fresh(System.currentTimeMillis(), FRESH_MS)) return;
            refreshing = true;
            render();
            inBackground(DeviceQueues.GENERAL, () -> WidgetHostManager.captureState(getApplicationContext()),
                    (read, problem) -> {
                refreshing = false;
                sync();
                if (problem != null && error.isEmpty()) error = message(problem);
                render();
            });
        }
    }
}
