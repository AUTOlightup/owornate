package dev.codex.watchworkshop;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.StatFs;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.widget.EditText;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

/**
 * 设置、运行环境检查、首次设置引导、技术详情与开源许可。
 */
public final class SettingsActivity extends WatchActivity {
    static final String EXTRA_SECTION = "section";
    static final String PREF_STORE_SOURCE = "store_source_url";
    static final String SECTION_SETTINGS = "settings";
    static final String SECTION_CHECK = "check";
    static final String SECTION_GUIDE = "guide";
    static final String SECTION_TECHNICAL = "technical";
    static final String SECTION_LICENSES = "licenses";
    static final String SECTION_EXPORT = "export";
    static final String SECTION_STORE_SOURCE = "store-source";

    private final ArrayDeque<String> history = new ArrayDeque<>();
    private String section = SECTION_SETTINGS;
    private SharedPreferences prefs;
    private JSONObject snapshot;
    private boolean probing;
    private boolean repairing;
    private boolean exporting;
    private boolean monetRefreshing;
    private boolean widgetRefreshing;
    private boolean captureRefreshing;
    private boolean pluginsLoaded;
    private String probeError = "";
    private String exportPath = "";
    private String storeSourceDraft = "";
    private String storeSourceError = "";
    private String storeSourceNotice = "";

    private ModuleSummary summary;
    private List<PluginManifest> localPlugins = new ArrayList<>();

    private final SharedPreferences.OnSharedPreferenceChangeListener runtimeChanged = (store, key) -> {
        if (destroyed()) return;
        syncModules();
        if (!SECTION_STORE_SOURCE.equals(section)) render();
    };

    static Intent intent(Context context, String section) {
        return new Intent(context, SettingsActivity.class)
                .putExtra(EXTRA_SECTION, section == null || section.isEmpty() ? SECTION_SETTINGS : section);
    }

    static String storeSource(Context context) {
        String saved = context.getSharedPreferences("workshop", MODE_PRIVATE).getString(PREF_STORE_SOURCE, "");
        return saved == null || saved.trim().isEmpty() ? UpdateClient.DEFAULT_SOURCE : saved.trim();
    }

    static String storeSourceLabel(String url) {
        if (UpdateClient.DEFAULT_SOURCE.equals(url)) return "官方源";
        try {
            String host = URI.create(url).getHost();
            return host == null || host.isEmpty() ? url : host;
        } catch (Exception e) {
            return url;
        }
    }

