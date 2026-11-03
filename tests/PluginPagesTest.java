package dev.codex.watchworkshop;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/** app-v1 page protocol: manifest, package storage, routes, bridge messages and runner. JVM only. */
final class PluginPagesTest {
    private static final String ID = "dev.example.page-test";
    private static final String HTML = "<!doctype html><title>t</title><script src=\"app.js\"></script>\n";
    private static Path root;
    private static int checks;
    private static int cases;

    interface Action { void run() throws Exception; }

    private PluginPagesTest() {}

    public static void main(String[] args) throws Exception {
        root = Paths.get(System.getProperty("plugin.test.root")).toAbsolutePath().normalize();
        Files.createDirectories(root);
        manifestContract();
        manifestRejections();
        pathRules();
        configRules();
        repositoryPackages();
        repositoryRejections();
        repositoryConfig();
        repositoryUpgrade();
        routes();
        bridgeMessages();
        runnerLifecycleAndConfig();
        runnerOperations();
        System.out.println("PluginPagesTest: OK (" + cases + " cases, " + checks + " checks)");
    }

    // ------------------------------------------------------------------
    // Manifest
    // ------------------------------------------------------------------

    private static void manifestContract() throws Exception {
        PluginManifest m = PluginManifest.parse(manifest(ID, 1).toString());
        equal("app-v1", m.runtime, "runtime");
        check(m.app(), "app()");
        equal("index.html", m.pageEntry, "page entry");
        equal(Arrays.asList("ping", "count"), m.operations, "operations");
        equal(Collections.emptyList(), m.targets, "targets default");
        equal("", m.statePublisher, "statePublisher defaults empty");
        check(m.settings.isEmpty() && m.defaults().isEmpty(), "no declarative settings");
        equal("", m.feature(), "no launcher role");
        check(!m.launcherExtension(), "not a launcher extension");

        JSONObject full = manifest(ID, 2).put("restoreOnBoot", true)
                .put("statePublisher", "hide-v1")
                .put("targets", new JSONArray().put("settings").put("launcher").put("systemui"))
                .put("page", new JSONObject().put("entry", "ui/main.htm"))
                .put("operations", new JSONArray());
        PluginManifest f = PluginManifest.parse(full.toString());
        check(f.restoreOnBoot, "app-v1 may restore on boot");
        equal(Arrays.asList("settings", "launcher", "systemui"), f.targets, "targets keep declaration order");
        equal("hide-v1", f.statePublisher, "hide-v1 publisher parses");
        equal("ui/main.htm", f.pageEntry, "nested .htm entry");
        check(f.operations.isEmpty(), "zero operations allowed");
        equal("hooks/launcher.js", PluginManifest.hookFile("launcher"), "launcher hook file");
        equal("hooks/settings.js", PluginManifest.hookFile("settings"), "settings hook file");
        equal("hooks/systemui.js", PluginManifest.hookFile("systemui"), "systemui hook file");

        JSONObject sixteen = manifest(ID, 1);
        JSONArray ops = new JSONArray();
        for (int i = 0; i < 16; i++) ops.put("op" + i);
        sixteen.put("operations", ops);
        equal(16, PluginManifest.parse(sixteen.toString()).operations.size(), "16 operations");

        // Existing runtimes are unchanged and still parse.
        equal(Collections.emptyList(), PluginManifest.parse(shell("com.example.shell").toString()).operations,
                "shell has no operations");
        equal("", PluginManifest.parse(launcher("com.example.hook").toString()).pageEntry,
                "launcher has no page");
        finish("manifest contract");
    }

    private static void manifestRejections() throws Exception {
        List<String> invalid = new ArrayList<>();
        invalid.add(manifest("monet", 1).toString());
        invalid.add(manifest("dev.owornate.capture", 1).toString());
        invalid.add(manifest(ID, 1).put("settings", new JSONArray().put(choice())).toString());
        invalid.add(manifest(ID, 1).put("nativeSettings", new JSONArray()).toString());
        JSONObject noPage = manifest(ID, 1);
        noPage.remove("page");
        invalid.add(noPage.toString());
        JSONObject noOps = manifest(ID, 1);
        noOps.remove("operations");
        invalid.add(noOps.toString());
        invalid.add(manifest(ID, 1).put("page", "index.html").toString());
        invalid.add(manifest(ID, 1).put("page", new JSONObject().put("entry", "index.html").put("x", 1)).toString());
        for (String entry : Arrays.asList("app.css", "../index.html", ".index.html", "__owo/index.html",
                "a/b/c/d/e/index.html", "dir/", "", "a//index.html", "index.HTML.js", "sp ace.html")) {
            invalid.add(manifest(ID, 1).put("page", new JSONObject().put("entry", entry)).toString());
        }
        JSONArray seventeen = new JSONArray();
        for (int i = 0; i < 17; i++) seventeen.put("op" + i);
        invalid.add(manifest(ID, 1).put("operations", seventeen).toString());
        invalid.add(manifest(ID, 1).put("operations", "ping").toString());
        for (String op : Arrays.asList("Ping", "1ping", "status", "enable", "disable", "configure",
                "uninstall", "restore", "a-b", "")) {
            invalid.add(manifest(ID, 1).put("operations", new JSONArray().put(op)).toString());
        }
        invalid.add(manifest(ID, 1).put("operations", new JSONArray().put("ping").put("ping")).toString());
        invalid.add(manifest(ID, 1).put("operations", new JSONArray().put(1)).toString());
        invalid.add(manifest(ID, 1).put("targets", new JSONArray().put("launcher").put("launcher")).toString());
        invalid.add(manifest(ID, 1).put("targets", new JSONArray().put("launcher").put("settings").put("systemui").put("other")).toString());
        invalid.add(manifest(ID, 1).put("targets", "launcher").toString());
        invalid.add(manifest(ID, 1).put("statePublisher", "hide-v2").toString());
        invalid.add(manifest(ID, 1).put("statePublisher", "").toString());
        invalid.add(manifest(ID, 1).put("statePublisher", 1).toString());
        invalid.add(shell("com.example.shell").put("statePublisher", "hide-v1").toString());
        invalid.add(launcher("com.example.hook").put("statePublisher", "hide-v1").toString());
        invalid.add(shell("com.example.shell").put("page", new JSONObject().put("entry", "index.html")).toString());
        invalid.add(shell("com.example.shell").put("operations", new JSONArray()).toString());
        invalid.add(launcher("com.example.hook").put("targets", new JSONArray()).toString());
        invalid.add(launcher("com.example.hook").put("restoreOnBoot", true).toString());
        for (String json : invalid) {
            expect(IOException.class, () -> PluginManifest.parse(json), "rejects " + json.length());
        }
        finish("manifest rejections");
    }

