package dev.codex.watchworkshop;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure JVM offline tests for CliDispatcher protocol validation, routing, inbox security,
 * plugin lifecycles across launcher-v1 / app-v1 / shell-v1, and Monet controls.
 */
public final class CliDispatcherTest {
    private static Path testRoot;
    private static Path monetPackage;
    private static int checks;
    private static int cases;

    private CliDispatcherTest() {}

    public static void main(String[] args) throws Exception {
        testRoot = Paths.get(requiredProperty("cli.test.root")).toAbsolutePath().normalize();
        monetPackage = Paths.get(requiredProperty("cli.monet.package")).toAbsolutePath().normalize();
        Files.createDirectories(testRoot);
        check(Files.isRegularFile(monetPackage, LinkOption.NOFOLLOW_LINKS),
                "monet package exists");

        testPingAndErrorCases();
        testInboxSecurityAndImportFlows();
        testListAndStatusAndLifecycle();
        testConfigureAndOperate();
        testMonetCommands();

        System.out.println("CliDispatcherTest: " + cases + " cases, " + checks + " checks passed");
    }

    private static void testPingAndErrorCases() throws Exception {
        FakeHost host = new FakeHost(newCase("ping-errors"));
        JSONObject ping = callOk(host, "ping", "{}");
        equal(1, ping.getInt("protocol"), "ping protocol");
        equal("dev.codex.watchworkshop", ping.getString("package"), "ping package");
        equal(47, ping.getInt("versionCode"), "ping versionCode");
        equal("1.0.1-rc38", ping.getString("versionName"), "ping versionName");
        equal(9876, ping.getInt("pid"), "ping pid");

        JSONObject emptyPing = callOkRaw(host, "ping", null);
        equal(47, emptyPing.getInt("versionCode"), "null payload defaults to {}");

        assertError(host, "", "{}", "INVALID_METHOD", "empty method");
        assertError(host, "unknown_op", "{}", "INVALID_METHOD", "unknown method");
        assertErrorRaw(host, "ping", "not-valid-base64!!!", "INVALID_REQUEST", "invalid base64");
        assertErrorRaw(host, "ping",
                Base64.getEncoder().encodeToString("{\"a\":1}{\"b\":2}".getBytes(StandardCharsets.UTF_8)),
                "INVALID_REQUEST", "trailing json");
        assertErrorRaw(host, "ping",
                Base64.getEncoder().encodeToString("[1,2,3]".getBytes(StandardCharsets.UTF_8)),
                "INVALID_REQUEST", "non-object json");

        byte[] oversized = new byte[CliDispatcher.MAX_REQUEST_BYTES + 1];
        Arrays.fill(oversized, (byte) ' ');
        oversized[0] = '{';
        oversized[oversized.length - 1] = '}';
        assertErrorRaw(host, "ping", Base64.getEncoder().encodeToString(oversized),
                "INVALID_REQUEST", "oversized payload");
        finish("ping and protocol error handling");
    }

    private static void testInboxSecurityAndImportFlows() throws Exception {
        Path caseDir = newCase("import-flows");
        FakeHost host = new FakeHost(caseDir);

        // Path traversal / invalid filenames / missing file
        for (String bad : new String[] {
                "../evil.owo", "sub/evil.owo", "not-a-uuid.owo",
                UUID.randomUUID().toString() + ".zip"
        }) {
            assertError(host, "import", new JSONObject().put("file", bad).toString(),
                    "INVALID_ARGUMENT", "reject bad inbox filename: " + bad);
        }
        String missingName = UUID.randomUUID().toString() + ".owo";
        assertError(host, "import", new JSONObject().put("file", missingName).toString(),
                "NOT_FOUND", "missing inbox file");

        // Symbolic link rejection (when supported by OS permissions)
        Path realTarget = caseDir.resolve("outside.owo");
        Files.write(realTarget, Files.readAllBytes(monetPackage));
        String linkName = UUID.randomUUID().toString() + ".owo";
        Path linkPath = host.inbox.toPath().resolve(linkName);
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(linkPath, realTarget);
            symlinkCreated = true;
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows without symlink privilege; skip only symlink creation.
        }
        if (symlinkCreated) {
            assertError(host, "import", new JSONObject().put("file", linkName).toString(),
                    "INVALID_ARGUMENT", "reject symlink in inbox");
        }

