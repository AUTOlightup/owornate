package dev.codex.watchworkshop;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import dev.codex.watchworkshop.ModuleManagement.Action;
import dev.codex.watchworkshop.MonetOperationState.Phase;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/**
 * 莫奈取色：安装/启停/卸载、配置页和它们的状态。
 */
public final class MonetActivity extends WatchActivity implements ModuleManagement {
    private static final int[] PRESETS = {
        WorkshopUi.ACCENT, 0xff91bdff, 0xffbca8f5, 0xff99d5b4, 0xffefa898, 0xffe3e9f1
    };
    private static final String[] COLOR_NAMES = {"暖金", "雾蓝", "淡紫", "薄荷", "珊瑚", "月白"};

    private static final String PAGE_THEME = "theme";
    private static final String PAGE_MORE = "theme-more";
    private static final String PAGE_RESTORE = "theme-restore";
    private static final String PAGE_MODES = "modes";
    private static final String PAGE_COLORS = "colors";
    private static final String PAGE_INSTALL = "install";
    private static final String PAGE_PROGRESS = "progress";
    private static final String PAGE_RESULT = "result";

    private SharedPreferences prefs;
    private LatestThemeQueue<ThemeConfig> writes;
    private final MonetOperationState operations = new MonetOperationState();
    private final ModuleManagementUi managementUi = new ModuleManagementUi();
    private final ArrayDeque<String> history = new ArrayDeque<>();
    private String page = PAGE_THEME;

    private String moduleError = "";
    private String moduleNotice = "";
    private ModuleState state;
    private StatusObservation<ModuleState> observation;
    private boolean connected;
    private boolean canRollback;
    private String error = "";
    private String themeMessage = "";
    private Integer autoSeed;
    private JSONObject rollbackConfig;
    private ThemeConfig draft;
    private String resultAction = "";
    private String resultError = "";
    private boolean resultOk;
    private PluginManifest.Setting modeDefinition;
    private PluginManifest.Setting cornersDefinition;
    private String definitionError = "";
    private PluginManifest monetPlugin;
    private boolean pluginLoading;

