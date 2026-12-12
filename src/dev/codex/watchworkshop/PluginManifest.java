package dev.codex.watchworkshop;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Strict parser and value model for shell plugins, inert launcher payloads and page plugins. */
final class PluginManifest {
    static final String SHELL_RUNTIME = "shell-v1";
    static final String LAUNCHER_RUNTIME = "launcher-v1";
    /** Page plugins: control.sh, an offline page/ tree and optional resident Hooks. */
    static final String APP_RUNTIME = "app-v1";
    static final String TARGET_LAUNCHER = "launcher";
    static final String TARGET_SETTINGS = "settings";
    static final String TARGET_SYSTEMUI = "systemui";
    static final int MAX_OPERATIONS = 16;
    static final int MAX_PAGE_FILES = 64;
    static final int MAX_PAGE_DEPTH = 4;
    static final int MAX_PAGE_SEGMENT = 64;
    static final int MAX_PAGE_PATH = 160;
    static final int MAX_APP_CONFIG = 128 * 1024;
    private static final int MAX_CONFIG_KEYS = 64;
    private static final int MAX_CONFIG_STRING = 4096;
    private static final int MAX_CONFIG_ITEMS = 512;
    private static final int MAX_CONFIG_ITEM = 255;
    private static final Set<String> TOP_LEVEL_KEYS = keys(
            "schemaVersion", "runtime", "permissions", "device", "devices", "id", "name",
            "description", "versionName", "versionCode", "settings", "updateUrl", "nativeSettings", "restoreOnBoot",
            "page", "operations", "targets", "statePublisher");
    private static final Set<String> REQUIRED_TOP_LEVEL_KEYS = keys(
            "schemaVersion", "runtime", "permissions", "id", "name",
            "description", "versionName", "versionCode", "settings");
    private static final Set<String> DEVICE_KEYS = keys("model", "firmware", "sdk", "abi");
    private static final Set<String> SETTING_KEYS = keys(
            "type", "key", "title", "default", "options");
    private static final Set<String> OPTION_KEYS = keys("value", "label");
    private static final Set<String> PAGE_KEYS = keys("entry");
    /** Lifecycle actions belong to the manager header; a page can never invoke them. */
    private static final Set<String> LIFECYCLE_ACTIONS = keys(
            "status", "enable", "disable", "configure", "uninstall", "restore");
    private static final Set<String> TARGETS = keys(TARGET_LAUNCHER, TARGET_SETTINGS, TARGET_SYSTEMUI);
    private static final Set<String> PAGE_EXTENSIONS = keys(
            "html", "htm", "css", "js", "mjs", "json", "svg",
            "png", "jpg", "jpeg", "gif", "webp", "woff", "woff2", "ttf");
    private static final Set<String> PAGE_TEXT_EXTENSIONS = keys(
            "html", "htm", "css", "js", "mjs", "json", "svg");
    private static final Pattern PAGE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]*");
    private static final Pattern CONFIG_KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,31}");
    private static final Set<String> RESERVED_IDS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "monet", "widgets", "capture",
                    "dev.owornate.monet", "dev.owornate.widgets", "dev.owornate.capture")));
    private static final Pattern ID_PATTERN = Pattern.compile(
            "[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?"
                    + "(?:\\.[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?)+");
    private static final Pattern KEY_PATTERN = Pattern.compile("[a-z][a-z0-9_]{0,31}");
    private static final Pattern VALUE_PATTERN = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    final List<DeviceTarget> devices;
    final String runtime;
    final String id;
    final String name;
    final String description;
    final String versionName;
    final int versionCode;
    final String updateUrl;
    final boolean restoreOnBoot;
    final List<Setting> settings;
    /** Host-backed preferences, separate from shell configuration in data/<id>. */
    final List<Setting> nativeSettings;
    /** app-v1 page entry relative to page/; empty for other runtimes. */
    final String pageEntry;
    /** app-v1 operation names a page may invoke; empty for other runtimes. */
    final List<String> operations;
    /** app-v1 resident Hook targets in declaration order; empty for other runtimes. */
    final List<String> targets;
    /** Optional app-v1 public state capability; empty when absent. */
    final String statePublisher;

    static final class DeviceTarget {
        final String model;
        final String firmware;
        final int sdk;
        final String abi;

        DeviceTarget(String model, String firmware, int sdk, String abi) {
            this.model = model == null ? "" : model;
            this.firmware = firmware == null ? "" : firmware;
            this.sdk = sdk;
            this.abi = abi == null ? "" : abi;
        }

        boolean matches(String model, String firmware, int sdk, String abi) {
            return model != null && firmware != null && abi != null
                    && this.model.equals(model)
                    && this.firmware.equals(firmware)
                    && this.sdk == sdk
                    && this.abi.equals(abi);
        }

        String label() {
            int sep = firmware.indexOf("_11_");
            String shortFirmware = sep >= 0 && sep + 4 < firmware.length()
                    ? firmware.substring(sep + 4) : firmware;
            return model + " / " + shortFirmware;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof DeviceTarget)) return false;
            DeviceTarget that = (DeviceTarget) other;
            return sdk == that.sdk
                    && model.equals(that.model)
                    && firmware.equals(that.firmware)
                    && abi.equals(that.abi);
        }

        @Override
        public int hashCode() {
            return Objects.hash(model, firmware, sdk, abi);
        }

        @Override
        public String toString() {
            return model + "/" + firmware + "/API" + sdk + "/" + abi;
        }
    }

    static final class Setting {
        final String key;
        final String title;
        final String defaultValue;
        final Map<String, String> options;

        Setting(String key, String title, String defaultValue, Map<String, String> options) {
            this.key = key;
            this.title = title;
            this.defaultValue = defaultValue;
            this.options = options;
        }
    }

    private PluginManifest(List<DeviceTarget> devices, String runtime, String id, String name,
            String description, String versionName, int versionCode, String updateUrl,
            List<Setting> settings, List<Setting> nativeSettings, boolean restoreOnBoot,
            String pageEntry, List<String> operations, List<String> targets, String statePublisher) {
        this.devices = devices;
        this.runtime = runtime;
        this.id = id;
        this.name = name;
        this.description = description;
        this.versionName = versionName;
        this.versionCode = versionCode;
        this.updateUrl = updateUrl;
        this.restoreOnBoot = restoreOnBoot;
        this.settings = settings;
        this.nativeSettings = nativeSettings;
        this.pageEntry = pageEntry;
        this.operations = operations;
        this.targets = targets;
        this.statePublisher = statePublisher;
    }

    static PluginManifest parse(String json) throws IOException {
        if (json == null) throw invalid("内容为空");

        final JSONObject object;
        try {
            object = new JSONObject(json);
        } catch (JSONException | IllegalArgumentException e) {
            throw invalid("JSON 无法解析", e);
        }

        requireKeys(object, REQUIRED_TOP_LEVEL_KEYS, TOP_LEVEL_KEYS, "顶层");
        requireInteger(object, "schemaVersion", 1);
        String runtime = string(object, "runtime");
        if (!SHELL_RUNTIME.equals(runtime) && !LAUNCHER_RUNTIME.equals(runtime)
                && !APP_RUNTIME.equals(runtime)) {
            throw invalid("runtime 必须是 shell-v1、launcher-v1 或 app-v1");
        }
        requirePermissions(object);
        List<DeviceTarget> devices = parseDevices(object);

        String id = string(object, "id");
        if (SHELL_RUNTIME.equals(runtime) || APP_RUNTIME.equals(runtime)) {
            if (!isSafeId(id) || RESERVED_IDS.contains(id)) {
                throw invalid("id 不安全或已由内置模块占用");
            }
        } else if (!isLauncherId(id)) {
            throw invalid("launcher-v1 id 必须是安全的小写反向域名");
        }

        String name = string(object, "name");
        if (name.trim().isEmpty()) throw invalid("name 不能为空白");
        if (name.length() > 60) throw invalid("name 超过 60 个字符");

        String description = string(object, "description");
        if (description.trim().isEmpty()) throw invalid("description 不能为空白");
        if (description.length() > 800) throw invalid("description 超过 800 个字符");

        String versionName = string(object, "versionName");
        if (versionName.trim().isEmpty()) throw invalid("versionName 不能为空白");
        if (versionName.length() > 40) throw invalid("versionName 超过 40 个字符");

        int versionCode = integer(object, "versionCode");
        if (versionCode <= 0) throw invalid("versionCode 必须是正整数");

        String updateUrl = object.has("updateUrl") ? string(object, "updateUrl") : "";
        validateUpdateUrl(updateUrl);

        String statePublisher = "";
        if (object.has("statePublisher")) {
            if (!APP_RUNTIME.equals(runtime)) {
                throw invalid("statePublisher 仅用于 app-v1 插件");
            }
            statePublisher = string(object, "statePublisher");
            if (!"hide-v1".equals(statePublisher)) {
                throw invalid("statePublisher 仅支持 hide-v1");
            }
        }

        boolean restoreOnBoot = false;
        if (object.has("restoreOnBoot")) {
            Object declared = object.opt("restoreOnBoot");
            if (!(declared instanceof Boolean)) throw invalid("restoreOnBoot 必须是布尔值");
            restoreOnBoot = (Boolean) declared;
            if (restoreOnBoot && LAUNCHER_RUNTIME.equals(runtime)) {
                throw invalid("restoreOnBoot 仅用于 shell-v1 或 app-v1 插件");
            }
        }

        JSONArray settingsJson = array(object, "settings");
        if (settingsJson.length() > 12) throw invalid("settings 最多 12 项");
        ArrayList<Setting> settings = new ArrayList<>();
        Set<String> settingKeys = new HashSet<>();
        for (int i = 0; i < settingsJson.length(); i++) {
            JSONObject settingJson = objectAt(settingsJson, i, "setting");
            Setting setting = parseSetting(settingJson, i);
            if (!settingKeys.add(setting.key)) throw invalid("setting key 重复: " + setting.key);
            settings.add(setting);
        }
        if (LAUNCHER_RUNTIME.equals(runtime) && !settings.isEmpty()) {
            throw invalid("launcher-v1 settings 必须为空数组");
        }
        if (APP_RUNTIME.equals(runtime) && !settings.isEmpty()) {
            throw invalid("app-v1 settings 必须为空数组；配置由页面读写");
        }

        ArrayList<Setting> nativeSettings = new ArrayList<>();
        if (object.has("nativeSettings")) {
            if (!LAUNCHER_RUNTIME.equals(runtime) || !("dev.owornate.capture".equals(id)
                    || "dev.owornate.monet".equals(id))) {
                throw invalid("nativeSettings 目前仅支持 launcher-v1 捕获或莫奈插件");
            }
            JSONArray declared = array(object, "nativeSettings");
            boolean capture = "dev.owornate.capture".equals(id);
            Set<String> expected = capture ? keys("bitrate") : keys("mode", "corners");
            Set<String> found = new HashSet<>();
            for (int i = 0; i < declared.length(); i++) {
                Setting item = parseSetting(objectAt(declared, i, "nativeSetting"), i);
                if (!expected.contains(item.key) || !found.add(item.key)) {
                    throw invalid("nativeSettings 包含不支持或重复的设置: " + item.key);
                }
                Set<String> values = capture ? keys("600000", "1200000", "2400000")
                        : "mode".equals(item.key) ? keys("auto", "fixed", "original") : keys("true", "false");
                if (!item.options.keySet().equals(values)) {
                    throw invalid("nativeSettings 必须保留 " + item.key + " 的全部原生选项");
                }
                nativeSettings.add(item);
            }
            if (!found.equals(expected)) throw invalid("nativeSettings 缺少必需的原生设置");
        }

        String pageEntry = "";
        List<String> operations = Collections.emptyList();
        List<String> targets = Collections.emptyList();
        if (APP_RUNTIME.equals(runtime)) {
            pageEntry = parsePage(object);
            operations = parseOperations(object);
            targets = parseTargets(object);
        } else {
            for (String key : new String[] {"page", "operations", "targets"}) {
                if (object.has(key)) throw invalid(key + " 仅用于 app-v1 插件");
            }
        }
        return new PluginManifest(devices, runtime, id, name, description, versionName, versionCode,
                updateUrl, Collections.unmodifiableList(settings), Collections.unmodifiableList(nativeSettings), restoreOnBoot,
                pageEntry, operations, targets, statePublisher);
    }

    boolean supportsDevice(DeviceTarget actual) {
        if (actual == null) return false;
        return supportsDevice(actual.model, actual.firmware, actual.sdk, actual.abi);
    }

    boolean supportsDevice(String model, String firmware, int sdk, String abi) {
        for (DeviceTarget target : devices) {
            if (target.matches(model, firmware, sdk, abi)) return true;
        }
        return false;
    }

    String supportedDevicesLabel() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < devices.size(); i++) {
            if (i > 0) text.append(" · ");
            text.append(devices.get(i).label());
        }
        return text.toString();
    }

    String incompatibilityReason(DeviceTarget actual) {
        if (actual == null || supportsDevice(actual)) return null;
        return "此插件仅支持 " + supportedDevicesLabel() + "，当前设备为 " + actual.label();
    }

    void requireCompatibleDevice(DeviceTarget actual) throws IOException {
        String reason = incompatibilityReason(actual);
        if (reason != null) throw new IOException(reason);
    }

    List<Setting> displaySettings() { return nativeSettings.isEmpty() ? settings : nativeSettings; }

    /** Official role name or third-party ID; empty for executable shell plugins. */
    String feature() {
        if (!LAUNCHER_RUNTIME.equals(runtime)) return "";
        String role = launcherFeature(id);
        return role.isEmpty() ? id : role;
    }

    boolean launcherExtension() {
        return LAUNCHER_RUNTIME.equals(runtime) && !isOfficialLauncherId(id);
    }

    boolean app() { return APP_RUNTIME.equals(runtime); }

    /** Package-relative Hook file for a declared target. */
    static String hookFile(String target) {
        if (TARGET_LAUNCHER.equals(target)) return "hooks/launcher.js";
        if (TARGET_SETTINGS.equals(target)) return "hooks/settings.js";
        if (TARGET_SYSTEMUI.equals(target)) return "hooks/systemui.js";
        throw new IllegalArgumentException("未知的运行目标: " + target);
    }

    /**
     * Checks a path relative to page/; null means acceptable. The manifest entry, every ZIP
     * entry and every request resolved by the page host use this one rule.
     */
    static String pagePathProblem(String path) {
        if (path == null || path.isEmpty()) return "页面路径为空";
        if (path.length() > MAX_PAGE_PATH) return "页面路径过长";
        String[] segments = path.split("/", -1);
        if (segments.length > MAX_PAGE_DEPTH + 1) return "页面目录层级过深";
        for (String segment : segments) {
            if (segment.isEmpty() || segment.length() > MAX_PAGE_SEGMENT
                    || !PAGE_SEGMENT.matcher(segment).matches()) {
                return "页面路径段不合法";
            }
        }
        if ("__owo".equals(segments[0].toLowerCase(Locale.ROOT))) return "页面路径占用管理器保留目录";
        if (!PAGE_EXTENSIONS.contains(pageExtension(path))) return "页面文件类型不受支持";
        return null;
    }

    /** Lower-case extension of the last segment without the dot, or empty. */
    static String pageExtension(String path) {
        int slash = path.lastIndexOf('/');
        int dot = path.lastIndexOf('.');
        if (dot <= slash + 1 || dot == path.length() - 1) return "";
        return path.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static boolean pageText(String path) {
        return PAGE_TEXT_EXTENSIONS.contains(pageExtension(path));
    }

    /**
     * Validates an app-v1 configuration document and returns its canonical form, keys sorted.
     * The manager only enforces shape and size; the meaning of every field is the plugin's.
     */
    static String normalizeAppConfig(String json) throws IOException {
        if (json == null) throw invalidConfig("内容为空");
        if (json.length() > MAX_APP_CONFIG) throw invalidConfig("超过 128KiB");
        final Object parsed;
        try {
            org.json.JSONTokener tokener = new org.json.JSONTokener(json);
            parsed = tokener.nextValue();
            if (tokener.nextClean() != 0) throw invalidConfig("对象之后还有多余内容");
        } catch (JSONException | IllegalArgumentException e) {
            IOException error = invalidConfig("JSON 无法解析");
            error.initCause(e);
            throw error;
        }
        if (!(parsed instanceof JSONObject)) throw invalidConfig("顶层必须是对象");
        JSONObject object = (JSONObject) parsed;
        if (object.length() > MAX_CONFIG_KEYS) throw invalidConfig("最多 64 个键");
        ArrayList<String> names = new ArrayList<>();
        Iterator<String> iterator = object.keys();
        while (iterator.hasNext()) names.add(iterator.next());
        Collections.sort(names);
        StringBuilder canonical = new StringBuilder("{");
        for (String key : names) {
            if (!CONFIG_KEY.matcher(key).matches()) throw invalidConfig("键不合法: " + key);
            if (canonical.length() > 1) canonical.append(',');
            canonical.append(JSONObject.quote(key)).append(':');
            Object value = object.opt(key);
            if (value instanceof String) {
                requireConfigText((String) value, MAX_CONFIG_STRING, key);
                canonical.append(JSONObject.quote((String) value));
            } else if (value instanceof Boolean || value instanceof Integer) {
                canonical.append(value);
            } else if (value instanceof JSONArray) {
                JSONArray array = (JSONArray) value;
                if (array.length() > MAX_CONFIG_ITEMS) throw invalidConfig(key + " 最多 512 项");
                canonical.append('[');
                for (int i = 0; i < array.length(); i++) {
                    Object item = array.opt(i);
                    if (i > 0) canonical.append(',');
                    if (item instanceof String) {
                        requireConfigText((String) item, MAX_CONFIG_ITEM, key);
                        canonical.append(JSONObject.quote((String) item));
                    } else if (item instanceof Integer) {
                        canonical.append(item);
                    } else {
                        throw invalidConfig(key + " 的数组元素只能是字符串或 32 位整数");
                    }
                }
                canonical.append(']');
            } else {
                throw invalidConfig(key + " 的值只能是字符串、布尔、32 位整数或数组");
            }
        }
        canonical.append('}');
        if (canonical.length() > MAX_APP_CONFIG) throw invalidConfig("超过 128KiB");
        return canonical.toString();
    }

    private static void requireConfigText(String value, int limit, String key) throws IOException {
        if (value.length() > limit) throw invalidConfig(key + " 的字符串过长");
        if (value.indexOf('\0') >= 0) throw invalidConfig(key + " 含 NUL");
    }

    private static IOException invalidConfig(String message) {
        return new IOException("插件配置无效: " + message);
    }

    private static String parsePage(JSONObject object) throws IOException {
        if (!object.has("page")) throw invalid("app-v1 缺少 page");
        Object value = object.opt("page");
        if (!(value instanceof JSONObject)) throw invalid("page 必须是对象");
        JSONObject page = (JSONObject) value;
        requireKeys(page, PAGE_KEYS, "page");
        String entry = string(page, "entry");
        String problem = pagePathProblem(entry);
        if (problem != null) throw invalid("page.entry 不合法: " + problem);
        String extension = pageExtension(entry);
        if (!"html".equals(extension) && !"htm".equals(extension)) {
            throw invalid("page.entry 必须是 .html 或 .htm 文件");
        }
        return entry;
    }

    private static List<String> parseOperations(JSONObject object) throws IOException {
        if (!object.has("operations")) throw invalid("app-v1 缺少 operations");
        JSONArray declared = array(object, "operations");
        if (declared.length() > MAX_OPERATIONS) throw invalid("operations 最多 16 项");
        ArrayList<String> operations = new ArrayList<>();
        for (int i = 0; i < declared.length(); i++) {
            Object value = declared.opt(i);
            if (!(value instanceof String)) throw invalid("operation 必须是字符串");
            String name = (String) value;
            if (!KEY_PATTERN.matcher(name).matches()) throw invalid("operation 名不合法: " + name);
            if (LIFECYCLE_ACTIONS.contains(name)) throw invalid("operation 不能使用生命周期动作名: " + name);
            if (operations.contains(name)) throw invalid("operation 重复: " + name);
            operations.add(name);
        }
        return Collections.unmodifiableList(operations);
    }

    private static List<String> parseTargets(JSONObject object) throws IOException {
        if (!object.has("targets")) return Collections.emptyList();
        JSONArray declared = array(object, "targets");
        if (declared.length() > 3) throw invalid("targets 最多 3 项");
        ArrayList<String> targets = new ArrayList<>();
        for (int i = 0; i < declared.length(); i++) {
            Object value = declared.opt(i);
            if (!(value instanceof String) || !TARGETS.contains(value)) {
                throw invalid("targets 只能包含 launcher、settings 或 systemui");
            }
            if (targets.contains(value)) throw invalid("targets 重复: " + value);
            targets.add((String) value);
        }
        return Collections.unmodifiableList(targets);
    }

    Map<String, String> defaults() {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        for (Setting setting : settings) values.put(setting.key, setting.defaultValue);
        return Collections.unmodifiableMap(values);
    }

    /** Returns a fresh map in manifest setting order after applying defaults. */
    Map<String, String> validateConfig(Map<String, String> config) {
        Map<String, String> input = config == null ? Collections.<String, String>emptyMap() : config;
        Set<String> allowed = new HashSet<>();
        for (Setting setting : settings) allowed.add(setting.key);
        for (String key : input.keySet()) {
            if (key == null || !allowed.contains(key)) {
                throw new IllegalArgumentException("配置包含未知设置: " + key);
            }
        }

        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        for (Setting setting : settings) {
            String value = input.containsKey(setting.key)
                    ? input.get(setting.key) : setting.defaultValue;
            if (value == null || !setting.options.containsKey(value)) {
                throw new IllegalArgumentException("设置 " + setting.key + " 的值不受支持");
            }
            result.put(setting.key, value);
        }
        return result;
    }

    static boolean isSafeId(String id) {
        return id != null && id.length() <= 80 && ID_PATTERN.matcher(id).matches();
    }

    static boolean isLauncherId(String id) {
        return isSafeId(id) && !"monet.disabled".equals(id)
                && !"widgets.disabled".equals(id) && !"capture.disabled".equals(id);
    }

    static boolean isOfficialLauncherId(String id) {
        return !launcherFeature(id).isEmpty();
    }

    private static String launcherFeature(String id) {
        if ("dev.owornate.monet".equals(id)) return "monet";
        if ("dev.owornate.widgets".equals(id)) return "widgets";
        if ("dev.owornate.capture".equals(id)) return "capture";
        return "";
    }

    private static Setting parseSetting(JSONObject object, int index) throws IOException {
        requireKeys(object, SETTING_KEYS, "setting[" + index + "]");
        requireString(object, "type", "choice");

        String key = string(object, "key");
        if (!KEY_PATTERN.matcher(key).matches()) throw invalid("setting key 不合法: " + key);
        String title = string(object, "title");
        String defaultValue = string(object, "default");
        if (!VALUE_PATTERN.matcher(defaultValue).matches()) {
            throw invalid("setting default 不合法: " + key);
        }

        JSONArray optionArray = array(object, "options");
        if (optionArray.length() < 2 || optionArray.length() > 12) {
            throw invalid("setting " + key + " 必须包含 2 到 12 个选项");
        }
        LinkedHashMap<String, String> options = new LinkedHashMap<>();
        for (int i = 0; i < optionArray.length(); i++) {
            JSONObject option = objectAt(optionArray, i, "option");
            requireKeys(option, OPTION_KEYS, "setting " + key + " option[" + i + "]");
            String value = string(option, "value");
            String label = string(option, "label");
            if (!VALUE_PATTERN.matcher(value).matches()) {
                throw invalid("option value 不合法: " + value);
            }
            if (options.containsKey(value)) throw invalid("option value 重复: " + value);
            options.put(value, label);
        }
        if (!options.containsKey(defaultValue)) {
            throw invalid("setting " + key + " 的 default 不在 options 中");
        }
        return new Setting(key, title, defaultValue, Collections.unmodifiableMap(options));
    }

    private static void requirePermissions(JSONObject object) throws IOException {
        JSONArray permissions = array(object, "permissions");
        if (permissions.length() != 1 || !"root".equals(permissions.opt(0))) {
            throw invalid("permissions 必须精确为 [\"root\"]");
        }
    }

    private static List<DeviceTarget> parseDevices(JSONObject object) throws IOException {
        if (!object.has("device") && !object.has("devices")) {
            throw invalid("顶层 缺少字段: device 或 devices");
        }
        DeviceTarget single = null;
        if (object.has("device")) {
            Object raw = object.opt("device");
            if (!(raw instanceof JSONObject)) throw invalid("device 必须是对象");
            single = parseDeviceObject((JSONObject) raw, "device");
        }
        if (!object.has("devices")) {
            return Collections.singletonList(single);
        }
        JSONArray declared = array(object, "devices");
        if (declared.length() < 1 || declared.length() > 8) {
            throw invalid("devices 必须包含 1 到 8 项");
        }
        ArrayList<DeviceTarget> list = new ArrayList<>();
        for (int i = 0; i < declared.length(); i++) {
            JSONObject item = objectAt(declared, i, "devices[" + i + "]");
            DeviceTarget target = parseDeviceObject(item, "devices[" + i + "]");
            if (list.contains(target)) {
                throw invalid("devices 包含重复设备声明");
            }
            list.add(target);
        }
        if (single != null && !list.contains(single)) {
            throw invalid("device 必须包含在 devices 中");
        }
        return Collections.unmodifiableList(list);
    }

    private static DeviceTarget parseDeviceObject(JSONObject device, String label)
            throws IOException {
        requireKeys(device, DEVICE_KEYS, label);
        String model = string(device, "model");
        String firmware = string(device, "firmware");
        int sdk = integer(device, "sdk");
        requireString(device, "abi", "armeabi-v7a");
        boolean ow2 = "OW20W1".equals(model) && "OW20W1_11_A.92".equals(firmware) && sdk == 27;
        boolean ow3p = "OWW211".equals(model) && "OWW211_11_A.142".equals(firmware) && sdk == 30;
        if (!ow2 && !ow3p) {
            throw invalid(label + " 仅支持 OW20W1/A.92/API27 或 OWW211/A.142/API30 (armeabi-v7a)");
        }
        return new DeviceTarget(model, firmware, sdk, "armeabi-v7a");
    }

    private static void requireInteger(JSONObject object, String key, int expected)
            throws IOException {
        if (integer(object, key) != expected) throw invalid(key + " 必须为 " + expected);
    }

    private static int integer(JSONObject object, String key) throws IOException {
        Object value = object.opt(key);
        if (!(value instanceof Integer) && !(value instanceof Long)) {
            throw invalid(key + " 必须是整数");
        }
        long number = ((Number) value).longValue();
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw invalid(key + " 超出整数范围");
        }
        return (int) number;
    }

    private static void requireString(JSONObject object, String key, String expected)
            throws IOException {
        if (!expected.equals(string(object, key))) throw invalid(key + " 必须为 " + expected);
    }

    private static String string(JSONObject object, String key) throws IOException {
        Object value = object.opt(key);
        if (!(value instanceof String)) throw invalid(key + " 必须是字符串");
        return (String) value;
    }

    private static JSONArray array(JSONObject object, String key) throws IOException {
        Object value = object.opt(key);
        if (!(value instanceof JSONArray)) throw invalid(key + " 必须是数组");
        return (JSONArray) value;
    }

    private static JSONObject objectAt(JSONArray array, int index, String label)
            throws IOException {
        Object value = array.opt(index);
        if (!(value instanceof JSONObject)) throw invalid(label + " 必须是对象");
        return (JSONObject) value;
    }

    private static void requireKeys(JSONObject object, Set<String> expected, String label)
            throws IOException {
        requireKeys(object, expected, expected, label);
    }

    private static void requireKeys(JSONObject object, Set<String> required,
            Set<String> allowed, String label) throws IOException {
        Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!allowed.contains(key)) throw invalid(label + " 包含不支持的字段: " + key);
        }
        for (String key : required) {
            if (!object.has(key)) throw invalid(label + " 缺少字段: " + key);
        }
    }

    private static void validateUpdateUrl(String value) throws IOException {
        if (value.isEmpty()) return;
        if (value.length() > 2048) throw invalid("updateUrl 超过 2048 个字符");
        final URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            throw invalid("updateUrl 不是合法 URL", e);
        }
        if (!uri.isAbsolute() || uri.isOpaque()
                || !"https".equalsIgnoreCase(uri.getScheme())
                || uri.getRawAuthority() == null || uri.getHost() == null
                || uri.getHost().isEmpty()
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw invalid("updateUrl 必须是无用户信息和 fragment 的 HTTPS URL");
        }
    }

    private static Set<String> keys(String... values) {
        Set<String> result = new HashSet<>(Arrays.asList(values));
        return Collections.unmodifiableSet(result);
    }

    private static IOException invalid(String message) {
        return new IOException("插件清单无效: " + message);
    }

    private static IOException invalid(String message, Throwable cause) {
        IOException error = invalid(message);
        error.initCause(cause);
        return error;
    }
}
