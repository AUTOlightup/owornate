package dev.codex.watchworkshop;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * shell-v1 与 app-v1 的执行协议。Shell 由已认证的 RootShell 提供；本类也能在 JVM 中测试。
 * 两种 runtime 的生命周期回执和确认顺序相同；app-v1 另有页面声明的操作和 JSON 配置。
 */
final class PluginRunner {
    interface Shell { Result run(String command) throws Exception; }
    static final class Result {
        final int code;
        final String output;
        Result(int code, String output) { this.code = code; this.output = output; }
    }

    static final int MAX_OPERATION_RESULT = 64 * 1024;
    private static final String OPERATION_RECEIPT = "OWORNATE_APP_V1 ";

    private final PluginRepository repository;
    private final Shell shell;

    PluginRunner(PluginRepository repository, Shell shell) {
        this.repository = repository;
        this.shell = shell;
    }

    boolean read(String id) throws Exception {
        PluginManifest manifest = scripted(id);
        if (manifest.app()) return invokeApp(id, "status", repository.appConfigFile(id));
        return invoke(id, "status", repository.config(id));
    }

    /** Withdraw a capability when an upgrade removes it or rolls back to a pre-protocol package. */
    void withdrawHidePublisher(PluginManifest publisher) throws Exception {
        if (!"hide-v1".equals(publisher.statePublisher) || !PluginManifest.isSafeId(publisher.id)) return;
        String value = "{\"version\":1,\"publisher\":\"" + publisher.id + "\",\"state\":\"unavailable\"}";
        execute(publisher.id, "settings put system 'owornate_hide_public." + publisher.id + "' '" + value + "'");
    }

    /** 成功回执后另查真实状态；停用/卸载不删除配置和插件数据。 */
    boolean perform(String id, String action, Map<String, String> config) throws Exception {
        if (!action.equals("enable") && !action.equals("disable")
                && !action.equals("configure") && !action.equals("uninstall")) {
            throw new IOException("不支持的插件操作");
        }
        PluginManifest manifest = scripted(id);
        if (manifest.app() && action.equals("configure")) {
            throw new IOException("app-v1 配置请通过页面保存");
        }
        Map<String, String> previous = repository.config(id);
        Map<String, String> next = action.equals("configure") ? manifest.validateConfig(config) : previous;
        // A failed stop must never turn into an automatic re-enable on the next boot.
        if (action.equals("disable") || action.equals("uninstall")) repository.setRestoreRequested(id, false);
        // Stop must reach the script even if its previous status cannot be read.
        boolean before = !action.equals("uninstall") && !action.equals("disable") && read(id);
        if (action.equals("uninstall") && lifecycle(manifest, id, "disable", previous)) {
            throw new IOException("插件未确认停用，保留安装包");
        }
        boolean expected = action.equals("enable") || (action.equals("configure") && before);
        boolean result = lifecycle(manifest, id, action, next);
        boolean observed = lifecycle(manifest, id, "status", next);
        if (result != expected || observed != expected) throw new IOException("插件操作结果未确认，请重新读取状态");
        if (action.equals("configure")) repository.saveConfig(id, next);
        if (action.equals("enable") && manifest.restoreOnBoot) repository.setRestoreRequested(id, true);
        if (action.equals("uninstall")) repository.remove(id);
        return observed;
    }

    /**
     * Applies an app-v1 configuration document. The script sees the candidate; it is saved only
     * when configure succeeds and the enabled state is the same before, in the receipt and after.
     */
    String configure(String id, String json) throws Exception {
        PluginManifest manifest = scripted(id);
        if (!manifest.app()) throw new IOException("仅 app-v1 插件使用页面配置");
        boolean before = read(id);
        File candidate = repository.stageAppConfig(id, json);
        boolean committed = false;
        try {
            boolean result = invokeApp(id, "configure", candidate);
            boolean observed = invokeApp(id, "status", candidate);
            if (result != before || observed != before) {
                throw new IOException("配置后启停状态发生变化，未保存新配置");
            }
            String saved = repository.commitAppConfig(id);
            committed = true;
            return saved;
        } finally {
            if (!committed) repository.discardAppConfig(id);
        }
    }