    private final SharedPreferences.OnSharedPreferenceChangeListener runtimeChanged = (store, key) -> {
        if (!destroyed() && "monet".equals(key)) {
            sync();
            render();
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("workshop", MODE_PRIVATE);
        try {
            draft = new ThemeConfig(
                    prefs.getString("mode", "auto"),
                    prefs.getInt("seed", WorkshopUi.ACCENT),
                    prefs.getBoolean("corners", true));
        } catch (Exception bad) {
            draft = new ThemeConfig("auto", WorkshopUi.ACCENT, true);
        }
        resultAction = prefs.getString("resultAction", "");
        resultOk = prefs.getBoolean("resultOk", false);
        resultError = prefs.getString("resultError", "");
        writes = new LatestThemeQueue<>(DeviceQueues.GENERAL, new LatestThemeQueue.Worker<ThemeConfig>() {
            @Override public void apply(ThemeConfig target) throws Exception {
                markPending();
                JSONObject ack = ThemeRuntime.exchange(MonetActivity.this, "apply", target);
                ModuleManager.rememberThemeEnabled(MonetActivity.this);
                persistConfirmed(ack);
                onUi(() -> {
                    acceptTheme(ack, draft == target);
                    themeMessage = "";
                    render();
                });
            }

            @Override public void failed(Exception problem) {
                recoverTheme(problem);
            }

            @Override public void idle() {
                onUi(() -> {
                    operations.writesFinished(writes.isRunning());
                    render();
                });
            }
        });

        observeWhileStarted(RuntimeStateStore.preferences(this), runtimeChanged);
        if (saved != null) {
            page = saved.getString("page", PAGE_THEME);
            ArrayList<String> restored = saved.getStringArrayList("history");
            if (restored != null) history.addAll(restored);
        }
        if (PAGE_PROGRESS.equals(page) || (PAGE_RESULT.equals(page) && resultAction.isEmpty())) {
            page = PAGE_THEME;
            history.clear();
        }
        sync();
        render();
    }

    @Override protected void onStart() {
        super.onStart();
        sync();
        loadMonetPlugin();
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        sync();
        render();
        if (PAGE_THEME.equals(page)) {
            if (reachable()) {
                loadDefinitions();
                themeAction("preview");
            } else {
                refresh(false);
            }
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("page", page);
        out.putStringArrayList("history", new ArrayList<>(history));
    }

    @Override public void onBackPressed() {
        if (PAGE_PROGRESS.equals(page)) return;
        if (PAGE_RESULT.equals(page)) {
            finishResult();
            return;
        }
        if (!history.isEmpty()) {
            page = history.pop();
            render();
            return;
        }
        super.onBackPressed();
    }

    private void go(String target) {
        if (PAGE_PROGRESS.equals(page)) return;
        if (!target.equals(page)) {
            history.push(page);
            page = target;
        }
        render();
    }

    private void replace(String target) {
        page = target;
        remember(target, 0);
        render();
    }

    private boolean working() { return operations.working(writes.isRunning()); }
    private boolean reachable() { return confirmedInstall() && state.active; }
    private boolean installed() { return state != null && state.installed(); }
    private boolean available() {
        return state != null && "available".equals(state.kind) && !failed() && observation.confirmedAt > 0;
    }
    private boolean incompatible() { return state != null && "conflict".equals(state.kind); }
    private boolean needsSetup() { return state != null && "setup".equals(state.kind); }
    private boolean failed() { return !error.isEmpty(); }
    private boolean confirmedInstall() {
        return state != null && state.installed() && state.activeKnown && !failed() && observation.confirmedAt > 0;
    }

    private void sync() {
        observation = RuntimeStateStore.monet(this);
        state = observation.value;
        error = observation.error;
        if (!reachable()) connected = false;
    }

    private void loadMonetPlugin() {
        if (pluginLoading) return;
        pluginLoading = true;
        Context app = getApplicationContext();
        inBackground(DeviceQueues.LOCAL,
                () -> ExternalPlugins.repository(app).load(MonetSettings.PLUGIN_ID), (plugin, problem) -> {
            pluginLoading = false;
            if (problem == null) monetPlugin = plugin;
            render();
        });
    }

    private ModuleManagementUi.PackageInfo packageInfo() {
        final PluginManifest plugin = monetPlugin;
        if (plugin == null) return null;
        return new ModuleManagementUi.PackageInfo(plugin.versionName,
                () -> startActivity(new Intent(this, UpdateActivity.class).putExtra("pluginId", plugin.id)),
                () -> startActivity(PluginActivity.managementIntent(this, plugin.id)));
    }

    private String statusText() {
        if (operations.refreshing() && state == null) return "正在读取状态…";
        if (state == null) return error.isEmpty() ? "运行状态待检查" : "状态读取失败";
        if (failed()) return "上次：" + state.message + " · 本次读取失败";
        if (observation.confirmedAt == 0 || operations.refreshing()) return "上次：" + state.message;
        return state.message;
    }

    @Override public String moduleTitle() { return "莫奈取色"; }

    @Override public ModuleManagement.State managementState() {
        EnumSet<Action> actions = EnumSet.of(Action.REFRESH);
        Boolean enabled = null;
        String limitation = "";
        if (state != null) {
            if (available()) {
                enabled = false;
                if ("own".equals(state.owner) || "shared".equals(state.owner)) actions.add(Action.INSTALL);
            }
            if (installed()) {
                boolean own = "own".equals(state.owner);
                boolean shared = "shared".equals(state.owner);
                if (state.activeKnown && !"update".equals(state.kind)) enabled = state.active;
                if ((own || shared) && !"update".equals(state.kind)) {
                    actions.add(Action.ENABLE);
                    actions.add(Action.DISABLE);
                }
                if (own) {
                    actions.add(Action.UNINSTALL);
                    actions.add("update".equals(state.kind) ? Action.UPDATE : Action.REPAIR);
                } else {
                    limitation = shared ? "共享运行组件不能单独卸载；可停用莫奈，其他功能不受影响。"
                            : "运行组件来源尚未确认，请重新读取状态。";
                }
            } else if (needsSetup()) limitation = "请先完成管理器首次部署。";
            else if (incompatible()) limitation = "已有运行组件不兼容，请检查运行环境。";
        }
        String status = failed() ? state == null ? "状态待确认" : "上次：" + state.message : statusText();
        return new ModuleManagement.State(installed(), enabled, observation.confirmedAt > 0,
                working(), status, error, moduleError, moduleNotice, limitation, actions);
    }

    @Override public String uninstallMessage() {
        return "卸载莫奈取色后控制中心恢复系统外观。保留管理器、其他功能及保存的配置；表盘会重新加载一次。";
    }

    @Override public void executeManagement(Action action) {
        switch (action) {
            case REFRESH: refresh(true); break;
            case INSTALL: go(PAGE_INSTALL); break;
            case ENABLE: moduleAction(Phase.ENABLING); break;
            case DISABLE: moduleAction(Phase.DISABLING); break;
            case UPDATE: moduleAction(Phase.UPDATING); break;
            case REPAIR: moduleAction(Phase.REPAIRING); break;
            case UNINSTALL: moduleAction(Phase.UNINSTALLING); break;
            default: break;
        }
    }

    private void refresh(boolean force) {
        sync();
        if (destroyed() || working()) return;
        loadDefinitions();
        if (!force && observation.fresh(System.currentTimeMillis(), MainActivity.FRESH_MS)) return;
        if (!operations.begin(Phase.REFRESHING, writes.isRunning())) return;
        render();
        inBackground(DeviceQueues.GENERAL, () -> ModuleManager.read(this), (read, problem) -> {
            operations.finish(Phase.REFRESHING);
            sync();
            render();
            if (PAGE_THEME.equals(page) && reachable()) themeAction("preview");
        });
    }

    private void themeAction(String action) {
        if (destroyed() || working() || !reachable()) return;
        boolean rollback = "rollback".equals(action);
        if (!operations.begin(rollback ? Phase.ROLLING_BACK : Phase.READING_THEME, writes.isRunning())) return;
        themeMessage = "";
        render();
        DeviceQueues.GENERAL.execute(rollback ? this::rollbackTheme : this::readTheme);
    }

    private static final class Shown {
        final JSONObject ack;
        final boolean previewFailed;

        Shown(JSONObject ack, boolean previewFailed) {
            this.ack = ack;
            this.previewFailed = previewFailed;
        }
    }

    private void readTheme() {
        try {
            Shown shown = RootShell.session(this, 1800, 12000, adb -> {
                JSONObject current = ThemeRuntime.exchange(adb, "read", null);
                try {
                    ThemeConfig actual = ThemeRuntime.config(current.getJSONObject("state"));
                    return new Shown(ThemeRuntime.exchange(adb, "preview", actual), false);
                } catch (Exception previewError) {
                    return new Shown(current, true);
                }
            });
            persistConfirmed(shown.ack);
            String feedback = shown.previewFailed ? "预览读取未完成，已显示当前实际设置。" : "";
            onUi(() -> {
                operations.finish(Phase.READING_THEME);
                acceptTheme(shown.ack, true);
                themeMessage = feedback;
                render();
            });
        } catch (Exception e) {
            RuntimeStateStore.failMonet(this, e);
            onUi(() -> {
                operations.finish(Phase.READING_THEME);
                connected = false;
                themeMessage = message(e);
                render();
            });
        }
    }

    private void rollbackTheme() {
        try {
            markPending();
            JSONObject ack = ThemeRuntime.exchange(this, "rollback", null);
            ModuleManager.rememberThemeEnabled(this);
            persistConfirmed(ack);
            onUi(() -> {
                operations.finish(Phase.ROLLING_BACK);
                acceptTheme(ack, true);
                themeMessage = "已恢复上一次设置";
                render();
            });
        } catch (Exception e) {
            recoverTheme(e);
        }
    }

    private void markPending() throws IOException {
        MonetSettings.markPending(this);
    }

    private void persistConfirmed(JSONObject ack) throws Exception {
        MonetSettings.persistConfirmed(this, ack);
    }

    private void loadDefinitions() {
        try {
            modeDefinition = MonetSettings.definition(this, "mode");
            cornersDefinition = MonetSettings.definition(this, "corners");
            definitionError = "";
        } catch (Exception e) {
            modeDefinition = null;
            cornersDefinition = null;
            definitionError = "插件设置声明读取失败：" + message(e);
        }
    }

    private void acceptTheme(JSONObject ack, boolean syncSelection) {
        sync();
        try {
            connected = true;
            ThemeConfig actual = ThemeRuntime.config(ack.getJSONObject("state"));
            if (syncSelection) draft = actual;
            JSONObject palette = ack.optJSONObject("preview");
            autoSeed = actual.mode.equals("auto")
                    ? (palette == null ? actual.seed : ThemeRuntime.color(palette.getString("seed")))
                    : null;
            canRollback = ack.optBoolean("canRollback");
            rollbackConfig = ack.optJSONObject("rollbackConfig");
        } catch (Exception e) {
            connected = false;
            themeMessage = message(e);
        }
    }

    private void recoverTheme(Exception problem) {
        RuntimeStateStore.failMonet(this, problem);
        onUi(() -> {
            connected = false;
            themeMessage = "操作未确认，正在重新读取…";
            render();
        });
        JSONObject recovered = null;
        String detailMsg = "操作未确认：" + message(problem);
        try {
            recovered = ThemeRuntime.exchange(this, "read", null);
            persistConfirmed(recovered);
            detailMsg += "；已按实际状态更新。";
        } catch (Exception readError) {
            RuntimeStateStore.failMonet(this, readError);
            detailMsg += "；请重新读取状态。";
        }
        final JSONObject actual = recovered;
        final String detail = detailMsg;
        onUi(() -> {
            operations.finish(Phase.ROLLING_BACK);
            operations.writesFinished(writes.isRunning());
            connected = false;
            if (actual != null) acceptTheme(actual, true);
            themeMessage = detail;
            render();
        });
    }

    private boolean editable() {
        return settingsReady() && !destroyed() && connected && reachable()
                && operations.editable(writes.isRunning());
    }

    private boolean settingsReady() {
        return modeDefinition != null && cornersDefinition != null && definitionError.isEmpty();
    }

    private void save(ThemeConfig next, boolean back) {
        if (!editable()) {
            Toast.makeText(this, "请先启用并读取当前设置", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!draft.sameAs(next)) {
            if (!writes.submit(next)) {
                Toast.makeText(this, "正在确认上次操作，请稍候", Toast.LENGTH_SHORT).show();
                return;
            }
            draft = next;
            operations.themeSubmitted();
            themeMessage = "";
        }
        if (back && !history.isEmpty()) page = history.pop();
        render();
    }

    private void moduleAction(Phase phase) {
        if (destroyed() || working()) return;
        Action actionKind;
        switch (phase) {
            case INSTALLING: actionKind = Action.INSTALL; break;
            case UPDATING: actionKind = Action.UPDATE; break;
            case REPAIRING: actionKind = Action.REPAIR; break;
            case ENABLING: actionKind = Action.ENABLE; break;
            case DISABLING: actionKind = Action.DISABLE; break;
            case UNINSTALLING: actionKind = Action.UNINSTALL; break;
            default: return;
        }
        if (!managementState().can(actionKind)) return;
        if (!operations.begin(phase, writes.isRunning())) return;
        String action = phase.command;
        boolean inline = phase == Phase.ENABLING || phase == Phase.DISABLING;
        themeMessage = "";
        moduleError = "";
        moduleNotice = "";
        connected = false;
        if (inline) render();
        else replace(PAGE_PROGRESS);
        inBackground(DeviceQueues.GENERAL, () -> runModuleAction(action), (problem, unused) -> {
            operations.finish(phase);
            sync();
            moduleError = problem;
            if (inline) {
                if (problem.isEmpty()) moduleNotice = phase == Phase.DISABLING
                        ? "已停用，配色设置保留。" : "已启用莫奈取色。";
                render();
                if (PAGE_THEME.equals(page) && reachable()) themeAction("preview");
            } else {
                showResult(action, problem.isEmpty(), problem);
            }
            returnAfterLauncherReload();
        });
    }

    private String runModuleAction(String action) {
        try {
            switch (action) {
                case "install": ModuleManager.install(this); break;
                case "update": ModuleManager.update(this); break;
                case "repair": ModuleManager.repair(this); break;
                case "enable": ModuleManager.setEnabled(this, true); break;
                case "disable": ModuleManager.setEnabled(this, false); break;
                case "uninstall": ModuleManager.uninstall(this); break;
                default: break;
            }
            return "";
        } catch (Exception e) {
            String problem = message(e);
            try {
                ModuleManager.read(this);
            } catch (Exception readError) {
                problem += "；状态读取失败：" + message(readError);
            }
            return problem;
        }
    }

    private void showResult(String action, boolean ok, String problem) {
        resultAction = action;
        resultOk = ok;
        resultError = problem;
        prefs.edit()
                .putString("resultAction", action)
                .putBoolean("resultOk", ok)
                .putString("resultError", problem)
                .apply();
        if (PAGE_PROGRESS.equals(page)) replace(PAGE_RESULT);
        else render();
    }

    private void finishResult() {
        if (working()) return;
        if ("uninstall".equals(resultAction) && !installed()) {
            finish();
            return;
        }
        history.clear();
        page = PAGE_THEME;
        remember(PAGE_THEME, 0);
        render();
        refresh(true);
    }

    private void render() {
        rebuild("monet:" + page, () -> {
            if (PAGE_THEME.equals(page)) {
                ModuleManagementUi.header(ui, this::onBackPressed, this);
                theme();
                return;
            }
            boolean root = PAGE_PROGRESS.equals(page);
            ui.header(titleFor(page), root, root ? null : this::onBackPressed, null);
            switch (page) {
                case PAGE_MORE: themeMore(); break;
                case PAGE_RESTORE: themeRestore(); break;
                case PAGE_MODES: modes(); break;
                case PAGE_COLORS: colors(); break;
                case PAGE_INSTALL: installPlan(); break;
                case PAGE_PROGRESS: progress(); break;
                case PAGE_RESULT: result(); break;
                default: theme(); break;
            }
        });
    }

    private String titleFor(String target) {
        switch (target) {
            case PAGE_MORE: return "更多选项";
            case PAGE_RESTORE: return "恢复设置";
            case PAGE_MODES: return modeTitle();
            case PAGE_COLORS: return "固定颜色";
            case PAGE_INSTALL: return "安装方案";
            case PAGE_PROGRESS: return "正在应用";
            case PAGE_RESULT: return "操作结果";
            default: return "莫奈取色";
        }
    }

    private void theme() {
        ModuleManagementUi.status(ui, this);
        if (state != null && !state.installed()) {
            if (needsSetup()) ui.row("首次设置", "", "book",
                    () -> startActivity(SettingsActivity.intent(this, SettingsActivity.SECTION_GUIDE)));
            else if (incompatible()) ui.row("运行环境", "", "shield",
                    () -> startActivity(SettingsActivity.intent(this, SettingsActivity.SECTION_CHECK)));
            managementUi.actions(ui, this, this::render);
            return;
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(MonetViews.ThemePreview.HEIGHT_DP));
        lp.bottomMargin = dp(WorkshopUi.GAP);
        body.addView(new MonetViews.ThemePreview(this, draft, autoSeed), lp);
        View mode = ui.row(modeTitle(), modeValue(draft.mode), "palette", () -> go(PAGE_MODES));
        if (!settingsReady()) dim(mode);
        if (draft.mode.equals("fixed")) {
            View fixed = ui.row("固定颜色", colorName(draft.seed), "dot", () -> go(PAGE_COLORS));
            if (!settingsReady()) dim(fixed);
        }
        View corners = ui.toggle(cornersTitle(), cornersValue(draft.corners), draft.corners,
                () -> save(new ThemeConfig(draft.mode, draft.seed, !draft.corners), false));
        dim(corners);
        statusNotes();
        ui.row("更多选项", "刷新配色、恢复上一次", "sliders", () -> go(PAGE_MORE));
        managementUi.section(ui, this, this::render, packageInfo());
    }

    private void statusNotes() {
        boolean disabled = state != null && state.activeKnown && !state.active;
        definitionNote(ui);
        if (disabled) ui.note("已停用，打开右上开关后可调整设置。");
        else if (!connected && themeMessage.isEmpty() && error.isEmpty() && !working()) ui.note("当前设置尚未确认。");
        if (!themeMessage.isEmpty()) ui.note(themeMessage, connected ? "" : "warning");
    }

    private void themeMore() {
        ModuleManagementUi.status(ui, this);
        statusNotes();
        ui.button("刷新表盘配色", false, !working() && reachable(), () -> themeAction("preview"));
        ui.button("恢复上一次设置", false,
                canRollback && connected && reachable() && !working(),
                () -> go(PAGE_RESTORE));
        ui.value("当前版本", "莫奈组件 v6");
    }

    private void themeRestore() {
        ui.text("恢复上一次设置？");
        if (rollbackConfig != null) {
            ui.value("配色方式", ThemeConfig.modeLabel(rollbackConfig.optString("mode")));
            if ("fixed".equals(rollbackConfig.optString("mode"))) ui.value("颜色", rollbackConfig.optString("seedArgb"));
            ui.value("圆角", rollbackConfig.optBoolean("corners") ? "连续圆角" : "原生圆角");
        }
        ui.note("恢复最近一次成功应用之前的设置。");
        ui.button("确认恢复", true,
                connected && reachable() && !working() && canRollback && rollbackConfig != null, () -> {
            onBackPressed();
            themeAction("rollback");
        });
        ui.button("取消", false, this::onBackPressed);
    }

    private void modes() {
        if (!settingsReady()) {
            definitionNote(ui);
            return;
        }
        for (Map.Entry<String, String> option : modeDefinition.options.entrySet()) {
            String mode = option.getKey();
            dim(ui.choice(option.getValue(), modeSubtitle(mode), draft.mode.equals(mode),
                    () -> save(new ThemeConfig(mode, draft.seed, draft.corners), true)));
        }
    }

    private String modeTitle() {
        return modeDefinition == null ? "配色方式" : modeDefinition.title;
    }

    private String modeValue(String mode) {
        return modeDefinition == null ? ThemeConfig.modeLabel(mode) : modeDefinition.options.get(mode);
    }

    private String cornersTitle() {
        return cornersDefinition == null ? "连续圆角" : cornersDefinition.title;
    }

    private String cornersValue(boolean enabled) {
        return cornersDefinition == null
                ? (enabled ? "连续圆角" : "原生圆角")
                : cornersDefinition.options.get(Boolean.toString(enabled));
    }

    private static String modeSubtitle(String mode) {
        if ("auto".equals(mode)) return "跟随表盘配色";
        if ("fixed".equals(mode)) return "使用选择的主题色";
        if ("original".equals(mode)) return "恢复默认配色";
        return "";
    }

    private void definitionNote(WorkshopUi ui) {
        if (settingsReady()) return;
        if (!definitionError.isEmpty()) ui.note(definitionError, "warning");
        else ui.note("正在读取插件设置声明…");
    }

    private void dim(View view) {
        view.setEnabled(editable());
        view.setAlpha(editable() ? 1f : .4f);
    }

    private static String colorName(int color) {
        for (int i = 0; i < PRESETS.length; i++) {
            if (color == PRESETS[i]) return COLOR_NAMES[i];
        }
        return String.format(Locale.ROOT, "#%06X", color & 0xffffff);
    }

    private void colors() {
        if (!settingsReady()) {
            definitionNote(ui);
            return;
        }
        for (int y = 0; y < 2; y++) {
            LinearLayout line = new LinearLayout(this);
            for (int x = 0; x < 3; x++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                if (x < 2) lp.rightMargin = dp(6);
                line.addView(colorCell(y * 3 + x), lp);
            }
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
            rowParams.bottomMargin = dp(WorkshopUi.GAP);
            body.addView(line, rowParams);
        }
        ui.note("选择后自动应用。仅固定配色时生效。");
    }

    private View colorCell(int index) {
        boolean chosen = draft.seed == PRESETS[index];
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setMinimumHeight(dp(56));
        cell.setPadding(dp(4), dp(7), dp(4), dp(7));
        GradientDrawable bg = shape(chosen ? WorkshopUi.ACCENT_SURFACE : WorkshopUi.SURFACE, WorkshopUi.NOTE_RADIUS);
        bg.setStroke(chosen ? dp(1) : Math.max(1, dp(0.5f)),
                chosen ? WorkshopUi.SELECT_RING : WorkshopUi.OUTLINE);
        cell.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22ffffff), bg,
                shape(0xffffffff, WorkshopUi.NOTE_RADIUS)));
        cell.addView(new MonetViews.ColorDot(this, PRESETS[index], chosen),
                new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView label = new TextView(this);
        label.setText(COLOR_NAMES[index]);
        label.setTextColor(chosen ? WorkshopUi.ACCENT : WorkshopUi.FG);
        label.setTextSize(WorkshopUi.SECONDARY_SP);
        label.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        label.setIncludeFontPadding(false);
        label.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-2, -2);
        labelParams.topMargin = dp(4);
        cell.addView(label, labelParams);
        cell.setSelected(chosen);
        cell.setContentDescription(COLOR_NAMES[index] + (chosen ? "，已选择" : ""));
        dim(cell);
        cell.setOnClickListener(v -> save(new ThemeConfig(draft.mode, PRESETS[index], draft.corners), true));
        return cell;
    }