    // ------------------------------------------------------------------
    // Path and configuration rules
    // ------------------------------------------------------------------

    private static void pathRules() throws Exception {
        for (String ok : Arrays.asList("index.html", "js/app.js", "img/Logo-2_x.PNG", "a/b/c/d/e.css",
                "fonts/x.woff2", "data.json", "-dash.svg")) {
            check(PluginManifest.pagePathProblem(ok) == null, "accepts " + ok);
        }
        for (String bad : Arrays.asList(null, "", "/index.html", "index.html/", "../a.css", "a/../b.css",
                "./a.css", ".hidden.css", "a/.b/c.css", "__owo/x.js", "__OWO/x.js", "a/b/c/d/e/f.css",
                "x.exe", "noext", "a.", "a b.css", "a\\b.css", "a%2fb.css", "a/b//c.css",
                repeat("a", 65) + ".css", repeat("a/", 3) + repeat("b", 160) + ".css")) {
            check(PluginManifest.pagePathProblem(bad) != null, "rejects " + bad);
        }
        equal("png", PluginManifest.pageExtension("img/Logo.PNG"), "extension lower case");
        equal("", PluginManifest.pageExtension("dir.d/file"), "extension of last segment only");
        check(PluginManifest.pageText("a.js") && PluginManifest.pageText("a.SVG"), "text types");
        check(!PluginManifest.pageText("a.png") && !PluginManifest.pageText("a.woff"), "binary types");
        finish("page path rules");
    }

    private static void configRules() throws Exception {
        equal("{\"a\":true,\"b\":\"x\",\"c\":[\"p\",3],\"d\":-7}",
                PluginManifest.normalizeAppConfig("{\"d\":-7,\"c\":[\"p\",3],\"b\":\"x\",\"a\":true}"),
                "sorted canonical config");
        equal("{}", PluginManifest.normalizeAppConfig(" { } "), "empty object");
        equal("{\"s\":\"<\\/script>\"}", PluginManifest.normalizeAppConfig("{\"s\":\"</script>\"}"),
                "string escaping stays valid JSON");
        JSONObject many = new JSONObject();
        for (int i = 0; i < 64; i++) many.put("k" + i, i);
        check(PluginManifest.normalizeAppConfig(many.toString()).startsWith("{\"k0\":0"), "64 keys");
        JSONArray items = new JSONArray();
        for (int i = 0; i < 512; i++) items.put("com.example.app" + i);
        check(PluginManifest.normalizeAppConfig(new JSONObject().put("apps", items).toString())
                .contains("com.example.app511"), "512 array items");

        List<String> invalid = new ArrayList<>(Arrays.asList(
                null, "", "[]", "\"x\"", "1", "{\"a\":null}", "{\"a\":1.5}", "{\"a\":3000000000}",
                "{\"a\":{}}", "{\"a\":[true]}", "{\"a\":[null]}", "{\"a\":[[1]]}", "{\"1a\":1}",
                "{\"a-b\":1}", "{\"" + repeat("k", 33) + "\":1}", "{\"a\":1} x", "{\"a\":1,\"a\":2}",
                "{\"a\":\"" + repeat("x", 4097) + "\"}", "{\"a\":[\"" + repeat("x", 256) + "\"]}",
                "{\"a\":\"\\u0000\"}", "{\"a\":1"));
        JSONObject tooMany = new JSONObject();
        for (int i = 0; i < 65; i++) tooMany.put("k" + i, i);
        invalid.add(tooMany.toString());
        JSONArray tooLong = new JSONArray();
        for (int i = 0; i < 513; i++) tooLong.put(i);
        invalid.add(new JSONObject().put("a", tooLong).toString());
        invalid.add("{\"a\":\"" + repeat("x", 128 * 1024) + "\"}");
        for (String json : invalid) {
            expect(IOException.class, () -> PluginManifest.normalizeAppConfig(json), "config rejects");
        }
        finish("app config rules");
    }

    // ------------------------------------------------------------------
    // Repository
    // ------------------------------------------------------------------