        // First import with apply=true -> launcher-v1 available -> executes install
        byte[] oldMonetBytes = buildLauncherOwo(
                "dev.owornate.monet", "莫奈取色", "1.1.1", 3,
                "// old monet\n", "theme-old".getBytes(StandardCharsets.UTF_8));
        String oldFile = stageInbox(host, oldMonetBytes);
        JSONObject first = callOk(host, "import",
                new JSONObject().put("file", oldFile).put("apply", true).toString());
        equal("dev.owornate.monet", first.getString("id"), "first import id");
        equal(3, first.getInt("versionCode"), "first import versionCode");
        equal(false, first.getBoolean("upgraded"), "first import not upgraded");
        equal(true, first.getBoolean("applied"), "first import applied");
        equal("install", first.getString("actionExecuted"), "first import runs install");
        check(!Files.exists(host.inbox.toPath().resolve(oldFile)), "inbox file deleted after import");

        // Upgrade import with real monet-1.1.2.owo and apply=true -> executes update
        String upgradeFile = stageInbox(host, Files.readAllBytes(monetPackage));
        JSONObject upgraded = callOk(host, "import",
                new JSONObject().put("file", upgradeFile).put("apply", true).toString());
        equal("dev.owornate.monet", upgraded.getString("id"), "upgrade id");
        equal(4, upgraded.getInt("versionCode"), "upgrade versionCode");
        equal(true, upgraded.getBoolean("upgraded"), "upgrade flag");
        equal(3, upgraded.getInt("previousVersionCode"), "previousVersionCode");
        equal(true, upgraded.getBoolean("applied"), "upgrade applied");
        equal("update", upgraded.getString("actionExecuted"), "upgrade runs update");
        check(!Files.exists(host.inbox.toPath().resolve(upgradeFile)), "upgrade inbox deleted");

        // Import failure cancels pending and deletes inbox file
        host.failNextImport = true;
        String failFile = stageInbox(host, buildShellOwo("dev.example.fail", 1));
        assertError(host, "import", new JSONObject().put("file", failFile).toString(),
                "FAILED", "failed import returns error");
        check(!Files.exists(host.inbox.toPath().resolve(failFile)), "inbox deleted on failure");
        equal(0, countChildren(host.repoRoot.resolve("pending")), "pending cleaned on failure");

        // app-v1 fresh import with apply=true executes enable; upgrade with apply=true skips double enable
        byte[] appV1 = buildAppOwo("dev.example.page", 1, new String[] {"sync_now"});
        String appFile1 = stageInbox(host, appV1);
        JSONObject appFirst = callOk(host, "import",
                new JSONObject().put("file", appFile1).put("apply", true).toString());
        equal("enable", appFirst.getString("actionExecuted"), "app-v1 fresh import enables");
        equal(true, appFirst.getJSONObject("status").getBoolean("enabled"), "app-v1 enabled");