    private void installPlan() {
        ui.value("本次安装", "莫奈取色 · 组件 v6");
        ui.value("安装步骤", "先保存为停用，再启动并确认运行状态");
        ui.value("安装来源", "本地插件包");
        ui.note("基础运行环境已就绪。安装只增加本功能，不改变其他已安装功能。");
        ui.button("安装并启用", true,
                managementState().can(Action.INSTALL),
                () -> moduleAction(Phase.INSTALLING));
        ui.button("暂不安装", false, this::onBackPressed);
    }

    private void progress() {
        String detail;
        switch (operations.phase()) {
            case INSTALLING: detail = "部署莫奈组件，再启动并确认运行状态"; break;
            case UPDATING: detail = "刷新组件文件并保留当前启停选择"; break;
            case REPAIRING: detail = "刷新运行文件并恢复已启用功能"; break;
            case UNINSTALLING: detail = "移除莫奈文件并重新加载表盘"; break;
            default: detail = "正在等待手表确认"; break;
        }
        ui.hero("refresh", "正在应用更改", detail, "");
        ui.note("完成后显示实际结果，请稍候。");
    }

    private void result() {
        if (resultOk) {
            String detail = "uninstall".equals(resultAction) ? "管理器保留，可在手表上重新安装" : "更改已经应用到手表";
            ui.hero("check", resultHeading(), detail, "success");
        } else {
            ui.hero("warning", "结果待确认", "请重新读取实际状态后再操作。", "warning");
            ui.note(resultError);
        }
        String label = "uninstall".equals(resultAction) && !installed() ? "返回首页" : "继续配置";
        ui.button(resultOk ? label : "重新读取状态", true, !working(), this::finishResult);
    }

    private String resultHeading() {
        switch (resultAction) {
            case "rollback": return "已经恢复";
            case "install": return "安装完成";
            case "update": return "更新完成";
            case "repair": return "修复完成";
            case "disable": return "已停用";
            case "uninstall": return "已卸载";
            default: return "已生效";
        }
    }

    static File writeExport(Context context, ThemeConfig actual) throws Exception {
        JSONObject json = new JSONObject()
                .put("schemaVersion", 1).put("moduleId", "control-center-theme")
                .put("mode", actual.mode).put("seedArgb", actual.seedHex()).put("corners", actual.corners)
                .put("applied", false).put("deviceStateConfirmed", true)
                .put("capturedAt", System.currentTimeMillis())
                .put("origin", context.getPackageName() + "/" + SettingsActivity.appVersion(context));
        File base = context.getExternalFilesDir(null);
        if (base == null) base = context.getFilesDir();
        File dir = new File(base, "exports");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建导出目录");
        File file = new File(dir, "theme-config.json");
        Payloads.writeAtomically(file, json.toString(2).getBytes("UTF-8"));
        return file;
    }
}
