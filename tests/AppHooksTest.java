package dev.codex.watchworkshop;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Ordering and confirmation of AppHooks for an app-v1 package with resident components.
 * The real dev.owornate.hide package is staged through the production parser; control.sh and
 * the runtime manager are scripted, so this checks the manager's sequencing only.
 *   java AppHooksTest <runtime-dir> <hide.owo>
 */
public final class AppHooksTest {
    private static int checks;
    private static Path root;
    private static byte[] archive;

    private AppHooksTest() {}

    public static void main(String[] args) throws Exception {
        root = Paths.get(args[0]);
        archive = Files.readAllBytes(Paths.get(args[1]));
        realPackage();
        enableFromAvailable();
        enableStaleAndReady();
        enableFailureRollsBack();
        refusedEnvironments();
        disableOrder();
        uninstallOrder();
        sharedRouting();
        System.out.println("AppHooksTest: OK (8 cases, " + checks + " checks)");
    }

    static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        checks++;
    }

    /** control.sh receipts; every command is logged as "script:<action>". */
    static final class Script implements PluginRunner.Shell {
        final List<String> log;
        boolean enabled, failDisable;
        Script(List<String> log) { this.log = log; }
        @Override public PluginRunner.Result run(String command) {
            int end = command.lastIndexOf('\'');
            String action = command.substring(command.lastIndexOf('\'', end - 1) + 1, end);
            check(command.contains("control.sh' '" + action + "'"), "control.sh runs from the package");
            log.add("script:" + action);
            if (action.equals("enable")) enabled = true;
            if (action.equals("disable") || action.equals("uninstall")) {
                if (failDisable && action.equals("disable")) return new PluginRunner.Result(5, "隐藏组件没有响应");
                enabled = false;
            }
            return new PluginRunner.Result(0, "OWORNATE_PLUGIN_V1 " + (enabled ? "enabled" : "disabled"));
        }
    }

    /** runtime-manage.sh state machine for one module. */
    static final class Runtime implements AppHooks.Shell {
        final List<String> log;
        String kind = "own", status = "available", fresh = "fresh";
        boolean startFails;
        Runtime(List<String> log) { this.log = log; }
        @Override public String run(String action, String id) throws IOException {
            check(id.equals("dev.owornate.hide"), "runtime calls carry only the plugin id");
            if (!action.equals("kind") && !action.equals("status") && !action.equals("fresh")) log.add("runtime:" + action);
            switch (action) {
                case "kind": return kind;
                case "status": return status;
                case "fresh": return fresh;
                case "install": status = "disabled"; fresh = "fresh"; return "INSTALLED";
                case "update": fresh = "fresh"; return "UPDATED";
                case "enable":
                    status = startFails ? "installed" : "ready";
                    if (startFails) throw new IOException("组件启动未就绪");
                    return "ENABLED";
                case "disable": status = "disabled"; return "DISABLED_OR_REMOVED";
                case "uninstall": status = "available"; return "DISABLED_OR_REMOVED";
                default: throw new IOException("unexpected " + action);
            }
        }
    }

    static final class Fixture {
        final List<String> log = Collections.synchronizedList(new ArrayList<>());
        final PluginRepository repository;
        final PluginManifest manifest;
        final Script script = new Script(log);
        final Runtime runtime = new Runtime(log);
        final PluginRunner runner;
        Fixture(String name) throws Exception {
            Path dir = root.resolve(name);
            Files.createDirectories(dir);
            repository = new PluginRepository(dir.toFile());
            manifest = repository.install(repository.stage(new ByteArrayInputStream(archive)));
            runner = new PluginRunner(repository, script);
        }
        boolean perform(String action) throws Exception { return AppHooks.perform(runner, runtime, manifest, action, null); }
    }

    static void realPackage() throws Exception {
        Fixture f = new Fixture("package");
        check(f.manifest.id.equals("dev.owornate.hide") && f.manifest.app(), "real hide package is app-v1");
        check(f.manifest.targets.equals(Arrays.asList("launcher", "settings", "systemui")), "declares all three targets");
        check("hide-v1".equals(f.manifest.statePublisher), "declares the public hide publisher");
        check(f.manifest.operations.equals(Arrays.asList("hide", "show", "state", "tiles", "legacy")), "declared operations");
        check(AppHooks.handles(f.manifest), "handled by AppHooks");
        check(f.repository.payload(f.manifest.id, "hooks/launcher.js").length > 1000
                && f.repository.payload(f.manifest.id, "hooks/settings.js").length > 500
                && f.repository.payload(f.manifest.id, "hooks/systemui.js").length > 500, "all hook payloads readable");
        check(f.repository.pageFile(f.manifest.id, "index.html") != null, "page entry present");
    }

    static void enableFromAvailable() throws Exception {
        Fixture f = new Fixture("enable");
        check(f.perform("enable"), "enable returns enabled");
        check(f.log.equals(Arrays.asList("script:status", "script:enable", "script:status",
                "runtime:install", "runtime:enable")), "script first, then install and enable: " + f.log);
        check(f.runtime.status.equals("ready"), "components ready");
    }

    static void enableStaleAndReady() throws Exception {
        Fixture f = new Fixture("stale");
        f.runtime.status = "disabled"; f.runtime.fresh = "stale";
        f.perform("enable");
        check(f.log.contains("runtime:update") && f.log.indexOf("runtime:update") < f.log.indexOf("runtime:enable"),
                "stale components updated before enabling: " + f.log);
        Fixture g = new Fixture("ready");
        g.runtime.status = "ready";
        g.perform("enable");
        check(!g.log.contains("runtime:install") && !g.log.contains("runtime:update") && !g.log.contains("runtime:enable"),
                "fresh ready components are left alone: " + g.log);
    }

    static void enableFailureRollsBack() throws Exception {
        Fixture f = new Fixture("rollback");
        f.runtime.startFails = true;
        try { f.perform("enable"); throw new AssertionError("start failure must throw"); }
        catch (IOException expected) { check(expected.getMessage().contains("组件启动未就绪"), "start failure reported"); }
        check(!f.script.enabled, "script intent rolled back to disabled");
        check(f.log.indexOf("runtime:disable") > f.log.indexOf("runtime:enable"), "components disabled again: " + f.log);
        check(f.runtime.status.equals("disabled"), "runtime left disabled");
    }

    static void refusedEnvironments() throws Exception {
        for (String kind : Arrays.asList("shared-v13", "setup", "conflict")) {
            Fixture f = new Fixture("refuse-" + kind);
            f.runtime.kind = kind;
            try { f.perform("enable"); throw new AssertionError("enable must be refused in " + kind); }
            catch (IOException expected) { check(true, kind); }
            check(!f.log.contains("script:enable") && f.log.stream().noneMatch(s -> s.startsWith("runtime:")),
                    kind + ": nothing started: " + f.log);
        }
    }

    static void disableOrder() throws Exception {
        Fixture f = new Fixture("disable");
        f.perform("enable");
        f.log.clear();
        check(!f.perform("disable"), "disable returns disabled");
        check(f.log.indexOf("script:disable") >= 0 && f.log.indexOf("script:disable") < f.log.indexOf("runtime:disable"),
                "display restored by the script before components are removed: " + f.log);
        Fixture g = new Fixture("disable-fail");
        g.perform("enable");
        g.script.failDisable = true;
        g.log.clear();
        try { g.perform("disable"); throw new AssertionError("script failure must surface"); }
        catch (IOException expected) { check(expected.getMessage().contains("没有响应"), "script failure reported"); }
        check(g.log.contains("runtime:disable") && g.runtime.status.equals("disabled"),
                "components are still removed when the script could not confirm: " + g.log);
    }

    static void uninstallOrder() throws Exception {
        Fixture f = new Fixture("uninstall");
        f.perform("enable");
        f.log.clear();
        check(!f.perform("uninstall"), "uninstall returns disabled");
        int scriptDisable = f.log.indexOf("script:disable"), runtimeDisable = f.log.indexOf("runtime:disable"),
                runtimeUninstall = f.log.indexOf("runtime:uninstall"), scriptUninstall = f.log.indexOf("script:uninstall");
        check(scriptDisable >= 0 && scriptDisable < runtimeDisable && runtimeDisable < runtimeUninstall
                && runtimeUninstall < scriptUninstall, "uninstall order: " + f.log);
        check(f.repository.load("dev.owornate.hide") == null, "package removed after confirmation");
        check(f.repository.dataDir("dev.owornate.hide").isDirectory(), "plugin data kept");
    }

    /** AppHooks.shell picks runtime-manage.sh or widget-manage.sh's plugin actions from the kind. */
    static void sharedRouting() throws Exception {
        for (String shared : Arrays.asList("shared", "shared-v13")) {
            List<String> commands = new ArrayList<>();
            AdbClient adb = new AdbClient((command, timeout) -> {
                commands.add(command);
                String out = command.contains("runtime-manage.sh kind") ? "shared"
                        : command.contains("plugin kind") ? shared : "disabled";
                return new AdbClient.Reply(0, "noise\n" + out + "\n");
            });
            AppHooks.Shell shell = AppHooks.shell(adb);
            check(shell.run("kind", "dev.owornate.hide").equals(shared), shared + ": kind answers from widget-manage");
            check(shell.run("status", "dev.owornate.hide").equals("disabled"), shared + ": status answered");
            check(commands.get(0).contains("monet/runtime-manage.sh kind 'dev.owornate.hide'"), "kind asks the runtime manager first");
            check(commands.get(1).contains("widget-host/widget-manage.sh plugin kind 'dev.owornate.hide'"), "then the shared script");
            check(commands.get(2).contains(shared.equals("shared") ? "widget-host/widget-manage.sh plugin status 'dev.owornate.hide'" : "monet/runtime-manage.sh status 'dev.owornate.hide'"),
                    "v14 routes actions to plugin actions; a v13 environment is never deployed to");
        }
        List<String> own = new ArrayList<>();
        AdbClient adb = new AdbClient((command, timeout) -> {
            own.add(command);
            return new AdbClient.Reply(0, command.contains(" kind ") ? "own\n" : "ready\n");
        });
        AppHooks.Shell shell = AppHooks.shell(adb);
        check(shell.run("status", "dev.owornate.hide").equals("ready"), "own: status without an explicit kind");
        check(own.get(0).contains("runtime-manage.sh kind") && own.get(1).contains("runtime-manage.sh status"),
                "kind is resolved lazily and actions stay on the runtime manager");
        try { shell.run("rm -rf", "dev.owornate.hide"); throw new AssertionError("unknown action must throw"); }
        catch (IllegalArgumentException expected) { check(true, "unknown action rejected"); }
        try { shell.run("status", "bad id;x"); throw new AssertionError("bad id must throw"); }
        catch (IllegalArgumentException expected) { check(true, "unsafe id rejected"); }
    }
}
