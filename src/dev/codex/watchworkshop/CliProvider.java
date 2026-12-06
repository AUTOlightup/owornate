package dev.codex.watchworkshop;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/**
 * Synchronous local root ADB CLI bridge for OWOrnate.
 *
 * <p>Protected by signature permission {@code dev.codex.watchworkshop.permission.CLI} and an
 * explicit {@code Binder.getCallingUid() == 0} check at entry. Never exposes arbitrary shell or
 * arbitrary filesystem paths.
 */
public final class CliProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        throw new UnsupportedOperationException("CLI call only");
    }

    @Override
    public String getType(Uri uri) {
        throw new UnsupportedOperationException("CLI call only");
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("CLI call only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("CLI call only");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("CLI call only");
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (Binder.getCallingUid() != 0) {
            throw new SecurityException("root only");
        }
        CliDispatcher.Response response;
        try {
            Context ctx = getContext();
            if (ctx == null) {
                throw new IllegalStateException("Provider context missing");
            }
            Context app = ctx.getApplicationContext();
            if (app == null) {
                app = ctx;
            }
            String rawPayload = extras != null ? extras.getString("payload") : null;
            if ((rawPayload == null || rawPayload.trim().isEmpty()) && arg != null) {
                rawPayload = arg;
            }
            response = CliDispatcher.dispatch(new AndroidHost(app), method, rawPayload);
        } catch (Throwable t) {
            String msg = t.getMessage();
            response = CliDispatcher.errorResponse("FAILED",
                    (msg == null || msg.trim().isEmpty()) ? t.getClass().getSimpleName() : msg);
        }
        Bundle out = new Bundle();
        out.putBoolean("ok", response.ok);
        out.putString("payload", response.base64Payload());
        return out;
    }

    private static final class AndroidHost implements CliDispatcher.Host {
        private final Context app;

        AndroidHost(Context app) {
            this.app = app;
        }

        @Override
        public String packageName() {
            return app.getPackageName();
        }

        @Override
        public int appVersionCode() {
            try {
                PackageInfo info = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
                return info.versionCode;
            } catch (Exception e) {
                return 0;
            }
        }

        @Override
        public String appVersionName() {
            try {
                PackageInfo info = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
                return info.versionName == null ? "" : info.versionName;
            } catch (Exception e) {
                return "";
            }
        }

        @Override
        public int pid() {
            return Process.myPid();
        }

        @Override
        public PluginRepository repository() {
            return ExternalPlugins.repository(app);
        }

        @Override
        public File inboxDir() {
            return new File(app.getCacheDir(), "cli-inbox");
        }

        @Override
        public PluginManifest importPackage(PluginRepository.Pending pending) throws Exception {
            return ExternalPlugins.importPackage(app, pending);
        }

        @Override
        public CliDispatcher.LauncherState readLauncher(String feature) throws Exception {
            return toLauncherState(LauncherPlugins.read(app, feature));
        }

        @Override
        public CliDispatcher.LauncherState executeLauncher(String feature, String action)
                throws Exception {
            ModuleManagement.Action mapped = mapLauncherAction(action);
            return toLauncherState(LauncherPlugins.execute(app, feature, mapped));
        }

        @Override
        public boolean runExternal(String id, String action, Map<String, String> config)
                throws Exception {
            return ExternalPlugins.run(app, id, action, config);
        }

        @Override
        public String configureApp(String id, String json) throws Exception {
            return ExternalPlugins.configure(app, id, json);
        }

        @Override
        public String operateApp(String id, String operation) throws Exception {
            return ExternalPlugins.operate(app, id, operation);
        }

        @Override
        public JSONObject monetStatus(boolean withPreview) throws Exception {
            synchronized (RuntimeSupport.LOCK) {
                ModuleState state = ModuleManager.read(app);
                if (!state.enabled()) {
                    throw new IOException("请先启用莫奈并重新读取状态");
                }
                try {
                    final boolean[] previewFailed = {false};
                    JSONObject ack = RootShell.session(app, 1800, 12000, adb -> {
                        JSONObject readAck = ThemeRuntime.exchange(adb, "read", null);
                        if (!withPreview) {
                            return readAck;
                        }
                        try {
                            ThemeConfig actual = ThemeRuntime.config(readAck.getJSONObject("state"));
                            return ThemeRuntime.exchange(adb, "preview", actual);
                        } catch (Exception previewError) {
                            previewFailed[0] = true;
                            return readAck;
                        }
                    });
                    MonetSettings.persistConfirmed(app, ack);
                    return buildMonetResult(ack, true, previewFailed[0]);
                } catch (Exception problem) {
                    RuntimeStateStore.failMonet(app, problem);
                    throw problem;
                }
            }
        }

        @Override
        public JSONObject monetSet(String mode, Integer seed, Boolean corners) throws Exception {
            synchronized (RuntimeSupport.LOCK) {
                ModuleState state = ModuleManager.read(app);
                if (!state.enabled()) {
                    throw new IOException("请先启用莫奈并重新读取状态");
                }
                try {
                    ThemeConfig actual = ThemeRuntime.config(
                            ThemeRuntime.exchange(app, "read", null).getJSONObject("state"));
                    ThemeConfig next = new ThemeConfig(
                            mode != null ? mode : actual.mode,
                            seed != null ? seed : actual.seed,
                            corners != null ? corners : actual.corners);
                    MonetSettings.markPending(app);
                    JSONObject ack = ThemeRuntime.exchange(app, "apply", next);
                    ModuleManager.rememberThemeEnabled(app);
                    MonetSettings.persistConfirmed(app, ack);
                    return buildMonetResult(ack, false, false);
                } catch (Exception problem) {
                    RuntimeStateStore.failMonet(app, problem);
                    throw problem;
                }
            }
        }

        @Override
        public JSONObject monetRollback() throws Exception {
            synchronized (RuntimeSupport.LOCK) {
                ModuleState state = ModuleManager.read(app);
                if (!state.enabled()) {
                    throw new IOException("请先启用莫奈并重新读取状态");
                }
                try {
                    MonetSettings.markPending(app);
                    JSONObject ack = ThemeRuntime.exchange(app, "rollback", null);
                    ModuleManager.rememberThemeEnabled(app);
                    MonetSettings.persistConfirmed(app, ack);
                    return buildMonetResult(ack, false, false);
                } catch (Exception problem) {
                    RuntimeStateStore.failMonet(app, problem);
                    throw problem;
                }
            }
        }

        private static JSONObject buildMonetResult(JSONObject ack, boolean includePreviewFailed,
                boolean previewFailed) throws Exception {
            JSONObject out = new JSONObject();
            out.put("state", ack.getJSONObject("state"));
            if (ack.has("preview")) {
                out.put("preview", ack.getJSONObject("preview"));
            }
            out.put("canRollback", ack.optBoolean("canRollback", false));
            if (ack.has("rollbackConfig")) {
                out.put("rollbackConfig", ack.getJSONObject("rollbackConfig"));
            }
            if (includePreviewFailed) {
                out.put("previewFailed", previewFailed);
            }
            return out;
        }

        private static ModuleManagement.Action mapLauncherAction(String action) {
            switch (action) {
                case "install": return ModuleManagement.Action.INSTALL;
                case "enable": return ModuleManagement.Action.ENABLE;
                case "disable": return ModuleManagement.Action.DISABLE;
                case "update": return ModuleManagement.Action.UPDATE;
                case "uninstall": return ModuleManagement.Action.UNINSTALL;
                default: throw new IllegalArgumentException("不支持的 Launcher 操作: " + action);
            }
        }

        private static CliDispatcher.LauncherState toLauncherState(LauncherPlugins.Snapshot s) {
            List<String> actions = new ArrayList<>();
            for (ModuleManagement.Action action : s.actions()) {
                actions.add(action.name().toLowerCase(Locale.ROOT));
            }
            return new CliDispatcher.LauncherState(
                    s.kind, s.owner, s.text, s.installed, s.enabled, actions);
        }
    }
}
