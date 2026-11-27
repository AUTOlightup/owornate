package dev.codex.watchworkshop;

import java.net.URI;

/** Pure-Java document generation, error, and port lifecycle tracker for {@link PluginPageActivity}. */
final class PluginPageErrorTracker {
    interface Host {
        boolean isCurrentView(Object view);
        boolean isDestroyed();
        void onRenderHeader();
        void onShowFailure(String message);
        void onClosePort();
        void onOpenPort();
    }

    private final Host host;
    private String id = "";
    private String pageEntry = "";
    private int documentGeneration;
    private boolean portWanted;
    private String pageError = "";

    PluginPageErrorTracker(Host host) {
        this.host = host;
    }

    void setPlugin(String id, String pageEntry) {
        this.id = id == null ? "" : id;
        this.pageEntry = pageEntry == null ? "" : pageEntry;
    }

    int generation() {
        return documentGeneration;
    }

    String pageError() {
        return pageError;
    }

    void resetForFailure() {
        portWanted = false;
    }

    boolean allowNavigation(String url) {
        return !pageEntry.isEmpty() && PluginPageRoutes.route(id, pageEntry, url).document();
    }

    void onPageStarted(Object view) {
        if (!host.isCurrentView(view)) return;
        documentGeneration++;
        pageError = "";
        host.onRenderHeader();
        host.onClosePort();
        portWanted = true;
    }

    void onPageFinished(Object view) {
        if (portWanted && host.isCurrentView(view)) {
            portWanted = false;
            host.onOpenPort();
        }
    }

    void reportPageProblem(Object view, int generation, String problem) {
        if (host.isDestroyed() || !host.isCurrentView(view)
                || generation != documentGeneration || !pageError.isEmpty()) {
            return;
        }
        pageError = problem;
        host.onRenderHeader();
    }

    void resourceFailed(Object view, int generation, String url, boolean mainFrame, String detail) {
        if (host.isDestroyed() || !host.isCurrentView(view) || generation != documentGeneration) {
            return;
        }
        if (mainFrame) {
            host.onShowFailure("页面加载失败：" + detail);
            return;
        }
        if (pageEntry.isEmpty()) return;
        PluginPageRoutes.Route route = PluginPageRoutes.route(id, pageEntry, url);
        // A removed application's icon may disappear independently of the page itself.
        if (route.kind == PluginPageRoutes.Kind.FILE
                || route.kind == PluginPageRoutes.Kind.BRIDGE
                || route.kind == PluginPageRoutes.Kind.BASE_CSS) {
            reportPageProblem(view, generation, "资源加载失败：" + urlPath(url) + "（" + detail + "）");
        }
    }

    boolean onConsoleError(Object view, boolean isError, String message, String sourceId,
            int lineNumber) {
        if (!isError) return false;
        if (!pageEntry.isEmpty() && PluginPageRoutes.route(id, pageEntry, sourceId).kind
                == PluginPageRoutes.Kind.ICON) {
            return false;
        }
        String file = lastSegment(sourceId);
        String location = file == null ? "" : "（" + file + ":" + lineNumber + "）";
        reportPageProblem(view, documentGeneration, "脚本错误：" + message + location);
        return true;
    }

    private static String urlPath(String url) {
        if (url == null) return "";
        try {
            String path = URI.create(url).getPath();
            return path == null ? "" : path;
        } catch (IllegalArgumentException ignored) {
            return url;
        }
    }

    private static String lastSegment(String sourceId) {
        if (sourceId == null) return null;
        String path = urlPath(sourceId);
        if (path.isEmpty()) return null;
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
