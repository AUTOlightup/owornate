package dev.codex.watchworkshop;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Pure Java 8 dispatcher for the local root ADB CLI channel.
 *
 * <p>No Android SDK types are imported here so the entire protocol and validation logic can be
 * exercised directly on a desktop JVM.
 */
final class CliDispatcher {
    static final int PROTOCOL = 1;
    static final int MAX_REQUEST_BYTES = 256 * 1024;
    static final long MAX_INBOX_FILE_BYTES = 2L * 1024 * 1024;

    private static final Pattern INBOX_FILE = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.owo$");
    private static final Pattern SEED_HEX = Pattern.compile(
            "^#(?:[0-9a-fA-F]{6}|[Ff]{2}[0-9a-fA-F]{6})$");

    private CliDispatcher() {}

    static final class LauncherState {
        final String kind;
        final String owner;
        final String message;
        final boolean installed;
        final Boolean enabled;
        final List<String> actions;

        LauncherState(String kind, String owner, String message, boolean installed,
                Boolean enabled, List<String> actions) {
            this.kind = kind == null ? "" : kind;
            this.owner = owner == null ? "" : owner;
            this.message = message == null ? "" : message;
            this.installed = installed;
            this.enabled = enabled;
            this.actions = actions == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(actions));
        }
    }

    interface Host {
        String packageName();
        int appVersionCode();
        String appVersionName();
        int pid();
        PluginRepository repository();
        File inboxDir();
        PluginManifest importPackage(PluginRepository.Pending pending) throws Exception;
        LauncherState readLauncher(String feature) throws Exception;
        LauncherState executeLauncher(String feature, String action) throws Exception;
        boolean runExternal(String id, String action, Map<String, String> config) throws Exception;
        String configureApp(String id, String json) throws Exception;
        String operateApp(String id, String operation) throws Exception;
        JSONObject monetStatus(boolean withPreview) throws Exception;
        JSONObject monetSet(String mode, Integer seed, Boolean corners) throws Exception;
        JSONObject monetRollback() throws Exception;
    }

    static final class Response {
        final boolean ok;
        final JSONObject json;

        private Response(boolean ok, JSONObject json) {
            this.ok = ok;
            this.json = json;
        }

        String base64Payload() {
            return Base64.getEncoder().encodeToString(
                    json.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    static final class CliException extends Exception {
        final String code;

        CliException(String code, String message) {
            super(message);
            this.code = code;
        }

        CliException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }
    }

    static Response dispatch(Host host, String method, String rawBase64) {
        try {
            if (host == null) throw new IllegalStateException("CLI host missing");
            if (method == null || method.trim().isEmpty()) {
                throw new CliException("INVALID_METHOD", "缺少 method 参数");
            }
            JSONObject req = decodeRequest(rawBase64);
            JSONObject data = route(host, method.trim(), req);
            return successResponse(data);
        } catch (CliException e) {
            return errorResponse(e.code, safeMessage(e, "CLI 请求无效"));
        } catch (IllegalArgumentException e) {
            return errorResponse("INVALID_ARGUMENT", safeMessage(e, "参数无效"));
        } catch (Exception e) {
            return errorResponse("FAILED", safeMessage(e, "操作失败"));
        }
    }

    static Response errorResponse(String code, String message) {
        try {
            JSONObject json = new JSONObject()
                    .put("protocol", PROTOCOL)
                    .put("ok", false)
                    .put("code", code == null || code.isEmpty() ? "FAILED" : code)
                    .put("error", message == null || message.isEmpty() ? "操作失败" : message);
            return new Response(false, json);
        } catch (JSONException fatal) {
            throw new IllegalStateException(fatal);
        }
    }

    private static Response successResponse(JSONObject data) throws JSONException {
        JSONObject json = new JSONObject()
                .put("protocol", PROTOCOL)
                .put("ok", true)
                .put("data", data == null ? new JSONObject() : data);
        return new Response(true, json);
    }

    static JSONObject decodeRequest(String base64OrNull) throws CliException {
        if (base64OrNull == null || base64OrNull.trim().isEmpty()) {
            return new JSONObject();
        }
        final byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64OrNull.trim());
        } catch (IllegalArgumentException e) {
            throw new CliException("INVALID_REQUEST", "请求 payload 不是有效的 Base64", e);
        }
        if (bytes.length > MAX_REQUEST_BYTES) {
            throw new CliException("INVALID_REQUEST", "请求 payload 超过 256 KiB");
        }
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new CliException("INVALID_REQUEST", "请求 payload 不是有效的 UTF-8", e);
        }
        if (text.trim().isEmpty()) {
            return new JSONObject();
        }
        try {
            JSONTokener tokener = new JSONTokener(text);
            Object parsed = tokener.nextValue();
            if (!(parsed instanceof JSONObject) || tokener.nextClean() != 0) {
                throw new CliException("INVALID_REQUEST", "请求 payload 必须是单个 JSON 对象");
            }
            return (JSONObject) parsed;
        } catch (JSONException e) {
            throw new CliException("INVALID_REQUEST", "请求 JSON 无法解析", e);
        }
    }

    private static JSONObject route(Host host, String method, JSONObject req) throws Exception {
        switch (method) {
            case "ping":
                return handlePing(host);
            case "list":
                return handleList(host, req);
            case "status":
                return handleStatus(host, req);
            case "import":
                return handleImport(host, req);
            case "install":
                return handleInstall(host, req);
            case "enable":
                return handleEnable(host, req);
            case "disable":
                return handleDisable(host, req);
            case "update":
                return handleUpdate(host, req);
            case "uninstall":
                return handleUninstall(host, req);
            case "configure":
                return handleConfigure(host, req);
            case "operate":
                return handleOperate(host, req);
            case "monet_status":
                return handleMonetStatus(host, req);
            case "monet_set":
                return handleMonetSet(host, req);
            case "monet_rollback":
                return host.monetRollback();
            default:
                throw new CliException("INVALID_METHOD", "不支持的 method: " + method);
        }
    }

    private static JSONObject handlePing(Host host) throws JSONException {
        return new JSONObject()
                .put("protocol", PROTOCOL)
                .put("package", host.packageName())
                .put("versionCode", host.appVersionCode())
                .put("versionName", host.appVersionName())
                .put("pid", host.pid());
    }

    private static JSONObject handleList(Host host, JSONObject req) throws Exception {
        boolean live = optBooleanStrict(req, "live", false);
        List<PluginManifest> manifests = host.repository().list();
        JSONArray plugins = new JSONArray();
        for (PluginManifest m : manifests) {
            JSONObject item = new JSONObject()
                    .put("id", m.id)
                    .put("name", m.name)
                    .put("runtime", m.runtime)
                    .put("versionName", m.versionName)
                    .put("versionCode", m.versionCode)
                    .put("feature", m.feature())
                    .put("targets", new JSONArray(m.targets))
                    .put("operations", new JSONArray(m.operations))
                    .put("restoreOnBoot", m.restoreOnBoot);
            if (live) {
                try {
                    item.put("live", buildStatusData(host, m));
                } catch (Exception e) {
                    item.put("statusError", safeMessage(e, "读取实时状态失败"));
                }
            }
            plugins.put(item);
        }
        return new JSONObject().put("plugins", plugins);
    }

    private static JSONObject handleStatus(Host host, JSONObject req) throws Exception {
        String id = requireIdArg(req);
        PluginManifest m = requireInstalled(host, id);
        return buildStatusData(host, m);
    }

    private static JSONObject handleImport(Host host, JSONObject req) throws Exception {
        String file = requireStringArg(req, "file");
        boolean apply = optBooleanStrict(req, "apply", false);
        boolean enable = optBooleanStrict(req, "enable", false);
        if (!INBOX_FILE.matcher(file).matches()) {
            throw new CliException("INVALID_ARGUMENT", "非法的收件箱文件名: " + file);
        }
        File inboxFile = host.inboxDir();
        if (inboxFile == null) {
            throw new CliException("FAILED", "CLI 收件箱目录不可用");
        }
        Path inbox = inboxFile.toPath().toAbsolutePath().normalize();
        Path target = inbox.resolve(file).normalize();
        if (target.getParent() == null || !target.getParent().equals(inbox)) {
            throw new CliException("INVALID_ARGUMENT", "非法的收件箱文件路径");
        }
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new CliException("NOT_FOUND", "导入文件不存在: " + file);
        }
        if (Files.isSymbolicLink(target) || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new CliException("INVALID_ARGUMENT", "导入文件必须是常规非符号链接文件");
        }
        long size = Files.size(target);
        if (size <= 0 || size > MAX_INBOX_FILE_BYTES) {
            throw new CliException("INVALID_ARGUMENT", "导入文件大小超出限制");
        }

        PluginRepository repo = host.repository();
        try {
            PluginRepository.Pending pending;
            try (InputStream in = Files.newInputStream(target)) {
                pending = repo.stage(in);
            }
            PluginManifest previous = repo.load(pending.manifest.id);
            boolean upgraded = previous != null;
            PluginManifest installed;
            boolean imported = false;
            try {
                installed = host.importPackage(pending);
                imported = true;
            } finally {
                if (!imported) {
                    try {
                        repo.cancel(pending);
                    } catch (Exception ignored) {
                    }
                }
            }

            JSONObject data = new JSONObject()
                    .put("id", installed.id)
                    .put("name", installed.name)
                    .put("runtime", installed.runtime)
                    .put("versionName", installed.versionName)
                    .put("versionCode", installed.versionCode)
                    .put("upgraded", upgraded);
            if (upgraded) {
                data.put("previousVersionCode", previous.versionCode);
            }

            boolean applied = false;
            String actionExecuted = null;
            JSONObject statusData = null;

            if (apply || enable) {
                if (PluginManifest.LAUNCHER_RUNTIME.equals(installed.runtime)) {
                    String feature = installed.feature();
                    LauncherState current = host.readLauncher(feature);
                    if (apply) {
                        actionExecuted = (!current.installed || "available".equals(current.kind))
                                ? "install" : "update";
                        current = host.executeLauncher(feature, actionExecuted);
                    }
                    if (enable && !Boolean.TRUE.equals(current.enabled)) {
                        String enableAction = "available".equals(current.kind) ? "install" : "enable";
                        current = host.executeLauncher(feature, enableAction);
                        actionExecuted = enableAction;
                    }
                    applied = true;
                    statusData = buildLauncherStatus(installed, current);
                } else {
                    if (enable || (apply && !upgraded)) {
                        boolean running = host.runExternal(installed.id, "enable", null);
                        actionExecuted = "enable";
                        statusData = buildExternalStatus(host, installed, running);
                    } else {
                        // Upgraded app-v1 / shell-v1: app-v1 was already redeployed inside importPackage.
                        statusData = buildStatusData(host, installed);
                    }
                    applied = true;
                }
            }

            data.put("applied", applied);
            if (actionExecuted != null) {
                data.put("actionExecuted", actionExecuted);
            }
            if (statusData != null) {
                data.put("status", statusData);
            }
            return data;
        } finally {
            try {
                Files.deleteIfExists(target);
            } catch (IOException ignored) {
            }
        }
    }

    private static JSONObject handleInstall(Host host, JSONObject req) throws Exception {
        String id = requireIdArg(req);
        PluginManifest m = requireInstalled(host, id);
        if (!PluginManifest.LAUNCHER_RUNTIME.equals(m.runtime)) {
            throw new CliException("UNSUPPORTED", "仅 launcher-v1 插件支持 install");
        }
        LauncherState state = host.executeLauncher(m.feature(), "install");
        return buildLauncherStatus(m, state);
    }

    private static JSONObject handleEnable(Host host, JSONObject req) throws Exception {
        String id = requireIdArg(req);
        PluginManifest m = requireInstalled(host, id);
        if (PluginManifest.LAUNCHER_RUNTIME.equals(m.runtime)) {
            String feature = m.feature();
            LauncherState before = host.readLauncher(feature);
            String action = "available".equals(before.kind) ? "install" : "enable";
            LauncherState after = host.executeLauncher(feature, action);
            return buildLauncherStatus(m, after).put("actionExecuted", action);
        }
        boolean enabled = host.runExternal(m.id, "enable", null);
        return buildExternalStatus(host, m, enabled).put("actionExecuted", "enable");
    }

    private static JSONObject handleDisable(Host host, JSONObject req) throws Exception {
        String id = requireIdArg(req);
        PluginManifest m = requireInstalled(host, id);
        if (PluginManifest.LAUNCHER_RUNTIME.equals(m.runtime)) {
            LauncherState after = host.executeLauncher(m.feature(), "disable");
            return buildLauncherStatus(m, after);
        }
        boolean enabled = host.runExternal(m.id, "disable", null);
        return buildExternalStatus(host, m, enabled);
    }

    private static JSONObject handleUpdate(Host host, JSONObject req) throws Exception {
        String id = requireIdArg(req);
        PluginManifest m = requireInstalled(host, id);
        if (!PluginManifest.LAUNCHER_RUNTIME.equals(m.runtime)) {
            throw new CliException("UNSUPPORTED", "升级导入时已同步，无需单独部署");
        }
        LauncherState after = host.executeLauncher(m.feature(), "update");
        return buildLauncherStatus(m, after);
    }

    private static JSONObject handleUninstall(Host host, JSONObject req) throws Exception {
        String id = requireIdArg(req);
        PluginManifest m = requireInstalled(host, id);
        if (PluginManifest.LAUNCHER_RUNTIME.equals(m.runtime)) {
            host.executeLauncher(m.feature(), "uninstall");
        } else {
            host.runExternal(m.id, "uninstall", null);
        }
        return new JSONObject()
                .put("id", m.id)
                .put("runtime", m.runtime)
                .put("uninstalled", true);
    }

    private static JSONObject handleConfigure(Host host, JSONObject req) throws Exception {
        String id = requireIdArg(req);
        PluginManifest m = requireInstalled(host, id);
        Object rawConfig = req.opt("config");
        if (!(rawConfig instanceof JSONObject)) {
            throw new CliException("INVALID_ARGUMENT", "缺少有效的 config 对象");
        }
        JSONObject cfg = (JSONObject) rawConfig;
        if (m.app()) {
            String saved = host.configureApp(m.id, cfg.toString());
            return new JSONObject()
                    .put("id", m.id)
                    .put("runtime", m.runtime)
                    .put("config", new JSONObject(saved));
        }
        if (PluginManifest.SHELL_RUNTIME.equals(m.runtime)) {
            Map<String, String> merged = new LinkedHashMap<>(host.repository().config(m.id));
            Iterator<String> keys = cfg.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = cfg.opt(key);
                if (!(value instanceof String)) {
                    throw new CliException("INVALID_ARGUMENT", "shell-v1 配置值必须是字符串: " + key);
                }
                merged.put(key, (String) value);
            }
            Map<String, String> validated = m.validateConfig(merged);
            host.runExternal(m.id, "configure", validated);
            Map<String, String> persisted = host.repository().config(m.id);
            return new JSONObject()
                    .put("id", m.id)
                    .put("runtime", m.runtime)
                    .put("config", new JSONObject(persisted));
        }
        throw new CliException("UNSUPPORTED", "launcher-v1 插件不支持通用 configure");
    }

    private static JSONObject handleOperate(Host host, JSONObject req) throws Exception {
        String id = requireIdArg(req);
        PluginManifest m = requireInstalled(host, id);
        if (!m.app()) {
            throw new CliException("UNSUPPORTED", "仅 app-v1 插件支持 operate");
        }
        String operation = requireStringArg(req, "operation");
        if (!m.operations.contains(operation)) {
            throw new CliException("INVALID_ARGUMENT", "插件未声明操作: " + operation);
        }
        String rawResult = host.operateApp(m.id, operation);
        return new JSONObject()
                .put("id", m.id)
                .put("operation", operation)
                .put("result", new JSONObject(rawResult));
    }

    private static JSONObject handleMonetStatus(Host host, JSONObject req) throws Exception {
        boolean preview = optBooleanStrict(req, "preview", true);
        return host.monetStatus(preview);
    }

    private static JSONObject handleMonetSet(Host host, JSONObject req) throws Exception {
        String mode = req.has("mode") && !req.isNull("mode") ? requireStringArg(req, "mode") : null;
        if (mode != null && !"auto".equals(mode) && !"fixed".equals(mode) && !"original".equals(mode)) {
            throw new CliException("INVALID_ARGUMENT", "mode 必须是 auto、fixed 或 original");
        }
        Integer seed = null;
        if (req.has("seed") && !req.isNull("seed")) {
            seed = parseSeed(requireStringArg(req, "seed"));
        }
        Boolean corners = null;
        if (req.has("corners") && !req.isNull("corners")) {
            corners = requireBooleanArg(req, "corners");
        }
        if (mode == null && seed == null && corners == null) {
            throw new CliException("INVALID_ARGUMENT", "至少需要提供 mode、seed 或 corners 之一");
        }
        if (seed != null && mode != null && !"fixed".equals(mode)) {
            throw new CliException("INVALID_ARGUMENT", "仅 fixed 模式支持指定 seed");
        }
        String effectiveMode = (seed != null && mode == null) ? "fixed" : mode;
        return host.monetSet(effectiveMode, seed, corners);
    }

    static int parseSeed(String hex) throws CliException {
        if (hex == null || !SEED_HEX.matcher(hex).matches()) {
            throw new CliException("INVALID_ARGUMENT", "seed 必须是 #RRGGBB 或 #FFRRGGBB");
        }
        return (int) Long.parseLong(hex.substring(1), 16) | 0xff000000;
    }

    private static JSONObject buildStatusData(Host host, PluginManifest m) throws Exception {
        if (PluginManifest.LAUNCHER_RUNTIME.equals(m.runtime)) {
            LauncherState s = host.readLauncher(m.feature());
            return buildLauncherStatus(m, s);
        }
        boolean enabled = host.runExternal(m.id, "status", null);
        return buildExternalStatus(host, m, enabled);
    }

    private static JSONObject buildLauncherStatus(PluginManifest m, LauncherState s)
            throws JSONException {
        return new JSONObject()
                .put("id", m.id)
                .put("name", m.name)
                .put("runtime", m.runtime)
                .put("versionName", m.versionName)
                .put("versionCode", m.versionCode)
                .put("feature", m.feature())
                .put("installed", s.installed)
                .put("enabled", s.enabled == null ? JSONObject.NULL : s.enabled)
                .put("kind", s.kind)
                .put("owner", s.owner)
                .put("message", s.message)
                .put("actions", new JSONArray(s.actions))
                .put("restoreOnBoot", m.restoreOnBoot);
    }

    private static JSONObject buildExternalStatus(Host host, PluginManifest m, boolean enabled)
            throws JSONException {
        JSONObject out = new JSONObject()
                .put("id", m.id)
                .put("name", m.name)
                .put("runtime", m.runtime)
                .put("versionName", m.versionName)
                .put("versionCode", m.versionCode)
                .put("installed", true)
                .put("enabled", enabled)
                .put("restoreOnBoot", m.restoreOnBoot);
        if (m.app()) {
            out.put("config", new JSONObject(host.repository().appConfig(m.id)))
                    .put("operations", new JSONArray(m.operations))
                    .put("targets", new JSONArray(m.targets));
        } else {
            out.put("config", new JSONObject(host.repository().config(m.id)));
        }
        return out;
    }

    private static PluginManifest requireInstalled(Host host, String id) throws CliException {
        PluginManifest manifest = host.repository().load(id);
        if (manifest == null) {
            throw new CliException("NOT_FOUND", "插件未安装: " + id);
        }
        return manifest;
    }

    private static String requireIdArg(JSONObject req) throws CliException {
        String id = requireStringArg(req, "id");
        if (!PluginManifest.isSafeId(id)) {
            throw new CliException("INVALID_ARGUMENT", "插件 id 不合法: " + id);
        }
        return id;
    }

    private static String requireStringArg(JSONObject req, String key) throws CliException {
        Object value = req.opt(key);
        if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
            throw new CliException("INVALID_ARGUMENT", "缺少有效字符串参数: " + key);
        }
        return ((String) value).trim();
    }

    private static boolean requireBooleanArg(JSONObject req, String key) throws CliException {
        Object value = req.opt(key);
        if (!(value instanceof Boolean)) {
            throw new CliException("INVALID_ARGUMENT", "参数必须是布尔值: " + key);
        }
        return (Boolean) value;
    }

    private static boolean optBooleanStrict(JSONObject req, String key, boolean fallback)
            throws CliException {
        if (!req.has(key) || req.isNull(key)) {
            return fallback;
        }
        Object value = req.opt(key);
        if (!(value instanceof Boolean)) {
            throw new CliException("INVALID_ARGUMENT", "参数必须是布尔值: " + key);
        }
        return (Boolean) value;
    }

    private static String safeMessage(Throwable t, String fallback) {
        String msg = t.getMessage();
        return (msg == null || msg.trim().isEmpty()) ? fallback : msg;
    }
}