    private static void repositoryPackages() throws Exception {
        PluginRepository repository = new PluginRepository(newCase("packages").toFile());
        JSONObject json = manifest(ID, 1).put("targets", new JSONArray().put("launcher").put("settings").put("systemui"));
        byte[] archive = zip(entry("plugin.json", json.toString()), entry("control.sh", script()),
                entry("hooks/launcher.js", "plugin.report('x');\n"),
                entry("hooks/settings.js", "void 0;\n"),
                entry("hooks/systemui.js", "plugin.id;\n"),
                entry("page/index.html", HTML), entry("page/js/app.js", "'use strict';\r\n"),
                entry("page/img/Icon.PNG", new byte[] {(byte) 0x89, 'P', 'N', 'G'}),
                entry("page/a/b/c/d/deep.css", "body{}"));
        PluginRepository.Pending pending = repository.stage(new ByteArrayInputStream(archive));
        check(repository.list().isEmpty(), "staging does not register");
        PluginRepository.Pending reread = repository.pending(pending.token);
        equal(ID, reread.manifest.id, "nested staged directory re-reads");
        PluginManifest installed = repository.install(pending);
        equal(ID, installed.id, "installed id");
        equal(1, repository.list().size(), "listed");

        File page = repository.pageFile(ID, "index.html");
        check(page != null && new String(Files.readAllBytes(page.toPath()), StandardCharsets.UTF_8).equals(HTML),
                "page entry served byte-for-byte");
        check(repository.pageFile(ID, "js/app.js") != null, "nested page file");
        check(repository.pageFile(ID, "a/b/c/d/deep.css") != null, "deepest page file");
        check(repository.pageFile(ID, "img/Icon.PNG") != null, "binary page file");
        check(repository.pageFile(ID, "missing.html") == null, "missing page file is null");
        check(repository.pageFile(ID, "../plugin.json") == null, "traversal is null");
        check(repository.pageFile(ID, "control.sh") == null, "non-page type is null");
        check(repository.pageFile("com.example.absent", "index.html") == null, "unknown plugin is null");

        equal(script(), new String(repository.payload(ID, "control.sh"), StandardCharsets.UTF_8), "control payload");
        equal("void 0;\n", new String(repository.payload(ID, "hooks/settings.js"), StandardCharsets.UTF_8),
                "hook payload");
        equal("plugin.id;\n", new String(repository.payload(ID, "hooks/systemui.js"), StandardCharsets.UTF_8),
                "systemui hook payload");
        expect(IllegalStateException.class, () -> repository.payload(ID, "page/index.html"), "page is not a payload");
        expect(IllegalStateException.class, () -> repository.payload(ID, "plugin.sh"), "shell payload absent");

        Path data = repository.dataDir(ID).toPath();
        Files.write(data.resolve("keep.txt"), new byte[] {1});
        repository.remove(ID);
        check(repository.load(ID) == null && repository.pageFile(ID, "index.html") == null, "removed");
        check(Files.exists(data.resolve("keep.txt")), "data kept after removal");
        finish("repository packages");
    }

