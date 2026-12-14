package dev.codex.watchworkshop;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** 外部插件只从应用私有安装目录执行；没有 exported shell/路径执行入口。 */
final class ExternalPlugins {
    private static final Map<String, PluginRepository> REPOSITORIES = new HashMap<>();
    private static final Map<String, Object> PLUGIN_LOCKS = new HashMap<>();

    private ExternalPlugins() {}

    private static Object pluginLock(String id) {
        synchronized (PLUGIN_LOCKS) {
            Object lock = PLUGIN_LOCKS.get(id);
            if (lock == null) {
                lock = new Object();
                PLUGIN_LOCKS.put(id, lock);
            }
            return lock;
        }
    }

    static PluginRepository repository(Context context) {
        File root = new File(context.getApplicationContext().getFilesDir(), "plugins");
        String key;
        try { key = root.getCanonicalPath(); }
        catch (IOException e) { key = root.getAbsolutePath(); }
        synchronized (REPOSITORIES) {
            PluginRepository repo = REPOSITORIES.get(key);
            if (repo == null) {
                repo = new PluginRepository(root);
                REPOSITORIES.put(key, repo);
            }
            return repo;
        }
    }

    static boolean run(Context context, String id, String action, Map<String, String> config) throws Exception {
        PluginRepository repository = repository(context);
        PluginManifest preloaded = repository.load(id);
        if (AppHooks.handles(preloaded) && !action.equals("status")) {
            synchronized (RuntimeSupport.LOCK) {
                synchronized (pluginLock(id)) {
                    PluginManifest manifest = repository.load(id);
                    if (manifest != null && ("enable".equals(action)
                            || "configure".equals(action) || "operate".equals(action))) {
                        manifest.requireCompatibleDevice(CurrentDevice.detect());
                    }
                    if (AppHooks.handles(manifest)) {
                        if (action.equals("disable") || action.equals("uninstall"))
                            context.getSharedPreferences("plugin_restore", 0).edit().remove(id + ".error").apply();
                        AppHooks.prepare(context);
                        boolean enabled;
                        try {
                            enabled = hookSession(context, repository,
                                    (runner, runtime) -> AppHooks.perform(runner, runtime, manifest, action, config));
                        } finally {
                            // An uninstall removes the package; drop its staged component sources too.
                            if (action.equals("uninstall")) AppHooks.prepare(context);
                        }
                        context.getSharedPreferences("plugin_restore", 0).edit().remove(id + ".error").apply();
                        return enabled;
                    }
                    return session(context, repository, runner -> {
                        if (action.equals("disable") || action.equals("uninstall"))
                            context.getSharedPreferences("plugin_restore", 0).edit().remove(id + ".error").apply();
                        boolean enabled = runner.perform(id, action, config);
                        context.getSharedPreferences("plugin_restore", 0).edit().remove(id + ".error").apply();
                        return enabled;
                    });
                }
            }
        }
        synchronized (pluginLock(id)) {
            PluginManifest manifest = repository.load(id);
            if (manifest != null && ("enable".equals(action)
                    || "configure".equals(action) || "operate".equals(action))) {
                manifest.requireCompatibleDevice(CurrentDevice.detect());
            }
            return session(context, repository, runner -> {
                if (action.equals("status")) return runner.read(id);
                // A manual choice supersedes any earlier startup diagnostic, even if stopping fails.
                if (action.equals("disable") || action.equals("uninstall"))
                    context.getSharedPreferences("plugin_restore", 0).edit().remove(id + ".error").apply();
                boolean enabled = runner.perform(id, action, config);
                context.getSharedPreferences("plugin_restore", 0).edit().remove(id + ".error").apply();
                return enabled;
            });
        }
    }

    /** Saves an app-v1 configuration document through control.sh configure. */
    static String configure(Context context, String id, String json) throws Exception {
        synchronized (pluginLock(id)) {
            PluginRepository repository = repository(context);
            PluginManifest manifest = repository.load(id);
            if (manifest != null) manifest.requireCompatibleDevice(CurrentDevice.detect());
            return session(context, repository, runner -> runner.configure(id, json));
        }
    }

    /** Runs one operation declared in the app-v1 manifest; never an arbitrary command. */
    static String operate(Context context, String id, String operation) throws Exception {
        synchronized (pluginLock(id)) {
            PluginRepository repository = repository(context);
            PluginManifest manifest = repository.load(id);
            if (manifest != null) manifest.requireCompatibleDevice(CurrentDevice.detect());
            return session(context, repository, runner -> runner.operate(id, operation));
        }
    }