    /** Runs one operation declared by the page plugin and returns its JSON object. */
    String operate(String id, String operation) throws Exception {
        PluginManifest manifest = scripted(id);
        if (!manifest.app() || !manifest.operations.contains(operation)) {
            throw new IOException("插件没有声明此操作");
        }
        return parseOperationResult(execute(id, appCommand(repository.packageDir(id),
                repository.dataDir(id), operation, repository.appConfigFile(id))));
    }

    /** Only a trusted installed package with a successful prior enable may restore. */
    boolean restore(String id) throws Exception {
        PluginManifest manifest = repository.load(id);
        if (manifest == null || !manifest.restoreOnBoot || !repository.restoreRequested(id)) return false;
        scripted(id);
        Map<String, String> config = repository.config(id);
        boolean result = lifecycle(manifest, id, "restore", config);
        boolean observed = lifecycle(manifest, id, "status", config);
        if (result != observed) throw new IOException("插件自动恢复状态未确认");
        return observed;
    }

    private PluginManifest scripted(String id) throws IOException {
        PluginManifest manifest = repository.load(id);
        if (manifest == null) throw new IOException("插件未安装");
        if (!manifest.runtime.equals(PluginManifest.SHELL_RUNTIME) && !manifest.app()) {
            throw new IOException("请使用 Launcher 插件管理入口");
        }
        return manifest;
    }

    private boolean lifecycle(PluginManifest manifest, String id, String action,
            Map<String, String> config) throws Exception {
        return manifest.app() ? invokeApp(id, action, repository.appConfigFile(id))
                : invoke(id, action, config);
    }

    private boolean invoke(String id, String action, Map<String, String> config) throws Exception {
        PluginManifest manifest = scripted(id);
        if (manifest.app()) throw new IOException("app-v1 插件没有声明式设置");
        return parseStatus(execute(id, command(repository.packageDir(id), repository.dataDir(id),
                action, manifest.validateConfig(config))));
    }

    private boolean invokeApp(String id, String action, File config) throws Exception {
        if (!scripted(id).app()) throw new IOException("插件不是 app-v1");
        return parseStatus(execute(id, appCommand(repository.packageDir(id), repository.dataDir(id),
                action, config)));
    }

    private String execute(String id, String command) throws Exception {
        Result result = shell.run(command);
        String output = result.output.trim();
        if (result.code != 0) {
            if (output.contains("OW_PLUGIN_BUSY")) throw new IOException("插件上次操作仍在执行，请稍后重新读取");
            if (output.contains("OW_PLUGIN_DEVICE")) throw new IOException("此插件仅支持 OW20W1 / A.92 或 OWW211 / A.142 (armv7)");
            if (output.contains("OW_PLUGIN_ROOT")) throw new IOException("插件需要管理器的 root 授权");
            throw new IOException("插件执行失败（" + result.code + "）："
                    + output.substring(0, Math.min(output.length(), 300)));
        }
        return output;
    }

    static boolean parseStatus(String output) throws IOException {
        if (output.length() > 8192) throw new IOException("插件回执过长");
        String last = lastLine(output);
        if (last.equals("OWORNATE_PLUGIN_V1 enabled")) return true;
        if (last.equals("OWORNATE_PLUGIN_V1 disabled")) return false;
        throw new IOException("插件没有返回有效状态");
    }

    /** The final line must be the receipt prefix followed by exactly one JSON object. */
    static String parseOperationResult(String output) throws IOException {
        String last = lastLine(output);
        if (!last.startsWith(OPERATION_RECEIPT)) throw new IOException("插件操作没有返回有效结果");
        String json = last.substring(OPERATION_RECEIPT.length()).trim();
        if (json.length() > MAX_OPERATION_RESULT) throw new IOException("插件操作结果超过 64KiB");
        try {
            JSONTokener tokener = new JSONTokener(json);
            Object value = tokener.nextValue();
            if (!(value instanceof JSONObject) || tokener.nextClean() != 0) {
                throw new IOException("插件操作结果必须是一个 JSON 对象");
            }
            return value.toString();
        } catch (JSONException e) {
            throw new IOException("插件操作结果不是有效 JSON", e);
        }
    }