    private static void repositoryRejections() throws Exception {
        Path caseRoot = newCase("rejections");
        PluginRepository repository = new PluginRepository(caseRoot.toFile());
        String m = manifest(ID, 1).toString();
        String withLauncher = manifest(ID, 1).put("targets", new JSONArray().put("launcher")).toString();
        List<byte[]> invalid = new ArrayList<>();
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()), entry("page/index.html", HTML),
                entry("README.md", "x")));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()), entry("page/index.html", HTML),
                entry("page/tool.exe", "x")));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()), entry("page/index.html", HTML),
                entry("page/.hidden.css", "x")));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()), entry("page/index.html", HTML),
                entry("page/__owo/bridge.js", "x")));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()), entry("page/", ""),
                entry("page/index.html", HTML)));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()), entry("page/index.html", HTML),
                entry("page/A.css", "a"), entry("page/a.css", "b")));
        invalid.add(zip(entry("plugin.json", m), entry("page/index.html", HTML)));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()), entry("page/other.html", HTML)));
        invalid.add(zip(entry("plugin.json", withLauncher), entry("control.sh", script()),
                entry("page/index.html", HTML)));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()), entry("page/index.html", HTML),
                entry("hooks/launcher.js", "x\n")));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", "\uFEFF" + script()),
                entry("page/index.html", HTML)));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", "#!/system/bin/sh\r\n"),
                entry("page/index.html", HTML)));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", ""), entry("page/index.html", HTML)));
        invalid.add(zip(entry("plugin.json", withLauncher), entry("control.sh", script()),
                entry("hooks/launcher.js", "a\r\nb"), entry("page/index.html", HTML)));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()),
                entry("page/index.html", new byte[] {(byte) 0xff, 0x0a})));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()),
                entry("page/index.html", "a\0b")));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()), entry("page/index.html", HTML),
                entry("page/big.png", new byte[1024 * 1024 + 1])));
        invalid.add(zip(entry("plugin.json", m), entry("control.sh", script()), entry("page/index.html", HTML),
                entry("page/a/b/c/d/e/f.css", "x")));
        invalid.add(zip(entry("plugin.json", m), entry("plugin.sh", script()), entry("page/index.html", HTML)));
        List<Entry> tooMany = new ArrayList<>(Arrays.asList(entry("plugin.json", m), entry("control.sh", script()),
                entry("page/index.html", HTML)));
        for (int i = 0; i < 64; i++) tooMany.add(entry("page/f" + i + ".css", "x"));
        invalid.add(zip(tooMany.toArray(new Entry[0])));
        invalid.add(zip(entry("plugin.json", shell("com.example.shell").toString()),
                entry("plugin.sh", script()), entry("control.sh", script())));
        invalid.add(zip(entry("plugin.json", shell("com.example.shell").toString()),
                entry("plugin.sh", script()), entry("page/index.html", HTML)));
        int index = 0;
        for (byte[] archive : invalid) {
            int number = index++;
            expect(IOException.class, () -> repository.stage(new ByteArrayInputStream(archive)),
                    "package rejection " + number);
        }
        List<Entry> maximum = new ArrayList<>(Arrays.asList(entry("plugin.json", m), entry("control.sh", script())));
        maximum.add(entry("page/index.html", HTML));
        for (int i = 0; i < 63; i++) maximum.add(entry("page/f" + i + ".css", "x"));
        repository.cancel(repository.stage(new ByteArrayInputStream(zip(maximum.toArray(new Entry[0])))));
        Path pending = caseRoot.resolve("pending");
        try (java.util.stream.Stream<Path> left = Files.list(pending)) {
            check(left.count() == 0, "rejected or cancelled packages leave no pending files");
        }
        finish("repository rejections");
    }

    private static void repositoryConfig() throws Exception {
        PluginRepository repository = new PluginRepository(newCase("config").toFile());
        install(repository, manifest(ID, 1).toString());
        equal("{}", repository.appConfig(ID), "empty before first save");
        check(repository.config(ID).isEmpty(), "declarative config is empty");
        expect(IllegalStateException.class, () -> repository.saveConfig(ID, Collections.<String, String>emptyMap()),
                "declarative save refused");
        File candidate = repository.stageAppConfig(ID, "{\"z\":1,\"a\":[\"x\"]}");
        equal(".config-pending.json", candidate.getName(), "candidate name");
        equal("{}", repository.appConfig(ID), "staging does not change saved config");
        equal("{\"a\":[\"x\"],\"z\":1}", repository.commitAppConfig(ID), "commit returns canonical");
        equal("{\"a\":[\"x\"],\"z\":1}", repository.appConfig(ID), "saved config");
        check(!candidate.exists(), "commit consumes candidate");
        repository.stageAppConfig(ID, "{\"z\":2}");
        repository.discardAppConfig(ID);
        check(!candidate.exists(), "discard removes candidate");
        equal("{\"a\":[\"x\"],\"z\":1}", repository.appConfig(ID), "discard keeps saved config");
        expect(IOException.class, () -> repository.stageAppConfig(ID, "{\"a\":null}"), "invalid candidate");
        check(!candidate.exists(), "invalid candidate is not written");
        equal("config.json", repository.appConfigFile(ID).getName(), "config file for scripts");

        String shellId = "com.example.shell";
        repository.install(repository.stage(new ByteArrayInputStream(zip(entry("plugin.json",
                shell(shellId).toString()), entry("plugin.sh", script())))));
        expect(IllegalStateException.class, () -> repository.appConfig(shellId), "shell has no page config");
        expect(IllegalStateException.class, () -> repository.stageAppConfig(shellId, "{}"), "shell stage refused");
        finish("repository app config");
    }

    private static void repositoryUpgrade() throws Exception {
        PluginRepository repository = new PluginRepository(newCase("upgrade").toFile());
        install(repository, manifest(ID, 1).toString());
        repository.stageAppConfig(ID, "{\"keep\":true}");
        repository.commitAppConfig(ID);

        PluginRepository.Pending failing = repository.stage(new ByteArrayInputStream(appZip(
                manifest(ID, 2).toString(), "<p>v2</p>")));
        expect(IOException.class, () -> repository.upgrade(failing, m -> { throw new IOException("state differs"); }),
                "verifier failure");
        equal(1, repository.load(ID).versionCode, "rollback keeps v1");
        equal(HTML, read(repository.pageFile(ID, "index.html")), "rollback keeps v1 page");

        PluginRepository.Pending next = repository.stage(new ByteArrayInputStream(appZip(
                manifest(ID, 3).toString(), "<p>v3</p>")));
        List<Integer> seen = new ArrayList<>();
        repository.upgrade(next, m -> seen.add(m.versionCode));
        equal(Collections.singletonList(3), seen, "verifier sees candidate");
        equal(3, repository.load(ID).versionCode, "upgraded");
        equal("<p>v3</p>", read(repository.pageFile(ID, "index.html")), "new page served");
        equal("{\"keep\":true}", repository.appConfig(ID), "config kept across upgrade");

        PluginRepository.Pending same = repository.stage(new ByteArrayInputStream(appZip(
                manifest(ID, 3).toString(), HTML)));
        expect(IllegalStateException.class, () -> repository.upgradeFrom(same), "same version refused");
        repository.cancel(same);
        JSONObject shellSameId = shell(ID).put("versionCode", 9);
        PluginRepository.Pending other = repository.stage(new ByteArrayInputStream(zip(
                entry("plugin.json", shellSameId.toString()), entry("plugin.sh", script()))));
        expect(IllegalStateException.class, () -> repository.upgradeFrom(other), "runtime switch refused");
        finish("repository upgrade");
    }

    // ------------------------------------------------------------------
    // Routes and bridge messages
    // ------------------------------------------------------------------

    private static void routes() throws Exception {
        String host = PluginPageRoutes.host(ID);
        check(host.matches("p-[0-9a-f]{32}\\.owornate\\.invalid"), "host shape " + host);
        equal(host, PluginPageRoutes.host(ID), "host is stable");
        check(!host.equals(PluginPageRoutes.host("dev.example.other")), "hosts differ per plugin");
        String origin = "https://" + host;
        equal(origin, PluginPageRoutes.origin(ID), "origin");
        PluginManifest m = PluginManifest.parse(manifest(ID, 1).toString());
        equal(origin + "/index.html", PluginPageRoutes.entryUrl(m), "entry URL");

        route(origin, PluginPageRoutes.Kind.FILE, "index.html");
        route(origin + "/", PluginPageRoutes.Kind.FILE, "index.html");
        route("https://" + host.toUpperCase(java.util.Locale.ROOT) + "/index.html", PluginPageRoutes.Kind.FILE,
                "index.html");
        route(origin + "/js/app.js?v=2#top", PluginPageRoutes.Kind.FILE, "js/app.js");
        route(origin + "/__owo/bridge.js", PluginPageRoutes.Kind.BRIDGE, "");
        route(origin + "/__owo/base.css", PluginPageRoutes.Kind.BASE_CSS, "");
        route(origin + "/__owo/icon/com.android.settings.png", PluginPageRoutes.Kind.ICON, "com.android.settings");
        for (String rejected : Arrays.asList(origin + "/__owo/icon/..%2Fx.png", origin + "/__owo/icon/bad.png",
                origin + "/__owo/other.js", origin + "/__owo/", "http://" + host + "/index.html",
                "https://" + host + ":443/index.html", "https://u@" + host + "/index.html",
                "https://p-0.owornate.invalid/index.html", "https://example.com/index.html",
                origin + "/a/../index.html", origin + "/%2e%2e/plugin.json", origin + "/dir/",
                origin + "/plugin.json.exe", origin + "/.hidden.css", "file:///data/index.html",
                "javascript:alert(1)", "about:blank", "::", null)) {
            route(rejected, PluginPageRoutes.Kind.REJECT, "");
        }
        check(PluginPageRoutes.route(ID, "index.html", origin + "/sub/page.htm").document(), "htm is a document");
        check(!PluginPageRoutes.route(ID, "index.html", origin + "/app.js").document(), "script is not a document");
        check(!PluginPageRoutes.route(ID, "index.html", origin + "/__owo/bridge.js").document(),
                "bridge is not a document");
        equal("text/html", PluginPageRoutes.mimeType("index.html"), "html mime");
        equal("text/javascript", PluginPageRoutes.mimeType("a/b.mjs"), "module mime");
        equal("image/svg+xml", PluginPageRoutes.mimeType("x.SVG"), "svg mime");
        equal("font/woff2", PluginPageRoutes.mimeType("f.woff2"), "font mime");
        Map<String, String> headers = PluginPageRoutes.headers();
        String csp = headers.get("Content-Security-Policy");
        check(csp.contains("script-src 'self'") && !csp.contains("unsafe-eval")
                && !csp.matches(".*script-src[^;]*unsafe-inline.*"), "CSP forbids inline and eval scripts");
        check(csp.contains("worker-src 'none'") && csp.contains("object-src 'none'"), "CSP blocks workers/plugins");
        equal("nosniff", headers.get("X-Content-Type-Options"), "nosniff");
        equal("no-store", headers.get("Cache-Control"), "no-store");
        expect(IllegalArgumentException.class, () -> PluginPageRoutes.host("../x"), "unsafe id host");
        finish("page routes");
    }

    private static void bridgeMessages() throws Exception {
        PluginManifest m = PluginManifest.parse(manifest(ID, 1).toString());
        PluginBridgeProtocol.Request info = PluginBridgeProtocol.parse("{\"id\":1,\"method\":\"info\"}", m);
        check(info.id == 1 && info.method == PluginBridgeProtocol.Method.INFO, "info");
        check(PluginBridgeProtocol.parse("{\"id\":0,\"method\":\"status\",\"args\":{}}", m).method
                == PluginBridgeProtocol.Method.STATUS, "status with empty args");
        PluginBridgeProtocol.Request invoke = PluginBridgeProtocol.parse(
                "{\"id\":7,\"method\":\"invoke\",\"args\":{\"operation\":\"count\"}}", m);
        equal("count", invoke.operation, "declared operation");
        PluginBridgeProtocol.Request save = PluginBridgeProtocol.parse(
                "{\"id\":8,\"method\":\"config.save\",\"args\":{\"config\":{\"b\":1,\"a\":\"x\"}}}", m);
        equal("{\"a\":\"x\",\"b\":1}", save.config, "config canonicalised before saving");
        for (String method : Arrays.asList("apps", "config.get", "openManagement")) {
            check(PluginBridgeProtocol.parse("{\"id\":2,\"method\":\"" + method + "\"}", m).method.wire.equals(method),
                    "method " + method);
        }

        badRequest(null, -1, m);
        badRequest("not json", -1, m);
        badRequest("[]", -1, m);
        badRequest("{\"method\":\"info\"}", -1, m);
        badRequest("{\"id\":-1,\"method\":\"info\"}", -1, m);
        badRequest("{\"id\":\"1\",\"method\":\"info\"}", -1, m);
        badRequest("{\"id\":1.5,\"method\":\"info\"}", -1, m);
        badRequest("{\"id\":1,\"method\":\"info\"} {}", -1, m);
        badRequest("{\"id\":3,\"method\":\"shell\"}", 3, m);
        badRequest("{\"id\":3,\"method\":\"enable\"}", 3, m);
        badRequest("{\"id\":4,\"method\":\"info\",\"plugin\":\"dev.example.other\"}", 4, m);
        badRequest("{\"id\":5,\"method\":\"invoke\",\"args\":{\"operation\":\"status\"}}", 5, m);
        badRequest("{\"id\":5,\"method\":\"invoke\",\"args\":{\"operation\":\"rm -rf /\"}}", 5, m);
        badRequest("{\"id\":5,\"method\":\"invoke\",\"args\":{\"operation\":\"ping\",\"argv\":[\"x\"]}}", 5, m);
        badRequest("{\"id\":5,\"method\":\"invoke\",\"args\":{\"operation\":\"ping\",\"id\":\"dev.example.other\"}}", 5, m);
        badRequest("{\"id\":6,\"method\":\"config.save\",\"args\":{\"config\":[]}}", 6, m);
        badRequest("{\"id\":6,\"method\":\"config.save\",\"args\":{\"config\":{\"a\":1.5}}}", 6, m);
        badRequest("{\"id\":6,\"method\":\"status\",\"args\":[]}", 6, m);
        badRequest("{\"id\":6,\"method\":\"status\",\"args\":{\"x\":1}}", 6, m);
        badRequest("{\"id\":6,\"method\":\"info\",\"args\":\"x\"}", 6, m);
        badRequest("{\"id\":9,\"method\":\"config.save\",\"args\":{\"config\":{\"a\":\""
                + repeat("x", 170 * 1024) + "\"}}}", -1, m);

        JSONObject reply = new JSONObject(PluginBridgeProtocol.reply(3, "{\"x\":1}"));
        check(reply.getInt("id") == 3 && reply.getBoolean("ok") && reply.getJSONObject("result").getInt("x") == 1,
                "reply shape");
        JSONObject error = new JSONObject(PluginBridgeProtocol.error(4, "坏\"错误\n" + repeat("x", 400)));
        check(!error.getBoolean("ok") && error.getString("error").length() == 300, "error shape and length");
        equal("页面请求失败", new JSONObject(PluginBridgeProtocol.error(1, null)).getString("error"), "default error");
        JSONObject event = new JSONObject(PluginBridgeProtocol.event("status", "{\"busy\":true}"));
        check(event.getString("event").equals("status") && event.getJSONObject("data").getBoolean("busy"),
                "event shape");
        JSONObject described = new JSONObject(PluginBridgeProtocol.info(m));
        check(described.getString("id").equals(ID) && described.getJSONArray("operations").length() == 2,
                "info content");
        JSONObject unknown = new JSONObject(PluginBridgeProtocol.status(null, false, true, null));
        check(unknown.isNull("enabled") && unknown.getBoolean("busy") && unknown.getString("error").isEmpty(),
                "unknown status is null");
        JSONArray apps = new JSONArray(PluginBridgeProtocol.apps(Arrays.asList(
                new PluginBridgeProtocol.App("com.a", "<b>名</b>", true))));
        check(apps.getJSONObject(0).getString("label").equals("<b>名</b>")
                && apps.getJSONObject(0).getBoolean("system"), "apps carry labels as data");
        finish("bridge messages");
    }

    // ------------------------------------------------------------------
    // Runner with a scripted shell
    // ------------------------------------------------------------------

    /** Simulates control.sh: lifecycle receipts, configure, two operations. */
    static final class FakeApp implements PluginRunner.Shell {
        final List<String> commands = new ArrayList<>();
        final List<String> seenConfig = new ArrayList<>();
        boolean enabled;
        boolean failConfigure;
        boolean enableOnConfigure;
        String operationOutput = "log line\nOWORNATE_APP_V1 {\"pong\": true}\n";

        @Override public PluginRunner.Result run(String command) throws Exception {
            commands.add(command);
            String action = last(command);
            Matcher config = Pattern.compile("export OW_PLUGIN_CONFIG='([^']*)'").matcher(command);
            check(config.find(), "every app command names its config file");
            check(command.contains("export OW_PLUGIN_PACKAGE='") && command.contains("control.sh' '" + action + "'"),
                    "runs control.sh from the package");
            check(!command.contains("OW_SETTING_"), "no declarative settings for app-v1");
            switch (action) {
                case "status": return receipt();
                case "enable": enabled = true; return receipt();
                case "disable": case "uninstall": enabled = false; return receipt();
                case "restore": enabled = true; return receipt();
                case "configure": {
                    Path file = Paths.get(config.group(1));
                    seenConfig.add(file.getFileName() + "=" + new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim());
                    if (failConfigure) return new PluginRunner.Result(4, "configuration rejected");
                    if (enableOnConfigure) enabled = true;
                    return receipt();
                }
                case "ping": return new PluginRunner.Result(0, operationOutput);
                default: return new PluginRunner.Result(2, "unsupported");
            }
        }

        PluginRunner.Result receipt() {
            return new PluginRunner.Result(0, "OWORNATE_PLUGIN_V1 " + (enabled ? "enabled" : "disabled") + "\n");
        }

        static String last(String command) {
            int end = command.lastIndexOf('\'');
            int start = command.lastIndexOf('\'', end - 1);
            return command.substring(start + 1, end);
        }
    }

    private static void runnerLifecycleAndConfig() throws Exception {
        PluginRepository repository = new PluginRepository(newCase("runner").toFile());
        install(repository, manifest(ID, 1).put("restoreOnBoot", true).toString());
        FakeApp shell = new FakeApp();
        PluginRunner runner = new PluginRunner(repository, shell);
        check(!runner.read(ID), "initially disabled");
        check(shell.commands.get(0).contains(".operation-lock"), "shares the shell-v1 operation lock");
        check(runner.perform(ID, "enable", null), "enable confirmed");
        check(repository.restoreRequested(ID), "enable records restore intent");
        equal("enable", FakeApp.last(shell.commands.get(shell.commands.size() - 2)), "enable then status");

        String saved = runner.configure(ID, "{\"hidden\":[\"com.a\",\"com.b\"],\"gesture\":\"double\"}");
        equal("{\"gesture\":\"double\",\"hidden\":[\"com.a\",\"com.b\"]}", saved, "configure returns canonical");
        equal(".config-pending.json={\"gesture\":\"double\",\"hidden\":[\"com.a\",\"com.b\"]}",
                shell.seenConfig.get(0), "script reads the candidate");
        equal(saved, repository.appConfig(ID), "committed after success");
        check(runner.read(ID), "configure keeps enabled");

        shell.failConfigure = true;
        expect(IOException.class, () -> runner.configure(ID, "{\"gesture\":\"long\"}"), "failed configure");
        equal(saved, repository.appConfig(ID), "failed configure keeps old document");
        check(!Files.exists(repository.dataDir(ID).toPath().resolve(".config-pending.json")), "candidate discarded");
        shell.failConfigure = false;

        check(!runner.perform(ID, "disable", null), "disable confirmed");
        check(!repository.restoreRequested(ID), "disable clears intent");
        shell.enableOnConfigure = true;
        expect(IOException.class, () -> runner.configure(ID, "{\"gesture\":\"long\"}"), "configure must not enable");
        equal(saved, repository.appConfig(ID), "state change keeps old document");
        shell.enableOnConfigure = false;
        shell.enabled = false;

        int before = shell.commands.size();
        expect(IOException.class, () -> runner.configure(ID, "{\"x\":null}"), "invalid document");
        equal(before + 1, shell.commands.size(), "invalid document only reads status");
        expect(IOException.class, () -> runner.perform(ID, "configure",
                Collections.singletonMap("gesture", "single")), "declarative configure refused");
        expect(IOException.class, () -> runner.perform(ID, "reboot", null), "unknown lifecycle action");

        check(runner.perform(ID, "enable", null), "re-enable");
        check(runner.restore(ID), "restore after recorded enable");
        check(!runner.perform(ID, "uninstall", null), "uninstall");
        check(repository.load(ID) == null, "uninstall removes package");
        check(Files.exists(repository.dataDir(ID).toPath().resolve("config.json")), "uninstall keeps config");

        String command = PluginRunner.appCommand(new File(root.toFile(), "pkg 'x"), new File(root.toFile(), "data"),
                "ping", new File(root.toFile(), "data/config.json"));
        check(command.endsWith("control.sh' 'ping'") && command.contains("pkg '\"'\"'x"), "app command quoting");
        for (String action : Arrays.asList("rm -rf /", "Ping", "a;b", "", "$(id)")) {
            expect(IOException.class, () -> PluginRunner.appCommand(root.toFile(), root.toFile(), action,
                    root.toFile()), "app command rejects " + action);
        }
        finish("runner lifecycle and config");
    }

    private static void runnerOperations() throws Exception {
        PluginRepository repository = new PluginRepository(newCase("operations").toFile());
        install(repository, manifest(ID, 1).toString());
        FakeApp shell = new FakeApp();
        PluginRunner runner = new PluginRunner(repository, shell);
        equal("{\"pong\":true}", runner.operate(ID, "ping"), "operation JSON returned canonically");
        check(shell.commands.get(0).contains("config.json'"), "operations read the saved config");

        int before = shell.commands.size();
        expect(IOException.class, () -> runner.operate(ID, "uninstall"), "lifecycle name is not an operation");
        expect(IOException.class, () -> runner.operate(ID, "reboot"), "undeclared operation");
        expect(IOException.class, () -> runner.operate("com.example.absent", "ping"), "unknown plugin");
        equal(before, shell.commands.size(), "rejected operations never reach the shell");

        for (String output : Arrays.asList("", "OWORNATE_APP_V1", "OWORNATE_APP_V1 []", "OWORNATE_APP_V1 1",
                "OWORNATE_APP_V1 {\"a\":1} trailing", "OWORNATE_APP_V1 {bad", "{\"a\":1}",
                "OWORNATE_APP_V1 {\"a\":1}\nlater line", "OWORNATE_PLUGIN_V1 enabled")) {
            shell.operationOutput = output;
            expect(IOException.class, () -> runner.operate(ID, "ping"), "bad receipt " + output.length());
        }
        shell.operationOutput = "OWORNATE_APP_V1 {\"big\":\"" + repeat("x", 70 * 1024) + "\"}";
        expect(IOException.class, () -> runner.operate(ID, "ping"), "oversized result");
        equal("{\"a\":[1,\"b\"]}", PluginRunner.parseOperationResult("x\r\nOWORNATE_APP_V1 {\"a\":[1,\"b\"]}\r\n"),
                "CRLF receipt");

        PluginRunner failing = new PluginRunner(repository, command -> new PluginRunner.Result(7, "boom"));
        expect(IOException.class, () -> failing.operate(ID, "ping"), "non-zero exit is an error");
        PluginRunner busy = new PluginRunner(repository, command -> new PluginRunner.Result(1, "OW_PLUGIN_BUSY"));
        try {
            busy.operate(ID, "ping");
            throw new AssertionError("busy must fail");
        } catch (IOException e) {
            check(e.getMessage().contains("仍在执行"), "busy lock message");
        }
        finish("runner operations");
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static void route(String url, PluginPageRoutes.Kind kind, String value) {
        PluginPageRoutes.Route route = PluginPageRoutes.route(ID, "index.html", url);
        check(route.kind == kind && route.value.equals(value), "route " + url + " -> " + route.kind + " " + route.value);
    }

    private static void badRequest(String message, int id, PluginManifest m) {
        try {
            PluginBridgeProtocol.parse(message, m);
        } catch (PluginBridgeProtocol.BadRequest bad) {
            check(bad.id == id, "bad request id " + bad.id + " expected " + id + " for " + abbreviate(message));
            return;
        }
        throw new AssertionError("expected bad request: " + abbreviate(message));
    }

    private static JSONObject manifest(String id, int versionCode) throws Exception {
        return new JSONObject().put("schemaVersion", 1).put("runtime", "app-v1")
                .put("permissions", new JSONArray().put("root")).put("device", device())
                .put("id", id).put("name", "页面插件").put("description", "仅用于本地测试")
                .put("versionName", "1.0." + versionCode).put("versionCode", versionCode)
                .put("settings", new JSONArray())
                .put("page", new JSONObject().put("entry", "index.html"))
                .put("operations", new JSONArray().put("ping").put("count"));
    }

    private static JSONObject shell(String id) throws Exception {
        return new JSONObject().put("schemaVersion", 1).put("runtime", "shell-v1")
                .put("permissions", new JSONArray().put("root")).put("device", device())
                .put("id", id).put("name", "脚本插件").put("description", "仅用于本地测试")
                .put("versionName", "1.0.0").put("versionCode", 1).put("settings", new JSONArray());
    }

    private static JSONObject launcher(String id) throws Exception {
        return shell(id).put("runtime", "launcher-v1");
    }

    private static JSONObject device() throws Exception {
        return new JSONObject().put("model", "OW20W1").put("firmware", "OW20W1_11_A.92")
                .put("sdk", 27).put("abi", "armeabi-v7a");
    }

    private static JSONObject choice() throws Exception {
        return new JSONObject().put("type", "choice").put("key", "mode").put("title", "模式")
                .put("default", "a").put("options", new JSONArray()
                        .put(new JSONObject().put("value", "a").put("label", "A"))
                        .put(new JSONObject().put("value", "b").put("label", "B")));
    }

    private static String script() {
        return "#!/system/bin/sh\necho OWORNATE_PLUGIN_V1 disabled\n";
    }

    private static void install(PluginRepository repository, String manifest) throws Exception {
        repository.install(repository.stage(new ByteArrayInputStream(appZip(manifest, HTML))));
    }

    private static byte[] appZip(String manifest, String html) throws IOException {
        return zip(entry("plugin.json", manifest), entry("control.sh", script()), entry("page/index.html", html));
    }

    static final class Entry {
        final String name;
        final byte[] data;
        Entry(String name, byte[] data) { this.name = name; this.data = data; }
    }

    private static Entry entry(String name, String value) {
        return new Entry(name, value.getBytes(StandardCharsets.UTF_8));
    }

    private static Entry entry(String name, byte[] value) { return new Entry(name, value); }

    private static byte[] zip(Entry... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (Entry entry : entries) {
                ZipEntry item = new ZipEntry(entry.name);
                item.setTime(0L);
                zip.putNextEntry(item);
                zip.write(entry.data);
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static Path newCase(String name) throws IOException {
        Path path = root.resolve("cases").resolve(name);
        if (Files.exists(path)) {
            try (java.util.stream.Stream<Path> walk = Files.walk(path)) {
                for (Path item : (Iterable<Path>) walk.sorted(java.util.Comparator.reverseOrder())::iterator) {
                    Files.delete(item);
                }
            }
        }
        return Files.createDirectories(path);
    }

    private static String repeat(String value, int count) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) out.append(value);
        return out.toString();
    }

    private static String abbreviate(String value) {
        if (value == null) return "null";
        return value.length() > 80 ? value.substring(0, 80) + "…" : value;
    }

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
                message + ": expected <" + expected + "> but was <" + actual + ">");
    }

    private static void expect(Class<? extends Throwable> type, Action action, String message) {
        try {
            action.run();
        } catch (Throwable error) {
            check(type.isInstance(error), message + ": wrong exception " + error);
            return;
        }
        throw new AssertionError(message + ": no exception");
    }

    private static void finish(String name) {
        cases++;
        System.out.println("  PASS " + name);
    }

    static Map<String, String> map(String... pairs) {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) values.put(pairs[i], pairs[i + 1]);
        return values;
    }
}