    static PluginManifest importPackage(Context context, PluginRepository.Pending pending) throws Exception {
        synchronized (RuntimeSupport.LOCK) {
            SharedPreferences outcome = context.getSharedPreferences("plugin_import", 0);
            outcome.edit().clear().apply();
            try {
                return importVerified(context, pending);
            } catch (Exception failure) {
                String detail = failure.getMessage();
                if (detail == null || detail.isEmpty()) detail = failure.getClass().getSimpleName();
                // Finish recording on the worker, even if the importing Activity is gone.
                if (!outcome.edit().putString("id", pending.manifest.id).putString("token", pending.token)
                        .putString("error", detail).commit()) {
                    failure.addSuppressed(new java.io.IOException("无法保存插件导入失败原因"));
                }
                throw failure;
            }
        }
    }

    static String importFailure(Context context, String id, String pendingToken) {
        SharedPreferences outcome = context.getSharedPreferences("plugin_import", 0);
        if (!pendingToken.isEmpty() && !pendingToken.equals(outcome.getString("token", ""))) return "";
        return id.isEmpty() || id.equals(outcome.getString("id", ""))
                ? outcome.getString("error", "") : "";
    }

    private static PluginManifest importVerified(Context context, PluginRepository.Pending pending) throws Exception {
        synchronized (RuntimeSupport.LOCK) {
            synchronized (pluginLock(pending.manifest.id)) {
            PluginRepository repository = repository(context);
            pending.manifest.requireCompatibleDevice(CurrentDevice.detect());
            PluginManifest current = repository.load(pending.manifest.id);
            if (current == null) return repository.install(pending);
            repository.upgradeFrom(pending);
            if (current.runtime.equals(PluginManifest.LAUNCHER_RUNTIME)) {
                CaptureSettings.preserve(context, current);
                // Importing a new payload does not change the deployed runtime or shared Hook.
                return repository.upgrade(pending, installed -> {});
            }
            if (current.app()) {
                return hookSession(context, repository, (runner, runtime) -> {
                    boolean before = runner.read(current.id);
                    // A page plugin keeps its enabled intent; the new script must agree with it.
                    // Enabled resident components are redeployed and must run before the
                    // upgrade is committed; on failure the old package and components return.
                    try {
                        return repository.upgrade(pending, installed -> {
                            if (runner.read(installed.id) != before) {
                                throw new java.io.IOException("新版插件读取到的启停状态与升级前不一致，已恢复原包。");
                            }
                            if (before && AppHooks.handles(installed)) {
                                AppHooks.prepare(context);
                                try { AppHooks.redeploy(runtime, installed.id); }
                                catch (Exception e) {
                                    throw new java.io.IOException("新版驻留组件未确认运行，已恢复原包：" + e.getMessage(), e);
                                }
                            }
                            if (!current.statePublisher.isEmpty() && installed.statePublisher.isEmpty()) {
                                runner.withdrawHidePublisher(current);
                            }
                        });
                    } catch (Exception failure) {
                        if (before && AppHooks.handles(current)) {
                            try { AppHooks.prepare(context); AppHooks.redeploy(runtime, current.id); }
                            catch (Exception restore) { failure.addSuppressed(restore); }
                        }
                        if (current.statePublisher.isEmpty() && !pending.manifest.statePublisher.isEmpty()) {
                            try { runner.withdrawHidePublisher(pending.manifest); }
                            catch (Exception withdraw) { failure.addSuppressed(withdraw); }
                        }
                        throw failure;
                    }
                });
            }
            return session(context, repository, runner -> {
                boolean before = runner.read(current.id);
                if (before) throw new java.io.IOException("请先停用此插件，再升级；原包和配置未更改。");
                return repository.upgrade(pending, installed -> {
                    if (runner.read(installed.id)) throw new java.io.IOException("新版插件未保持停用状态，已拒绝升级。");
                });
            });
            }
        }
    }

    private interface Body<T> { T run(PluginRunner runner) throws Exception; }
    private interface HookBody<T> { T run(PluginRunner runner, AppHooks.Shell runtime) throws Exception; }

    /** One root session for both control.sh and the runtime manager. */
    private static <T> T hookSession(Context context, PluginRepository repository, HookBody<T> body) throws Exception {
        return RootShell.session(context, 1800, 35000, adb -> body.run(new PluginRunner(repository, command -> {
            String output = adb.shell(command, 20000);
            return new PluginRunner.Result(adb.exitCode(), output);
        }), AppHooks.shell(adb)));
    }

    private static <T> T session(Context context, PluginRepository repository, Body<T> body) throws Exception {
        return RootShell.session(context, 1800, 15000, adb -> body.run(new PluginRunner(repository, command -> {
            String output = adb.shell(command, 20000);
            return new PluginRunner.Result(adb.exitCode(), output);
        })));
    }
}
