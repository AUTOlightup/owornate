package dev.codex.watchworkshop;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Messages between an app-v1 page and the manager. The page names a fixed capability and,
 * for invoke, one operation its manifest declared; it can never name a plugin or a command.
 * No Android dependency; the WebView host only moves strings.
 */
final class PluginBridgeProtocol {
    static final String HANDSHAKE = "owornate-bridge-v1";
    static final int MAX_REQUEST = 160 * 1024;

    enum Method {
        INFO("info"), STATUS("status"), CONFIG_GET("config.get"), CONFIG_SAVE("config.save"),
        APPS("apps"), INVOKE("invoke"), OPEN_MANAGEMENT("openManagement");

        final String wire;
        Method(String wire) { this.wire = wire; }

        static Method of(String wire) {
            for (Method method : values()) if (method.wire.equals(wire)) return method;
            return null;
        }
    }

    static final class Request {
        final int id;
        final Method method;
        /** Declared operation name for INVOKE; empty otherwise. */
        final String operation;
        /** Canonical configuration document for CONFIG_SAVE; empty otherwise. */
        final String config;

        Request(int id, Method method, String operation, String config) {
            this.id = id;
            this.method = method;
            this.operation = operation;
            this.config = config;
        }
    }

    /** A rejected request. id is -1 when even the request number could not be read. */
    static final class BadRequest extends IOException {
        final int id;
        BadRequest(int id, String message) {
            super(message);
            this.id = id;
        }
    }

    private static final Set<String> KEYS = new HashSet<>(Arrays.asList("id", "method", "args"));

    private PluginBridgeProtocol() {}

    static Request parse(String message, PluginManifest manifest) throws BadRequest {
        if (message == null || message.length() > MAX_REQUEST) throw new BadRequest(-1, "请求过大或为空");
        final JSONObject object;
        try {
            JSONTokener tokener = new JSONTokener(message);
            Object value = tokener.nextValue();
            if (!(value instanceof JSONObject) || tokener.nextClean() != 0) throw new BadRequest(-1, "请求格式无效");
            object = (JSONObject) value;
        } catch (JSONException e) {
            throw new BadRequest(-1, "请求格式无效");
        }
        Object rawId = object.opt("id");
        if (!(rawId instanceof Integer) || (Integer) rawId < 0) throw new BadRequest(-1, "请求编号无效");
        int id = (Integer) rawId;
        Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            if (!KEYS.contains(keys.next())) throw new BadRequest(id, "请求包含不支持的字段");
        }
        Object rawMethod = object.opt("method");
        Method method = rawMethod instanceof String ? Method.of((String) rawMethod) : null;
        if (method == null) throw new BadRequest(id, "不支持的页面接口");
        Object rawArgs = object.opt("args");
        JSONObject args = rawArgs == null ? new JSONObject() : rawArgs instanceof JSONObject
                ? (JSONObject) rawArgs : null;
        if (args == null) throw new BadRequest(id, "参数必须是对象");

        switch (method) {
            case INVOKE: {
                requireOnly(id, args, "operation");
                Object name = args.opt("operation");
                if (!(name instanceof String) || !manifest.operations.contains(name)) {
                    throw new BadRequest(id, "插件没有声明此操作");
                }
                return new Request(id, method, (String) name, "");
            }
            case CONFIG_SAVE: {
                requireOnly(id, args, "config");
                Object config = args.opt("config");
                if (!(config instanceof JSONObject)) throw new BadRequest(id, "配置必须是对象");
                try {
                    return new Request(id, method, "", PluginManifest.normalizeAppConfig(config.toString()));
                } catch (IOException e) {
                    throw new BadRequest(id, e.getMessage());
                }
            }
            default:
                requireOnly(id, args);
                return new Request(id, method, "", "");
        }
    }

    private static void requireOnly(int id, JSONObject args, String... allowed) throws BadRequest {
        Set<String> names = new HashSet<>(Arrays.asList(allowed));
        Iterator<String> keys = args.keys();
        while (keys.hasNext()) {
            if (!names.contains(keys.next())) throw new BadRequest(id, "参数包含不支持的字段");
        }
    }

    /** result must already be a JSON value encoded as text. */
    static String reply(int id, String result) {
        return "{\"id\":" + id + ",\"ok\":true,\"result\":" + result + "}";
    }

    static String error(int id, String message) {
        String text = message == null || message.isEmpty() ? "页面请求失败" : message;
        if (text.length() > 300) text = text.substring(0, 300);
        return "{\"id\":" + id + ",\"ok\":false,\"error\":" + JSONObject.quote(text) + "}";
    }

    static String event(String name, String data) {
        return "{\"event\":" + JSONObject.quote(name) + ",\"data\":" + data + "}";
    }

    static String info(PluginManifest manifest) {
        try {
            return new JSONObject().put("id", manifest.id).put("name", manifest.name)
                    .put("versionName", manifest.versionName).put("versionCode", manifest.versionCode)
                    .put("operations", new JSONArray(manifest.operations)).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** enabled is null until the manager has confirmed it. */
    static String status(Boolean enabled, boolean confirmed, boolean busy, String error) {
        try {
            return new JSONObject().put("enabled", enabled == null ? JSONObject.NULL : enabled)
                    .put("confirmed", confirmed).put("busy", busy)
                    .put("error", error == null ? "" : error).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static final class App {
        final String packageName, label;
        final boolean system;
        App(String packageName, String label, boolean system) {
            this.packageName = packageName;
            this.label = label;
            this.system = system;
        }
    }

    static String apps(List<App> apps) {
        try {
            JSONArray array = new JSONArray();
            for (App app : apps) {
                array.put(new JSONObject().put("package", app.packageName)
                        .put("label", app.label).put("system", app.system));
            }
            return array.toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
