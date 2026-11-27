package dev.codex.watchworkshop;

import android.content.Context;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Production {@link PluginImportState} with a real repository and a deterministic UI queue. */
final class PluginImportFailureTest {
    private static final String ID = "dev.example.import-failure";
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args[0]);
        Files.createDirectories(root);
        consumedCandidate(root.resolve("consumed"));
        rejectedCandidate(root.resolve("rejected"));
        unreadableCandidate(root.resolve("unreadable"));
        resumedFailure(root.resolve("resumed"));
        pendingFailure(root.resolve("pending"));
        System.out.println("PluginImportFailureTest: 5 cases, " + checks + " checks passed");
    }

    private static void consumedCandidate(Path root) throws Exception {
        PluginRepository repository = installed(root);
        repository.stageAppConfig(ID, "{\"keep\":true}");
        repository.commitAppConfig(ID);
        PluginRepository.Pending candidate = stage(repository, 2);
        IOException failure = new IOException("candidate state differs");
        try {
            repository.upgrade(candidate, manifest -> { throw failure; });
            throw new AssertionError("upgrade should fail");
        } catch (IOException observed) {
            check(observed == failure, "original failure propagated");
        }
        check(repository.load(ID).versionCode == 1, "old package restored");
        check(repository.pending(candidate.token) == null, "failed transaction consumed candidate");
        Ui stale = new Ui(repository, candidate);
        stale.render();
        check(stale.previewError.contains("待审核插件不存在"), "stale preview reproduces the reported secondary error");

        Ui ui = new Ui(repository, candidate);
        ui.failedImport(candidate, failure);
        check(ui.busy && ui.renders == 0, "no stale preflight while background read is queued");
        ui.drain();
        check(!ui.busy && ui.pending == null && ui.pendingToken.isEmpty(), "consumed preview and saved token cleared");
        check(ui.importError.equals(failure.getMessage()), "real failure remains visible");
        check(ui.previewError.isEmpty(), "no missing-pending preflight replaces the real failure");
        check(!ui.notice.isEmpty(), "user can select a fresh package");
        check(ui.renders == 1, "failure renders once after reconciliation");
        check(repository.appConfig(ID).equals("{\"keep\":true}"), "configuration unchanged");
        check(repository.load(ID).versionCode == 1, "UI reconciliation never retries upgrade");
        check(repository.upgradeFrom(stage(repository, 3)).versionCode == 1, "a new review can start normally");
    }

    private static void rejectedCandidate(Path root) throws Exception {
        PluginRepository repository = installed(root);
        PluginRepository.Pending candidate = stage(repository, 1);
        Exception failure;
        try {
            repository.upgradeFrom(candidate);
            throw new AssertionError("same version should be rejected");
        } catch (IllegalStateException observed) { failure = observed; }
        Ui ui = new Ui(repository, candidate);
        ui.failedImport(candidate, failure);
        ui.drain();
        check(ui.pending != null && ui.pendingToken.equals(candidate.token), "preflight rejection keeps valid review");
        check(ui.importError.equals(failure.getMessage()), "preflight failure retained");
        check(!ui.previewError.isEmpty(), "preview problem precomputed off UI thread");
        check(ui.notice.isEmpty(), "valid review does not ask for another file");
        check(repository.pending(candidate.token) != null, "valid staged bytes not deleted");
        check(repository.load(ID).versionCode == 1, "installed package not changed");
    }

    private static void unreadableCandidate(Path root) throws Exception {
        PluginRepository repository = installed(root);
        PluginRepository.Pending candidate = stage(repository, 2);
        Path script = root.resolve("pending").resolve(candidate.token).resolve("control.sh");
        Files.delete(script);
        Ui ui = new Ui(repository, candidate);
        IOException failure = new IOException("original import failure");
        ui.failedImport(candidate, failure);
        ui.drain();
        check(ui.pending == null && ui.pendingToken.isEmpty() && !ui.busy, "unreadable preview cleared");
        check(ui.importError.startsWith(failure.getMessage() + "\n"), "secondary read error cannot hide original failure");
        check(repository.load(ID).versionCode == 1, "read failure leaves installed package unchanged");
    }

    private static void resumedFailure(Path root) throws Exception {
        PluginRepository repository = installed(root);
        Ui ui = new Ui(repository, null);
        ui.context.getSharedPreferences("plugin_import", 0).edit()
                .putString("id", ID).putString("token", "old-token").putString("error", "Hook initialization failed").commit();
        ui.load(); ui.drain();
        check(ui.importError.equals("Hook initialization failed"), "resume reads the stored import result");
        check(ui.redirects == 0 && ui.finishes == 0, "import error prevents automatic redirect to page");
        check(ui.statusReads == 1 && ui.error.isEmpty(), "normal status refresh does not erase import error");
        ui.load(); ui.drain();
        check(ui.importError.equals("Hook initialization failed") && ui.statusReads == 2, "repeated resume is read-only");
        Ui recreated = new Ui(repository, null);
        recreated.context = ui.context;
        recreated.load(); recreated.drain();
        check(recreated.importError.equals(ui.importError) && recreated.redirects == 0, "new Activity recovers outcome without old instance state");
        recreated.selected = ""; recreated.load(); recreated.drain();
        check(recreated.importError.equals(ui.importError), "plugin list can also show the failure");
        ui.context.getSharedPreferences("plugin_import", 0).edit().clear().commit();
        Ui fresh = new Ui(repository, null); fresh.context = ui.context;
        fresh.load(); fresh.drain();
        check(fresh.redirects == 1 && fresh.finishes == 1, "normal entry still opens custom page when there is no failed import");
        check(repository.load(ID).versionCode == 1, "resume never retries the import");
    }

    private static void pendingFailure(Path root) throws Exception {
        PluginRepository repository = installed(root);
        PluginRepository.Pending candidate = stage(repository, 1);
        Ui ui = new Ui(repository, candidate);
        ui.context.getSharedPreferences("plugin_import", 0).edit()
                .putString("id", ID).putString("token", candidate.token).putString("error", "preflight rejected").commit();
        ui.load(); ui.drain();
        check(ui.pending != null && ui.importError.equals("preflight rejected"), "same valid review retains preflight error after resume");
        PluginRepository.Pending next = stage(repository, 2);
        ui.pendingToken = next.token; ui.load(); ui.drain();
        check(ui.pending != null && ui.importError.isEmpty() && ui.previewError.isEmpty(), "new review hides the previous attempt's error");
    }

    private static PluginRepository installed(Path root) throws Exception {
        PluginRepository repository = new PluginRepository(root.toFile());
        repository.install(stage(repository, 1));
        return repository;
    }

    private static PluginRepository.Pending stage(PluginRepository repository, int version) throws Exception {
        String manifest = "{\"schemaVersion\":1,\"runtime\":\"app-v1\",\"permissions\":[\"root\"],"
                + "\"device\":{\"model\":\"OW20W1\",\"firmware\":\"OW20W1_11_A.92\",\"sdk\":27,\"abi\":\"armeabi-v7a\"},"
                + "\"id\":\"" + ID + "\",\"name\":\"test\",\"description\":\"test\","
                + "\"versionName\":\"" + version + "\",\"versionCode\":" + version + ","
                + "\"settings\":[],\"operations\":[],\"page\":{\"entry\":\"index.html\"}}";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (String name : Arrays.asList("plugin.json", "control.sh", "page/index.html")) {
                zip.putNextEntry(new ZipEntry(name));
                String body = name.equals("plugin.json") ? manifest
                        : name.equals("control.sh") ? "#!/system/bin/sh\necho status\n" : "<p>page</p>";
                zip.write(body.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return repository.stage(new ByteArrayInputStream(bytes.toByteArray()));
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        checks++;
    }

    private static final class Ui {
        final PluginRepository repository;
        PluginRepository.Pending pending;
        String selected = ID, pendingToken, error = "", importError = "", notice = "", previewError = "";
        PluginManifest manifest;
        List<PluginManifest> plugins;
        Map<String, String> config;
        Context context;
        boolean managementOnly, confirmed, configurationLoaded;
        int redirects, finishes, statusReads;
        boolean busy = true;
        int renders;
        final Deque<Runnable> queue = new ArrayDeque<>();

        Ui(PluginRepository repository, PluginRepository.Pending pending) {
            this.repository = repository;
            this.pending = pending;
            pendingToken = pending == null ? "" : pending.token;
            context = new Context(repository.dataDir(ID));
        }

        interface Work<T> { T run() throws Exception; }
        interface Done<T> { void finished(T value, Exception failure); }

        <T> void inBackground(Work<T> work, Done<T> done) {
            queue.add(() -> {
                T value = null;
                Exception failure = null;
                try { value = work.run(); } catch (Exception e) { failure = e; }
                done.finished(value, failure);
            });
        }

        void drain() { while (!queue.isEmpty()) queue.remove().run(); }

        void render() {
            renders++;
            if (pending != null && previewError.isEmpty()) {
                // Only inspect if render was called directly without background load/reconcile (stale case).
                previewError = PluginImportState.inspectPending(repository, pending).upgradeProblem;
            }
        }

        void failedImport(PluginRepository.Pending accepted, Exception failure) {
            inBackground(() -> PluginImportState.reconcileFailure(repository, accepted, failure), (outcome, problem) -> {
                busy = false;
                if (problem != null) {
                    pending = null;
                    previewError = "";
                    pendingToken = "";
                    error = "";
                    importError = PluginImportState.message(failure) + "\n" + PluginImportState.message(problem);
                    notice = "请重新选择插件包后重试。";
                } else {
                    pending = outcome.remaining;
                    previewError = outcome.preview.upgradeProblem;
                    pendingToken = outcome.pendingToken;
                    error = "";
                    importError = outcome.importError;
                    notice = outcome.notice;
                }
                render();
            });
        }

        void load() {
            busy = true;
            configurationLoaded = false;
            renders++;
            inBackground(() -> {
                String storedImportError = ExternalPlugins.importFailure(context, selected, pendingToken);
                return PluginImportState.load(repository, selected, pendingToken, storedImportError);
            }, (result, problem) -> {
                busy = false;
                if (problem != null) {
                    error = PluginImportState.message(problem);
                    confirmed = false;
                    render();
                    return;
                }
                plugins = result.plugins;
                pending = result.pending;
                previewError = result.preview.upgradeProblem;
                if (pending == null) pendingToken = "";
                manifest = result.manifest;
                importError = result.importError;
                if (PluginImportState.shouldRedirect(manifest != null && manifest.app(), managementOnly, pending, importError)) {
                    redirects++;
                    finishes++;
                    return;
                }
                if (manifest != null) { config = result.config; configurationLoaded = true; }
                error = result.pendingError;
                render();
                if (manifest != null && pending == null) {
                    statusReads++; error = ""; notice = "";
                }
            });
        }
    }
}
