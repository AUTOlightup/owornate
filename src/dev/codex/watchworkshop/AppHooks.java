package dev.codex.watchworkshop;

import android.content.Context;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;

/**
 * app-v1 插件的驻留组件（{@code targets}）与 control.sh 的统一编排。
 *
 * <p>组件经管理器自有运行环境（runtime v5）部署，与 Launcher 插件共用同一个 supervisor；
 * Settings 与 SystemUI 进程组件也由同一 supervisor 注入。顺序固定：启用时先让脚本发布配置并保持显示，
 * 再部署/启用组件并等待运行确认；停用时先让脚本恢复显示，再撤下组件。任何一步未确认都按
 * 失败报告，不把保存的意图当成已经生效。共享 WatchHide 环境需按迁移方案处理，这里拒绝部署。</p>
 */
final class AppHooks {
    private static final String CONTROL = "/data/user/0/dev.codex.watchworkshop/files/monet/runtime-manage.sh";
    private static final java.util.List<String> ACTIONS = Arrays.asList(
            "kind", "status", "fresh", "install", "enable", "disable", "update", "uninstall");

    private AppHooks() {}

    static boolean handles(PluginManifest manifest) {
        return manifest != null && manifest.app() && !manifest.targets.isEmpty();
    }

    interface Shell { String run(String action, String id) throws Exception; }

    /** Lifecycle for a page plugin with resident components; caller holds RuntimeSupport.LOCK. */
    static boolean perform(PluginRunner runner, Shell runtime, PluginManifest manifest, String action,
            Map<String, String> config) throws Exception {
        String id = manifest.id;
        switch (action) {
            case "enable": {
                requireOwn(runtime, id);
                boolean done = false;
                try {
                    if (!runner.perform(id, "enable", config)) throw new IOException("插件脚本未确认启用");
                    deploy(runtime, id, true);
                    done = true;
                    return true;
                } finally {
                    if (!done) rollback(runner, runtime, id, config);
                }
            }
            case "disable": {
                Exception first = null;
                // Restore the display through the live components before removing them.
                try { runner.perform(id, "disable", config); }
                catch (Exception e) { first = e; }
                if (deployable(runtime.run("kind", id))) {
                    String status = runtime.run("status", id);
                    if (status.equals("ready") || status.equals("installed")) {
                        runtime.run("disable", id);
                        if (!runtime.run("status", id).equals("disabled")) throw new IOException("驻留组件停用未确认");
                    }
                }
                if (first != null) throw first;
                return false;
            }
            case "uninstall": {
                perform(runner, runtime, manifest, "disable", config);
                if (deployable(runtime.run("kind", id)) && !runtime.run("status", id).equals("available")) {
                    runtime.run("uninstall", id);
                    if (!runtime.run("status", id).equals("available")) throw new IOException("驻留组件卸载未确认，保留插件包");
                }
                return runner.perform(id, "uninstall", config);
            }
            default:
                throw new IOException("不支持的插件操作");
        }
    }

    /** Brings the deployed components to the current package and the requested state. */
    static void deploy(Shell runtime, String id, boolean enable) throws Exception {
        String status = runtime.run("status", id);
        if (status.equals("available")) {
            runtime.run("install", id);
        } else if (status.equals("update") || runtime.run("fresh", id).equals("stale")) {
            runtime.run("update", id);
        }
        if (!enable) return;
        if (!runtime.run("status", id).equals("ready")) runtime.run("enable", id);
        String after = runtime.run("status", id);
        if (!after.equals("ready")) {
            throw new IOException(after.equals("installed") ? "驻留组件已部署，但启动未确认" : "驻留组件未就绪：" + after);
        }
    }

    private static void requireOwn(Shell runtime, String id) throws Exception {
        String kind = runtime.run("kind", id);
        switch (kind) {
            case "own":
            case "shared": return;
            case "shared-v13": throw new IOException("共享运行环境仍是 v13，需先按迁移方案升级到 v14，暂不能部署此插件的驻留组件。");
            case "setup": throw new IOException("请先完成管理器基础部署，再启用此插件。");
            default: throw new IOException("运行环境来源不明，请先检查。");
        }
    }

    private static void rollback(PluginRunner runner, Shell runtime, String id, Map<String, String> config) {
        try { runner.perform(id, "disable", config); } catch (Exception ignored) { }
        try {
            String status = runtime.run("status", id);
            if (status.equals("ready") || status.equals("installed")) runtime.run("disable", id);
        } catch (Exception ignored) { }
    }

    /** After an upgrade while enabled, the new package's components must actually run. */
    static void redeploy(Shell runtime, String id) throws Exception {
        requireOwn(runtime, id);
        deploy(runtime, id, true);
    }

    /** Own runtime (v5) and a migrated shared v14 environment both accept resident components. */
    private static boolean deployable(String kind) { return kind.equals("own") || kind.equals("shared"); }

    private static final String WIDGET = "/data/user/0/dev.codex.watchworkshop/files/widget-host/widget-manage.sh";

    /**
     * Routes to runtime-manage.sh in the own environment, or to widget-manage.sh's
     * {@code plugin} actions once the shared environment runs hook v14. {@code kind} decides
     * the route and is read first; it returns own, shared (v14), shared-v13, setup or conflict.
     */
    static Shell shell(AdbClient adb) {
        final String[] route = {null};
        return (action, id) -> {
            if (!ACTIONS.contains(action) || !PluginManifest.isSafeId(id)) throw new IllegalArgumentException("运行组件操作");
            if (action.equals("kind") || route[0] == null) {
                String kind = exec(adb, CONTROL + " kind '" + id + "'");
                if (kind.equals("shared")) kind = exec(adb, WIDGET + " plugin kind '" + id + "'");
                route[0] = kind.equals("shared") ? "shared" : "own";
                if (action.equals("kind")) return kind;
            }
            return route[0].equals("shared")
                    ? exec(adb, WIDGET + " plugin " + action + " '" + id + "'")
                    : exec(adb, CONTROL + " " + action + " '" + id + "'");
        };
    }

    private static String exec(AdbClient adb, String command) throws IOException {
        String output = adb.shell("sh " + command, 45000).trim();
        if (adb.exitCode() != 0) throw new IOException(output.isEmpty() ? "运行组件操作未完成" : message(output));
        int line = output.lastIndexOf('\n');
        return line < 0 ? output : output.substring(line + 1).trim();
    }

    private static String message(String output) {
        if (output.contains("SHARED_RUNTIME")) return "当前是共享运行环境，不能部署驻留组件";
        if (output.contains("SHARED_V13")) return "共享运行环境仍是 v13，需先升级到 v14";
        if (output.contains("SETUP_REQUIRED")) return "请先完成管理器基础部署";
        if (output.contains("START_UNCONFIRMED")) return "驻留组件启动未确认";
        if (output.contains("PLUGIN_REQUIRED") || output.contains("PLUGIN_INVALID")) return "插件组件文件缺失或无效";
        return "运行组件操作失败：" + output.substring(0, Math.min(output.length(), 200));
    }

    static void prepare(Context context) throws IOException { ModuleManager.prepare(context); }
}