        host.externalCalls.clear();
        byte[] appV2 = buildAppOwo("dev.example.page", 2, new String[] {"sync_now"});
        String appFile2 = stageInbox(host, appV2);
        JSONObject appUpgrade = callOk(host, "import",
                new JSONObject().put("file", appFile2).put("apply", true).toString());
        equal(true, appUpgrade.getBoolean("upgraded"), "app-v1 upgraded");
        equal(true, appUpgrade.getBoolean("applied"), "app-v1 upgrade applied");
        check(!appUpgrade.has("actionExecuted"), "app-v1 upgrade does not re-run enable");
        equal(Collections.singletonList("dev.example.page:status"), host.externalCalls,
                "app-v1 upgrade only checks status");
        finish("inbox validation and import flows");
    }

    private static void testListAndStatusAndLifecycle() throws Exception {
        FakeHost host = new FakeHost(newCase("lifecycle"));
        importDirect(host, buildLauncherOwo("dev.example.ext", "扩展", "1.0.0", 1, "// ext\n", null));
        importDirect(host, buildShellOwo("dev.example.shell", 1));
        importDirect(host, buildAppOwo("dev.example.app", 1, new String[] {"ping_op"}));

        // Static list
        JSONObject staticList = callOk(host, "list", "{}");
        equal(3, staticList.getJSONArray("plugins").length(), "static list count");

        // Live list with one failing plugin tolerates single error
        host.failingStatusIds.add("dev.example.shell");
        JSONObject liveList = callOk(host, "list", new JSONObject().put("live", true).toString());
        JSONArray items = liveList.getJSONArray("plugins");
        equal(3, items.length(), "live list count");
        boolean sawStatusError = false;
        boolean sawLive = false;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if ("dev.example.shell".equals(item.getString("id"))) {
                sawStatusError = item.has("statusError") && !item.has("live");
            } else if ("dev.example.app".equals(item.getString("id"))) {
                sawLive = item.has("live") && item.getJSONObject("live").getBoolean("enabled") == false;
            }
        }
        check(sawStatusError, "live list records statusError without aborting");
        check(sawLive, "live list populates live object");
        host.failingStatusIds.clear();

        // Launcher enable routes available -> install, then disable/update/uninstall
        JSONObject extEnabled = callOk(host, "enable",
                new JSONObject().put("id", "dev.example.ext").toString());
        equal("install", extEnabled.getString("actionExecuted"), "available routes to install");
        equal(true, extEnabled.getBoolean("enabled"), "ext enabled");

        JSONObject extDisabled = callOk(host, "disable",
                new JSONObject().put("id", "dev.example.ext").toString());
        equal(false, extDisabled.getBoolean("enabled"), "ext disabled");

        JSONObject extReenabled = callOk(host, "enable",
                new JSONObject().put("id", "dev.example.ext").toString());
        equal("enable", extReenabled.getString("actionExecuted"), "disabled routes to enable");

        JSONObject extUpdated = callOk(host, "update",
                new JSONObject().put("id", "dev.example.ext").toString());
        equal(true, extUpdated.getBoolean("enabled"), "ext updated");

        // Shell status / enable / disable / update rejection / uninstall
        JSONObject shEnabled = callOk(host, "enable",
                new JSONObject().put("id", "dev.example.shell").toString());
        equal("enable", shEnabled.getString("actionExecuted"), "shell enable");
        equal(true, shEnabled.getBoolean("enabled"), "shell enabled");
        assertError(host, "install", new JSONObject().put("id", "dev.example.shell").toString(),
                "UNSUPPORTED", "shell install rejected");
        assertError(host, "update", new JSONObject().put("id", "dev.example.shell").toString(),
                "UNSUPPORTED", "shell update rejected");

        JSONObject shUninstalled = callOk(host, "uninstall",
                new JSONObject().put("id", "dev.example.shell").toString());
        equal(true, shUninstalled.getBoolean("uninstalled"), "shell uninstalled");
        assertError(host, "status", new JSONObject().put("id", "dev.example.shell").toString(),
                "NOT_FOUND", "uninstalled plugin missing");
        finish("list, status, and cross-runtime lifecycle");
    }

    private static void testConfigureAndOperate() throws Exception {
        FakeHost host = new FakeHost(newCase("configure-operate"));
        importDirect(host, buildShellOwo("dev.example.shell", 1));
        importDirect(host, buildAppOwo("dev.example.app", 1, new String[] {"sync_now"}));

        // shell-v1 incremental configure + validation
        JSONObject shCfg = callOk(host, "configure", new JSONObject()
                .put("id", "dev.example.shell")
                .put("config", new JSONObject().put("interval", "60"))
                .toString());
        equal("60", shCfg.getJSONObject("config").getString("interval"), "shell updated setting");
        equal("on", shCfg.getJSONObject("config").getString("mode"), "shell kept default setting");

        assertError(host, "configure", new JSONObject()
                .put("id", "dev.example.shell")
                .put("config", new JSONObject().put("interval", 60))
                .toString(), "INVALID_ARGUMENT", "shell rejects non-string config value");

        // app-v1 configure normalization and operate
        JSONObject appCfg = callOk(host, "configure", new JSONObject()
                .put("id", "dev.example.app")
                .put("config", new JSONObject().put("threshold", 85).put("enabled", true))
                .toString());
        equal(85, appCfg.getJSONObject("config").getInt("threshold"), "app config threshold");
        equal(true, appCfg.getJSONObject("config").getBoolean("enabled"), "app config enabled");

        JSONObject opRes = callOk(host, "operate", new JSONObject()
                .put("id", "dev.example.app")
                .put("operation", "sync_now")
                .toString());
        equal("sync_now", opRes.getString("operation"), "operate name");
        equal("ok", opRes.getJSONObject("result").getString("status"), "operate parsed json");

        assertError(host, "operate", new JSONObject()
                .put("id", "dev.example.app")
                .put("operation", "undeclared")
                .toString(), "INVALID_ARGUMENT", "undeclared operation rejected");
        assertError(host, "operate", new JSONObject()
                .put("id", "dev.example.shell")
                .put("operation", "sync_now")
                .toString(), "UNSUPPORTED", "shell operate rejected");
        finish("configure and operate across runtimes");
    }

    private static void testMonetCommands() throws Exception {
        FakeHost host = new FakeHost(newCase("monet"));

        JSONObject st = callOk(host, "monet_status", "{}");
        equal("auto", st.getJSONObject("state").getString("mode"), "monet initial mode");
        equal(true, st.has("preview"), "monet status default preview");

        // seed alone switches mode to fixed
        JSONObject seedOnly = callOk(host, "monet_set",
                new JSONObject().put("seed", "#91BDFF").toString());
        equal("fixed", seedOnly.getJSONObject("state").getString("mode"), "seed implies fixed");
        equal("#FF91BDFF", seedOnly.getJSONObject("state").getString("seed"), "seed normalized");
        equal(true, seedOnly.getJSONObject("state").getBoolean("corners"), "corners preserved");

        // corners alone preserves mode & seed
        JSONObject cornersOnly = callOk(host, "monet_set",
                new JSONObject().put("corners", false).toString());
        equal("fixed", cornersOnly.getJSONObject("state").getString("mode"), "mode preserved");
        equal("#FF91BDFF", cornersOnly.getJSONObject("state").getString("seed"), "seed preserved");
        equal(false, cornersOnly.getJSONObject("state").getBoolean("corners"), "corners updated");

        // rollback restores previous
        JSONObject rolled = callOk(host, "monet_rollback", "{}");
        equal(true, rolled.getJSONObject("state").getBoolean("corners"), "rollback corners");

        // invalid monet_set arguments
        assertError(host, "monet_set", "{}", "INVALID_ARGUMENT", "empty monet_set");
        assertError(host, "monet_set",
                new JSONObject().put("mode", "auto").put("seed", "#91BDFF").toString(),
                "INVALID_ARGUMENT", "auto + seed rejected");
        assertError(host, "monet_set",
                new JSONObject().put("seed", "91BDFF").toString(),
                "INVALID_ARGUMENT", "missing # rejected");
        assertError(host, "monet_set",
                new JSONObject().put("seed", "#8091BDFF").toString(),
                "INVALID_ARGUMENT", "non-FF alpha rejected");
        finish("monet_status, monet_set, and monet_rollback");
    }

    // ---- helpers -----------------------------------------------------------

    private static JSONObject callOk(FakeHost host, String method, String jsonBody) throws Exception {
        String b64 = Base64.getEncoder().encodeToString(jsonBody.getBytes(StandardCharsets.UTF_8));
        return callOkRaw(host, method, b64);
    }

    private static JSONObject callOkRaw(FakeHost host, String method, String b64) throws Exception {
        CliDispatcher.Response resp = CliDispatcher.dispatch(host, method, b64);
        check(resp.ok, method + " expected ok=true, got: " + resp.json);
        equal(1, resp.json.getInt("protocol"), "response protocol");
        equal(true, resp.json.getBoolean("ok"), "response ok");
        return resp.json.getJSONObject("data");
    }

    private static void assertError(FakeHost host, String method, String jsonBody,
            String expectedCode, String label) throws Exception {
        String b64 = Base64.getEncoder().encodeToString(jsonBody.getBytes(StandardCharsets.UTF_8));
        assertErrorRaw(host, method, b64, expectedCode, label);
    }

    private static void assertErrorRaw(FakeHost host, String method, String b64,
            String expectedCode, String label) throws Exception {
        CliDispatcher.Response resp = CliDispatcher.dispatch(host, method, b64);
        check(!resp.ok, label + " expected ok=false, got: " + resp.json);
        equal(expectedCode, resp.json.getString("code"), label + " error code");
        check(!resp.json.optString("error", "").isEmpty(), label + " non-empty error");
    }

    private static String stageInbox(FakeHost host, byte[] bytes) throws IOException {
        String name = UUID.randomUUID().toString() + ".owo";
        Files.write(host.inbox.toPath().resolve(name), bytes);
        return name;
    }

    private static void importDirect(FakeHost host, byte[] owo) throws Exception {
        String file = stageInbox(host, owo);
        callOk(host, "import", new JSONObject().put("file", file).toString());
    }

    private static Path newCase(String name) throws IOException {
        Path dir = testRoot.resolve(name).normalize();
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) deleteTree(dir);
        Files.createDirectories(dir);
        return dir;
    }

    private static int countChildren(Path dir) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return 0;
        int n = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path ignored : stream) n++;
        }
        return n;
    }

    private static void deleteTree(Path path) throws IOException {
        if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.deleteIfExists(path);
            return;
        }
        try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
            for (Path child : children) deleteTree(child);
        }
        Files.deleteIfExists(path);
    }

    private static byte[] buildLauncherOwo(String id, String name, String versionName,
            int versionCode, String hookJs, byte[] themeJar) throws IOException {
        JSONObject manifest = baseManifest("launcher-v1", id, name, versionName, versionCode);
        Map<String, byte[]> entries = new HashMap<>();
        entries.put("plugin.json", manifest.toString().getBytes(StandardCharsets.UTF_8));
        entries.put("hook.js", hookJs.getBytes(StandardCharsets.UTF_8));
        if (themeJar != null) entries.put("theme.jar", themeJar);
        return zip(entries);
    }

    private static byte[] buildShellOwo(String id, int versionCode) throws IOException {
        JSONObject manifest = baseManifest("shell-v1", id, "Shell Test", "1.0." + versionCode, versionCode);
        manifest.put("settings", new JSONArray()
                .put(new JSONObject()
                        .put("type", "choice")
                        .put("key", "mode")
                        .put("title", "模式")
                        .put("default", "on")
                        .put("options", new JSONArray()
                                .put(new JSONObject().put("value", "on").put("label", "开"))
                                .put(new JSONObject().put("value", "off").put("label", "关"))))
                .put(new JSONObject()
                        .put("type", "choice")
                        .put("key", "interval")
                        .put("title", "间隔")
                        .put("default", "30")
                        .put("options", new JSONArray()
                                .put(new JSONObject().put("value", "30").put("label", "30s"))
                                .put(new JSONObject().put("value", "60").put("label", "60s")))));
        Map<String, byte[]> entries = new HashMap<>();
        entries.put("plugin.json", manifest.toString().getBytes(StandardCharsets.UTF_8));
        entries.put("plugin.sh", "#!/system/bin/sh\necho OWORNATE_PLUGIN_V1 disabled\n".getBytes(StandardCharsets.UTF_8));
        return zip(entries);
    }

    private static byte[] buildAppOwo(String id, int versionCode, String[] operations)
            throws IOException {
        JSONObject manifest = baseManifest("app-v1", id, "App Test", "1.0." + versionCode, versionCode);
        manifest.put("page", new JSONObject().put("entry", "index.html"));
        JSONArray ops = new JSONArray();
        for (String op : operations) ops.put(op);
        manifest.put("operations", ops);
        Map<String, byte[]> entries = new HashMap<>();
        entries.put("plugin.json", manifest.toString().getBytes(StandardCharsets.UTF_8));
        entries.put("control.sh", "#!/system/bin/sh\necho OWORNATE_PLUGIN_V1 disabled\n".getBytes(StandardCharsets.UTF_8));
        entries.put("page/index.html", "<!doctype html><html></html>\n".getBytes(StandardCharsets.UTF_8));
        return zip(entries);
    }

    private static JSONObject baseManifest(String runtime, String id, String name,
            String versionName, int versionCode) {
        return new JSONObject()
                .put("schemaVersion", 1)
                .put("runtime", runtime)
                .put("permissions", new JSONArray().put("root"))
                .put("device", new JSONObject()
                        .put("model", "OW20W1")
                        .put("firmware", "OW20W1_11_A.92")
                        .put("sdk", 27)
                        .put("abi", "armeabi-v7a"))
                .put("id", id)
                .put("name", name)
                .put("description", "CliDispatcherTest fixture")
                .put("versionName", versionName)
                .put("versionCode", versionCode)
                .put("settings", new JSONArray());
    }

    private static byte[] zip(Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                ZipEntry z = new ZipEntry(entry.getKey());
                z.setTime(0L);
                zip.putNextEntry(z);
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static String requiredProperty(String key) {
        String value = System.getProperty(key, "").trim();
        if (value.isEmpty()) throw new IllegalArgumentException("missing -D" + key);
        return value;
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }

    private static void equal(Object expected, Object actual, String message) {
        checks++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void finish(String name) {
        cases++;
        System.out.println("  PASS " + name);
    }

    private static final class FakeHost implements CliDispatcher.Host {
        final Path repoRoot;
        final PluginRepository repo;
        final File inbox;
        final Map<String, CliDispatcher.LauncherState> launchers = new HashMap<>();
        final Map<String, Boolean> externals = new HashMap<>();
        final List<String> failingStatusIds = new ArrayList<>();
        final List<String> externalCalls = new ArrayList<>();
        boolean failNextImport;
        String monetMode = "auto";
        int monetSeed = 0xFFEBC16C;
        boolean monetCorners = true;
        String prevMode = "auto";
        int prevSeed = 0xFFEBC16C;
        boolean prevCorners = true;
        boolean canRollback;

        FakeHost(Path base) throws IOException {
            this.repoRoot = base.resolve("repo");
            this.repo = new PluginRepository(repoRoot.toFile());
            this.inbox = base.resolve("cli-inbox").toFile();
            Files.createDirectories(this.inbox.toPath());
        }

        @Override public String packageName() { return "dev.codex.watchworkshop"; }
        @Override public int appVersionCode() { return 47; }
        @Override public String appVersionName() { return "1.0.1-rc38"; }
        @Override public int pid() { return 9876; }
        @Override public PluginRepository repository() { return repo; }
        @Override public File inboxDir() { return inbox; }

        @Override
        public PluginManifest importPackage(PluginRepository.Pending pending) throws Exception {
            if (failNextImport) {
                failNextImport = false;
                throw new IOException("simulated import failure");
            }
            PluginManifest existing = repo.load(pending.manifest.id);
            if (existing == null) return repo.install(pending);
            return repo.upgrade(pending, m -> {});
        }

        @Override
        public CliDispatcher.LauncherState readLauncher(String feature) {
            CliDispatcher.LauncherState s = launchers.get(feature);
            if (s != null) return s;
            return new CliDispatcher.LauncherState("available", "own", "未安装",
                    false, null, Arrays.asList("refresh", "install", "uninstall"));
        }

        @Override
        public CliDispatcher.LauncherState executeLauncher(String feature, String action) {
            CliDispatcher.LauncherState before = readLauncher(feature);
            CliDispatcher.LauncherState after;
            switch (action) {
                case "install":
                case "enable":
                    after = new CliDispatcher.LauncherState("installed", "own", "已启用",
                            true, Boolean.TRUE,
                            Arrays.asList("refresh", "update", "enable", "disable", "uninstall"));
                    launchers.put(feature, after);
                    return after;
                case "disable":
                    after = new CliDispatcher.LauncherState("disabled", "own", "已停用",
                            true, Boolean.FALSE,
                            Arrays.asList("refresh", "update", "enable", "disable", "uninstall"));
                    launchers.put(feature, after);
                    return after;
                case "update":
                    boolean en = Boolean.TRUE.equals(before.enabled);
                    after = new CliDispatcher.LauncherState(en ? "installed" : "disabled", "own",
                            en ? "已启用" : "已停用", true, en, before.actions);
                    launchers.put(feature, after);
                    return after;
                case "uninstall":
                    launchers.remove(feature);
                    String id = Arrays.asList("monet", "widgets", "capture").contains(feature)
                            ? "dev.owornate." + feature : feature;
                    repo.remove(id);
                    return new CliDispatcher.LauncherState("available", "own", "未安装",
                            false, null, Arrays.asList("refresh", "install"));
                default:
                    throw new IllegalArgumentException(action);
            }
        }

        @Override
        public boolean runExternal(String id, String action, Map<String, String> config)
                throws Exception {
            externalCalls.add(id + ":" + action);
            if ("status".equals(action) && failingStatusIds.contains(id)) {
                throw new IOException("simulated status read error");
            }
            if ("enable".equals(action)) {
                externals.put(id, true);
                return true;
            }
            if ("disable".equals(action)) {
                externals.put(id, false);
                return false;
            }
            if ("configure".equals(action)) {
                repo.saveConfig(id, config);
                return Boolean.TRUE.equals(externals.get(id));
            }
            if ("uninstall".equals(action)) {
                externals.remove(id);
                repo.remove(id);
                return false;
            }
            return Boolean.TRUE.equals(externals.get(id));
        }

        @Override
        public String configureApp(String id, String json) throws Exception {
            repo.stageAppConfig(id, json);
            return repo.commitAppConfig(id);
        }

        @Override
        public String operateApp(String id, String operation) {
            return "{\"status\":\"ok\",\"op\":\"" + operation + "\"}";
        }

        @Override
        public JSONObject monetStatus(boolean withPreview) {
            return monetPayload(withPreview, false);
        }

        @Override
        public JSONObject monetSet(String mode, Integer seed, Boolean corners) {
            prevMode = monetMode;
            prevSeed = monetSeed;
            prevCorners = monetCorners;
            canRollback = true;
            if (mode != null) monetMode = mode;
            if (seed != null) monetSeed = seed | 0xff000000;
            if (corners != null) monetCorners = corners;
            return monetPayload(true, false);
        }

        @Override
        public JSONObject monetRollback() {
            monetMode = prevMode;
            monetSeed = prevSeed;
            monetCorners = prevCorners;
            canRollback = false;
            return monetPayload(true, false);
        }

        private JSONObject monetPayload(boolean withPreview, boolean previewFailed) {
            JSONObject state = new JSONObject()
                    .put("ready", true)
                    .put("helperVersion", 6)
                    .put("mode", monetMode)
                    .put("seed", String.format("#%08X", monetSeed))
                    .put("corners", monetCorners);
            JSONObject out = new JSONObject()
                    .put("state", state)
                    .put("canRollback", canRollback)
                    .put("previewFailed", previewFailed);
            if (withPreview) {
                out.put("preview", new JSONObject().put("seed", String.format("#%08X", monetSeed)));
            }
            if (canRollback) {
                out.put("rollbackConfig", new JSONObject()
                        .put("mode", prevMode)
                        .put("seedArgb", String.format("#%08X", prevSeed))
                        .put("corners", prevCorners));
            }
            return out;
        }
    }
}
