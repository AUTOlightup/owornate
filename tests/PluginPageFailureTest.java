package dev.codex.watchworkshop;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.Deque;

/** Production {@link PluginPageErrorTracker} with a deterministic UI queue; no Android/WebView engine. */
final class PluginPageFailureTest {
    private static int checks, cases;
    private static PluginManifest fixture;

    public static void main(String[] args) throws Exception {
        fixture = PluginManifest.parse(new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8));
        interceptedResource();
        loadCallbacks();
        mainDocument();
        consoleErrors();
        optionalIcon();
        firstError();
        documentChange();
        replacedView();
        normalLoad();
        System.out.println("PluginPageFailureTest: OK (" + cases + " cases, " + checks + " checks)");
    }

    private static void interceptedResource() {
        Ui ui = new Ui();
        int status = ui.intercept(ui.web, origin() + "/app.js", false, 404);
        check(status == 404 && ui.tracker.pageError().isEmpty(), "IO callback does not mutate UI");
        ui.drain();
        check(ui.tracker.pageError().contains("/app.js") && ui.tracker.pageError().contains("HTTP 404"),
                "intercepted missing script is reported");
        check(ui.web != null && ui.renders == 1 && ui.closed == 0, "error keeps document and operation channel");
        cases++;
    }

    private static void loadCallbacks() {
        Ui css = new Ui();
        css.tracker.resourceFailed(css.web, css.tracker.generation(), origin() + "/style.css", false, "unreadable");
        check(css.tracker.pageError().contains("/style.css") && css.tracker.pageError().contains("unreadable"),
                "CSS load error is readable");
        Ui bridge = new Ui();
        bridge.tracker.resourceFailed(bridge.web, bridge.tracker.generation(), origin() + "/__owo/bridge.js",
                false, "HTTP 500");
        check(bridge.tracker.pageError().contains("/__owo/bridge.js") && bridge.web != null,
                "bridge HTTP failure leaves native navigation available");
        cases++;
    }

    private static void mainDocument() {
        Ui ui = new Ui();
        ui.intercept(ui.web, origin() + "/index.html", true, 404);
        ui.drain();
        check(ui.fatal.contains("HTTP 404") && ui.web == null, "main document keeps native failure path");
        cases++;
    }

    private static void consoleErrors() {
        for (String message : new String[] {"Uncaught SyntaxError: bad token", "Uncaught (in promise) Error: failed"}) {
            Ui ui = new Ui();
            boolean handled = ui.tracker.onConsoleError(ui.web, true, message, origin() + "/app.js", 17);
            check(handled && ui.tracker.pageError().contains(message) && ui.tracker.pageError().contains("app.js:17"),
                    "script diagnostic contains original error and source");
            check(ui.web != null && ui.closed == 0, "script error does not reload or close pending operations");
        }
        Ui warning = new Ui();
        check(!warning.tracker.onConsoleError(warning.web, false, "warning", "", 0),
                "console warning is not promoted to failure");
        check(warning.tracker.pageError().isEmpty(), "warning leaves native header unchanged");
        cases++;
    }

    private static void optionalIcon() {
        Ui ui = new Ui();
        String icon = origin() + "/__owo/icon/com.example.removed.png";
        ui.intercept(ui.web, icon, false, 404);
        ui.drain();
        ui.tracker.resourceFailed(ui.web, ui.tracker.generation(), icon, false, "HTTP 404");
        ui.tracker.onConsoleError(ui.web, true, "Failed to load resource", icon, 0);
        check(ui.tracker.pageError().isEmpty(), "missing application icon is not a page failure");
        cases++;
    }

    private static void firstError() {
        Ui ui = new Ui();
        ui.tracker.resourceFailed(ui.web, ui.tracker.generation(), origin() + "/app.js", false, "first");
        String first = ui.tracker.pageError();
        ui.tracker.onConsoleError(ui.web, true, "later consequence", origin() + "/app.js", 1);
        check(ui.tracker.pageError().equals(first) && ui.renders == 1, "first actionable diagnostic is retained");
        cases++;
    }

    private static void documentChange() {
        Ui ui = new Ui();
        ui.intercept(ui.web, origin() + "/old.js", false, 404);
        ui.tracker.onPageStarted(ui.web);
        ui.drain();
        check(ui.tracker.pageError().isEmpty(), "queued error from old document cannot overwrite new page");
        ui.tracker.resourceFailed(ui.web, ui.tracker.generation(), origin() + "/new.js", false, "new");
        check(ui.tracker.pageError().contains("/new.js"), "new document can report its own failure");
        ui.tracker.onPageStarted(ui.web);
        check(ui.tracker.pageError().isEmpty(), "explicit navigation clears previous document diagnostic");
        cases++;
    }

    private static void replacedView() {
        Ui ui = new Ui();
        Object old = ui.web;
        ui.intercept(old, origin() + "/app.js", false, 500);
        ui.web = new Object();
        ui.drain();
        ui.tracker.onConsoleError(old, true, "old console", origin() + "/app.js", 1);
        check(ui.tracker.pageError().isEmpty(), "old WebView callbacks cannot overwrite replacement");
        ui.destroyed = true;
        ui.tracker.resourceFailed(ui.web, ui.tracker.generation(), origin() + "/app.js", false, "late");
        check(ui.tracker.pageError().isEmpty(), "destroyed Activity ignores errors");
        cases++;
    }

    private static void normalLoad() {
        Ui ui = new Ui();
        ui.intercept(ui.web, origin() + "/app.js", false, 200);
        ui.drain();
        ui.tracker.onPageFinished(ui.web);
        check(ui.tracker.pageError().isEmpty() && ui.opened == 1, "successful page still opens its bridge");
        ui.tracker.onPageFinished(ui.web);
        check(ui.opened == 1, "no duplicate port setup");
        cases++;
    }

    private static String origin() { return PluginPageRoutes.origin(fixture.id); }
    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        checks++;
    }

    private static final class Ui implements PluginPageErrorTracker.Host {
        Object web = new Object();
        String fatal = "";
        int renders, closed, opened;
        boolean destroyed;
        final Deque<Runnable> queue = new ArrayDeque<>();
        final PluginPageErrorTracker tracker = new PluginPageErrorTracker(this);

        Ui() {
            tracker.setPlugin(fixture.id, fixture.pageEntry);
            tracker.onPageStarted(web);
            renders = closed = 0;
        }

        int intercept(Object view, String url, boolean main, int status) {
            int gen = tracker.generation();
            if (status >= 400) {
                queue.addLast(() -> tracker.resourceFailed(view, gen, url, main, "HTTP " + status));
            }
            return status;
        }

        void drain() { while (!queue.isEmpty()) queue.removeFirst().run(); }
        @Override public boolean isCurrentView(Object view) { return view == web; }
        @Override public boolean isDestroyed() { return destroyed; }
        @Override public void onRenderHeader() { renders++; }
        @Override public void onShowFailure(String message) { fatal = message; tracker.resetForFailure(); web = null; }
        @Override public void onClosePort() { closed++; }
        @Override public void onOpenPort() { opened++; }
    }
}