    static String appVersion(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "未知版本";
        }
    }

    private static String time(long t) {
        return t <= 0 ? "尚无记录" : new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(t));
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("workshop", MODE_PRIVATE);
        try {
            snapshot = new JSONObject(prefs.getString("probe", "{}"));
            if (snapshot.length() == 0) snapshot = null;
        } catch (Exception ignored) {
            snapshot = null;
        }
        if (saved != null) {
            section = saved.getString("section", SECTION_SETTINGS);
            ArrayList<String> restored = saved.getStringArrayList("history");
            if (restored != null) history.addAll(restored);
            exportPath = saved.getString("exportPath", "");
            storeSourceDraft = saved.getString("storeSourceDraft", storeSource(this));
            storeSourceError = saved.getString("storeSourceError", "");
            storeSourceNotice = saved.getString("storeSourceNotice", "");
        } else {
            String target = getIntent().getStringExtra(EXTRA_SECTION);
            if (target != null && !target.isEmpty()) section = target;
            storeSourceDraft = storeSource(this);
        }
        observeWhileStarted(RuntimeStateStore.preferences(this), runtimeChanged);
        syncModules();
        render();
        if (SECTION_CHECK.equals(section)) recheck();
    }

    @Override protected void onResume() {
        super.onResume();
        syncModules();
        loadPlugins();
        if (!SECTION_STORE_SOURCE.equals(section)) render();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("section", section);
        out.putStringArrayList("history", new ArrayList<>(history));
        out.putString("exportPath", exportPath);
        out.putString("storeSourceDraft", storeSourceDraft);
        out.putString("storeSourceError", storeSourceError);
        out.putString("storeSourceNotice", storeSourceNotice);
    }

    @Override public void onBackPressed() {
        if (!history.isEmpty()) {
            section = history.pop();
            render();
            return;
        }
        super.onBackPressed();
    }

    private void go(String target) {
        if (!target.equals(section)) {
            history.push(section);
            section = target;
        }
        render();
    }

    private void syncModules() {
        summary = ModuleSummary.read(this);
    }

    private void loadPlugins() {
        Context app = getApplicationContext();
        inBackground(DeviceQueues.LOCAL, () -> ExternalPlugins.repository(app).list(), (result, problem) -> {
            if (problem == null) {
                localPlugins = result;
                pluginsLoaded = true;
            }
            if (!SECTION_STORE_SOURCE.equals(section)) render();
        });
    }

    private boolean working() {
        return repairing || exporting || monetRefreshing || widgetRefreshing || captureRefreshing;
    }

    private boolean anyRefreshing() {
        return monetRefreshing || widgetRefreshing || captureRefreshing;
    }

    private void probe() {
        if (probing) return;
        probing = true;
        probeError = "";
        render();
        inBackground(DeviceQueues.GENERAL, () -> {
            JSONObject result = RuntimeProbe.read(this);
            if (!prefs.edit().putString("probe", result.toString()).commit()) throw new IOException("检测结果保存失败");
            return result;
        }, (result, problem) -> {
            probing = false;
            if (problem == null) snapshot = result;
            else probeError = message(problem);
            render();
        });
    }

    private void recheck() {
        probe();
        refreshAllModules();
    }

    private void refreshAllModules() {
        Context app = getApplicationContext();
        if (!captureRefreshing) {
            captureRefreshing = true;
            inBackground(DeviceQueues.GENERAL, () -> WidgetHostManager.captureState(app), (r, p) -> {
                captureRefreshing = false;
                syncModules();
                render();
            });
        }
        if (!widgetRefreshing) {
            widgetRefreshing = true;
            inBackground(DeviceQueues.WIDGETS, () -> WidgetHostManager.check(app), (r, p) -> {
                widgetRefreshing = false;
                syncModules();
                render();
            });
        }
        if (!monetRefreshing) {
            monetRefreshing = true;
            inBackground(DeviceQueues.GENERAL, () -> ModuleManager.read(app), (r, p) -> {
                monetRefreshing = false;
                syncModules();
                render();
            });
        }
        loadPlugins();
        render();
    }

    private void repairRuntime() {
        if (repairing || working()) return;
        repairing = true;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.GENERAL, () -> {
            RuntimeSupport.ensure(app, false);
            return null;
        }, (unused, problem) -> {
            repairing = false;
            recheck();
        });
    }

    private void exportDraft() {
        if (exporting || !monetReachable()) return;
        exporting = true;
        render();
        inBackground(DeviceQueues.GENERAL, () -> {
            ThemeConfig actual = ThemeRuntime.config(ThemeRuntime.exchange(this, "read", null).getJSONObject("state"));
            File file = MonetActivity.writeExport(this, actual);
            if (!prefs.edit().putString("lastExport", file.getAbsolutePath()).commit()) {
                throw new IOException("导出位置保存失败");
            }
            return file;
        }, (file, problem) -> {
            exporting = false;
            if (problem != null) {
                Toast.makeText(this, "导出失败：" + message(problem), Toast.LENGTH_LONG).show();
                render();
                return;
            }
            exportPath = file.getAbsolutePath();
            go(SECTION_EXPORT);
        });
    }

    private boolean monetReachable() {
        return summary != null && summary.monet != null && summary.monet.value != null
                && summary.monet.value.installed()
                && summary.monet.value.activeKnown && summary.monet.value.active
                && summary.monet.error.isEmpty() && summary.monet.confirmedAt > 0;
    }

    private void render() {
        rebuild("settings:" + section, () -> {
            ui.header(titleFor(section), false, this::onBackPressed, null);
            switch (section) {
                case SECTION_CHECK: check(); break;
                case SECTION_GUIDE: guide(); break;
                case SECTION_TECHNICAL: technical(); break;
                case SECTION_LICENSES: licenses(); break;
                case SECTION_EXPORT: exportPage(); break;
                case SECTION_STORE_SOURCE: storeSourcePage(); break;
                default: settings(); break;
            }
        });
    }

    private static String titleFor(String sec) {
        switch (sec) {
            case SECTION_CHECK: return "运行环境";
            case SECTION_GUIDE: return "首次设置";
            case SECTION_TECHNICAL: return "技术详情";
            case SECTION_LICENSES: return "开源许可";
            case SECTION_EXPORT: return "导出配置";
            case SECTION_STORE_SOURCE: return "商店源";
            default: return "设置";
        }
    }

    private void settings() {
        ui.row("运行环境", "", "shield", () -> go(SECTION_CHECK));
        ui.row("首次设置", "", "book", () -> go(SECTION_GUIDE));
        ui.row("技术详情", "", "info", () -> go(SECTION_TECHNICAL));
        ui.row("开源许可", "", "file", () -> go(SECTION_LICENSES));
        ui.row("商店源", storeSourceLabel(storeSource(this)), "compass", () -> {
            storeSourceDraft = storeSource(this);
            storeSourceError = "";
            storeSourceNotice = "";
            go(SECTION_STORE_SOURCE);
        });
        ui.row("检查更新", "", "info", () -> startActivity(new Intent(this, UpdateActivity.class)));
        ui.title("关于 OWOrnate");
        ui.value("版本", appVersion(this));
        ui.note("手表插件管理器");
    }

    private void check() {
        boolean reading = probing || anyRefreshing();
        boolean probeFailed = !probeError.isEmpty();
        boolean moduleFailed = summary.anyReadFailed();
        if (reading) {
            ui.hero("scan", "检查中…", "", "");
        } else if (probeFailed || moduleFailed) {
            ui.hero("key", "读取失败", "", "warning");
            if (probeFailed) {
                ui.note("环境检测失败：" + probeError, "warning");
                ui.row("首次设置", "", "book", () -> go(SECTION_GUIDE));
            }
            if (moduleFailed) {
                if (summary.monet != null && !summary.monet.error.isEmpty()) ui.note(summary.monet.error, "warning");
                if (summary.widgets != null && !summary.widgets.error.isEmpty()) ui.note("小组件：" + summary.widgets.error, "warning");
                if (summary.capture != null && !summary.capture.error.isEmpty()) ui.note("截屏与录屏：" + summary.capture.error, "warning");
            }
        } else if (summary.needsSetup()) {
            ui.hero("key", "需电脑初始化", "电脑运行 00-Setup.cmd", "warning");
            ui.row("首次设置", "", "book", () -> go(SECTION_GUIDE));
        } else if (summary.managerReady()) {
            int count = summary.installedCount(pluginsLoaded ? localPlugins : null);
            String detail = count == 0
                    ? "前往商店安装插件"
                    : "已装 " + count + " 项";
            ui.hero("shield", "环境就绪", detail, "success");
            ui.button("插件商店", true, () -> startActivity(StoreActivity.intent(this)));
            ui.button("回首页", false, () -> startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        } else if (summary.incompatible()) {
            ui.hero("warning", "组件冲突", "请用电脑排查", "warning");
        } else if (summary.monet != null && summary.monet.value != null) {
            ui.hero("key", "未同步", summary.monet.value.message, "warning");
        } else {
            ui.note("尚未执行检查。");
        }
        if (!reading) {
            device();
            ui.button("重新检查", false, !repairing && !working(), this::recheck);
            if (summary.monet != null && summary.monet.value != null && "own".equals(summary.monet.value.owner)) {
                ui.button(repairing ? "拉起中…" : "拉起服务", false,
                        !repairing && !working(), this::repairRuntime);
                ui.note(RuntimeSupport.lastResult(this));
            }
        }
    }

    private void device() {
        ui.value("型号", Build.MODEL);
        ui.value("系统", Build.DISPLAY);
        ui.value("Android", Build.VERSION.RELEASE + " / API " + Build.VERSION.SDK_INT);
        ui.value("ABI", android.text.TextUtils.join(", ", Build.SUPPORTED_ABIS));
        DisplayMetrics m = getResources().getDisplayMetrics();
        ui.value("屏幕", m.widthPixels + " × " + m.heightPixels + "px / density " + m.density);
        StatFs stat = new StatFs(getFilesDir().getAbsolutePath());
        ui.value("可用空间", (stat.getAvailableBytes() / 1024 / 1024) + " MB");
        ui.value("适配", "OW20W1 / A.92 · OWW211 / A.142");
        ui.value("小组件", widgetStatusText());
        ui.value("截屏录屏", captureStatusText());
    }

    private String widgetStatusText() {
        if (summary.widgets == null || summary.widgets.value == null || summary.widgets.value.host.isEmpty()) {
            return "状态待确认";
        }
        String shortState = widgetShortState(summary.widgets.value.host, summary.widgets.value.owner);
        if (!summary.widgets.error.isEmpty()) return "上次：" + shortState + " · 本次读取失败";
        if (summary.widgets.confirmedAt <= 0) return "上次：" + shortState;
        return shortState;
    }

    private static String widgetShortState(String host, String owner) {
        if ("ready".equals(host)) return "shared".equals(owner) ? "已接入 · 共享" : "已接入";
        if ("installed".equals(host)) return "已接入 · 未就绪";
        if ("disabled".equals(host)) return "已停用";
        if ("update".equals(host)) return "可更新";
        if ("available".equals(host)) return "未接入";
        if ("setup".equals(host)) return "需初始化";
        if ("conflict".equals(host)) return "组件冲突";
        return "未同步";
    }

    private String captureStatusText() {
        if (summary.capture == null || summary.capture.value == null) return "状态待检查";
        if (!summary.capture.error.isEmpty()) return "上次：" + summary.capture.value.message() + " · 本次读取失败";
        return summary.capture.value.message();
    }

    private void guide() {
        ui.hero("book", "电脑初始化一次", "之后全在手表操作", "");
        ui.text("1. 电脑运行 00-Setup.cmd\n2. 商店下载或本地导入插件\n3. 各项功能独立启停");
        ui.button("检查环境", true, () -> {
            go(SECTION_CHECK);
            recheck();
        });
    }

    private void technical() {
        ui.value("App", "OWOrnate / " + appVersion(this));
        ui.value("包名", getPackageName());
        ui.value("通道", AdbClient.HOST + ":" + AdbClient.PORT + " · root");
        ui.value("截屏录屏", captureStatusText());
        if (summary.capture != null && !summary.capture.error.isEmpty()) {
            ui.note("截屏与录屏：" + summary.capture.error, "warning");
        }
        if (snapshot != null) {
            ui.value("组件指纹", snapshot.optString("themeSha", "未读取"));
            ui.value("检测时间", time(snapshot.optLong("checkedAt")));
        }
        ui.button("导出配置", false, !exporting && monetReachable(), this::exportDraft);
        ui.value("服务状态", RuntimeSupport.lastResult(this));
        SharedPreferences r = getSharedPreferences("runtime", 0);
        ui.value("开机自启", r.getString("bootId", "").isEmpty() ? "无记录"
                : r.getBoolean("bootReady", false) ? "上次正常" : "上次未就绪");
    }

    private void exportPage() {
        ui.text("已导出");
        String path = exportPath.isEmpty() ? prefs.getString("lastExport", "") : exportPath;
        ui.value("路径", path);
        ui.button("复制路径", false, () -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("配置路径", path));
            Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
        });
    }

    private void storeSourcePage() {
        String current = storeSource(this);
        ui.value("当前", storeSourceLabel(current));
        if (!storeSourceError.isEmpty()) ui.note(storeSourceError, "warning");
        if (!storeSourceNotice.isEmpty()) ui.note(storeSourceNotice, "success");
        EditText input = ui.input("https://...", storeSourceDraft.isEmpty() ? current : storeSourceDraft,
                WorkshopUi.BODY_SP);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                storeSourceDraft = s == null ? "" : s.toString();
            }
        });
        ui.button("保存", true, () -> {
            String next = input.getText() == null ? "" : input.getText().toString().trim();
            storeSourceDraft = next;
            storeSourceError = "";
            storeSourceNotice = "";
            try {
                UpdateClient.validateSource(next);
            } catch (IOException e) {
                storeSourceError = message(e);
                render();
                return;
            }
            prefs.edit().putString(PREF_STORE_SOURCE, next).apply();
            storeSourceNotice = "已保存";
            render();
        });
        ui.button("恢复默认", false, () -> {
            prefs.edit().remove(PREF_STORE_SOURCE).apply();
            storeSourceDraft = UpdateClient.DEFAULT_SOURCE;
            storeSourceError = "";
            storeSourceNotice = "已恢复默认";
            render();
        });
        ui.note("支持 HTTPS 清单或 GitHub Releases API");
    }

    private void licenses() {
        String[] licenseFiles = {
            "material-color-utilities.txt", "frida-core.txt", "frida-core-library.txt", "frida-gum.txt"
        };
        for (String file : licenseFiles) {
            ui.title(file);
            try (InputStream in = getAssets().open("licenses/" + file)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) != -1) out.write(b, 0, n);
                ui.text(out.toString("UTF-8"));
            } catch (IOException e) {
                ui.note("完整许可随源码与安装包提供。");
            }
        }
    }
}