    private static String lastLine(String output) {
        String trimmed = output.trim();
        int line = trimmed.lastIndexOf('\n');
        return trimmed.substring(line + 1).trim();
    }

    static String command(File packageDir, File dataDir, String action,
            Map<String, String> config) throws IOException {
        if (!action.matches("status|enable|disable|configure|uninstall|restore")) throw new IOException("插件动作无效");
        StringBuilder command = prefix(dataDir);
        for (Map.Entry<String, String> setting : config.entrySet()) {
            if (!setting.getKey().matches("[a-z][a-z0-9_]{0,31}")) throw new IOException("插件设置键无效");
            command.append("export OW_SETTING_").append(setting.getKey()).append('=')
                    .append(quote(setting.getValue())).append("; ");
        }
        command.append("sh ").append(quote(new File(packageDir, "plugin.sh").getCanonicalPath()))
                .append(' ').append(quote(action));
        return command.toString();
    }

    /** app-v1: lifecycle actions or a declared operation name; configuration comes from a file. */
    static String appCommand(File packageDir, File dataDir, String action, File config)
            throws IOException {
        if (!action.matches("[a-z][a-z0-9_]{0,31}")) throw new IOException("插件动作无效");
        StringBuilder command = prefix(dataDir);
        command.append("export OW_PLUGIN_CONFIG=").append(quote(config.getCanonicalPath())).append("; ");
        command.append("export OW_PLUGIN_PACKAGE=").append(quote(packageDir.getCanonicalPath())).append("; ");
        command.append("sh ").append(quote(new File(packageDir, "control.sh").getCanonicalPath()))
                .append(' ').append(quote(action));
        return command.toString();
    }

    private static StringBuilder prefix(File dataDir) throws IOException {
        String data = quote(dataDir.getCanonicalPath());
        String lock = quote(new File(dataDir, ".operation-lock").getCanonicalPath());
        String owner = quote(new File(dataDir, ".operation-lock/boot").getCanonicalPath());
        StringBuilder command = new StringBuilder(
                "[ \"$(id -u)\" = 0 ] || { echo OW_PLUGIN_ROOT; exit 1; }; "
                + "owModel=$(getprop ro.product.model); owDisp=$(getprop ro.build.display.id); "
                + "owSdk=$(getprop ro.build.version.sdk); owAbi=$(getprop ro.product.cpu.abi); "
                + "[ \"$owAbi\" = armeabi-v7a ] && { { [ \"$owModel\" = OW20W1 ] && [ \"$owDisp\" = OW20W1_11_A.92 ] && [ \"$owSdk\" = 27 ]; } "
                + "|| { [ \"$owModel\" = OWW211 ] && [ \"$owDisp\" = OWW211_11_A.142 ] && [ \"$owSdk\" = 30 ]; }; } "
                + "|| { echo OW_PLUGIN_DEVICE; exit 1; }; ");
        command.append("owLockBoot=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null || true); ");
        command.append("if ! mkdir ").append(lock).append(" 2>/dev/null; then ");
        command.append("owOldBoot=$(cat ").append(owner).append(" 2>/dev/null || true); ");
        command.append("[ -n \"$owLockBoot\" ] && [ -n \"$owOldBoot\" ] && [ \"$owOldBoot\" != \"$owLockBoot\" ] && rm -f ")
                .append(owner).append(" && rmdir ").append(lock).append(" && mkdir ").append(lock)
                .append(" || { echo OW_PLUGIN_BUSY; exit 1; }; fi; ");
        command.append("printf '%s\\n' \"$owLockBoot\" > ").append(owner).append("; ");
        command.append("trap ").append(quote("rm -f " + owner + "; rmdir " + lock + " 2>/dev/null")).append(" 0; ");
        command.append("export OW_PLUGIN_DATA=").append(data).append("; ");
        return command;
    }

    static String quote(String value) { return "'" + value.replace("'", "'\"'\"'") + "'"; }
}
