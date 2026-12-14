package dev.codex.watchworkshop;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.WebChromeClient;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;
import dev.codex.watchworkshop.ModuleManagement.Action;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * app-v1 页面宿主：管理器负责返回、名称、总开关和管理入口，内容区是插件包内的离线网页。
 * 不加载插件提供的 Activity、DEX 或原生界面；网页只能经 {@link PluginBridgeProtocol} 调用
 * 固定能力和本插件声明的操作。网页失败时原生返回、重试和管理入口仍然可用。
 */
public final class PluginPageActivity extends WatchActivity implements ModuleManagement {
    /** Page reads that need no root; root work stays on DeviceQueues.GENERAL. */
    private static final ExecutorService READS = Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicBoolean SERVICE_WORKERS_BLOCKED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile byte[] bridgeAsset;
    private static volatile byte[] baseCssAsset;
    private static final String TAG = "OWPluginPage";
    private static final int ICON_PX = 96;

    private PluginRepository repository;
    private PluginManifest manifest;
    private String id = "";
    private LinearLayout headerBox;
    private WorkshopUi headerUi;
    private FrameLayout content;
    private View fallback;
    private WebView web;
    private WebMessagePort port;
    private int portGeneration;
    private final PluginPageErrorTracker pageTracker = new PluginPageErrorTracker(new PluginPageErrorTracker.Host() {
        @Override public boolean isCurrentView(Object view) { return view == web; }
        @Override public boolean isDestroyed() { return destroyed(); }
        @Override public void onRenderHeader() { renderHeader(); }
        @Override public void onShowFailure(String message) { showFailure(message); }
        @Override public void onClosePort() { closePort(); }
        @Override public void onOpenPort() { openPort(); }
    });
    private boolean busy, confirmed, loaded;
    private Boolean enabled;
    private String readError = "", operationError = "", pageError = "";
    private final Map<String, byte[]> icons = new LinkedHashMap<String, byte[]>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) { return size() > 48; }
    };

    static Intent intent(Context context, String id) {
        return new Intent(context, PluginPageActivity.class).putExtra("pluginId", id);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        repository = ExternalPlugins.repository(this);
        String requested = getIntent().getStringExtra("pluginId");
        id = requested != null && PluginManifest.isSafeId(requested) ? requested : "";

        // Replace the scrolling page with header + web content; the base scroll becomes the fallback.
        fallback = (View) body.getParent();
        ((ViewGroup) fallback.getParent()).removeView(fallback);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(WorkshopUi.BG);
        headerBox = new LinearLayout(this);
        headerBox.setOrientation(LinearLayout.VERTICAL);
        headerBox.setPadding(dp(4), dp(4), dp(4), dp(2));
        headerUi = new WorkshopUi(this, headerBox);
        content = new FrameLayout(this);
        content.addView(fallback, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fallback.setVisibility(View.GONE);
        root.addView(headerBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        renderHeader();
        if (id.isEmpty()) {
            showFailure("插件标识无效");
            return;
        }
        inBackground(READS, () -> repository.load(id), (result, problem) -> {
            if (problem != null || result == null) {
                showFailure(problem == null ? "插件已移除" : message(problem));
                return;
            }
            if (!result.app()) {
                startActivity(PluginActivity.settingsIntent(this, result));
                finish();
                return;
            }
            manifest = result;
            pageTracker.setPlugin(id, manifest.pageEntry);
            renderHeader();
            createWebView();
            run("status");
        });
    }

    @Override protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
        // The management page may have removed, upgraded or changed the plugin meanwhile.
        if (loaded && manifest != null && !busy) {
            int shown = manifest.versionCode;
            inBackground(READS, () -> repository.load(id), (current, problem) -> {
                if (problem == null && current == null) { finish(); return; }
                if (problem == null && current.versionCode != shown) { recreate(); return; }
                run("status");
            });
        }
        loaded = true;
    }

    @Override protected void onPause() {
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        closePort();
        destroyWebView();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (web != null && web.getVisibility() == View.VISIBLE && web.canGoBack()) {
            web.goBack();
            return;
        }
        finish();
    }

    // ------------------------------------------------------------------
    // 公共外框与生命周期
    // ------------------------------------------------------------------

    private void renderHeader() {
        headerBox.removeAllViews();
        State state = managementState();
        Action action = state.toggleAction();
        headerUi.pageHeader(moduleTitle(), this::onBackPressed, this::openManagement,
                state.enabled, state.can(action), () -> request(action));
        String problem = !operationError.isEmpty() ? "操作失败：" + operationError
                : !readError.isEmpty() ? "读取失败：" + readError : "";
        if (!problem.isEmpty()) headerUi.note(problem, "warning");
        String currentPageError = pageTracker.pageError();
        if (!currentPageError.isEmpty() && web != null) {
            headerUi.note("页面异常：" + currentPageError, "warning");
            headerUi.button("重载", false, this::recreate);
        }
    }

    private void openManagement() {
        if (manifest != null) startActivity(PluginActivity.managementIntent(this, id));
    }

    @Override public String moduleTitle() { return manifest == null ? "插件" : manifest.name; }

    @Override public State managementState() {
        EnumSet<Action> actions = EnumSet.of(Action.REFRESH);
        if (manifest != null) actions.addAll(EnumSet.of(Action.ENABLE, Action.DISABLE));
        String status = !confirmed ? "未同步" : Boolean.TRUE.equals(enabled) ? "已启用" : "已停用";
        return new State(manifest != null, enabled, confirmed, busy, status, readError,
                operationError, "", "", actions);
    }

    @Override public String uninstallMessage() { return ""; }

    @Override public void executeManagement(Action action) {
        if (action == Action.ENABLE) run("enable");
        else if (action == Action.DISABLE) run("disable");
        else if (action == Action.REFRESH) run("status");
    }

    private void run(String action) {
        if (busy || manifest == null) return;
        busy = true;
        operationError = "";
        if (action.equals("status")) readError = "";
        renderHeader();
        publishStatus();
        Context app = getApplicationContext();
        ExecutorService queue = action.equals("status") ? DeviceQueues.PLUGIN_PAGE : DeviceQueues.GENERAL;
        inBackground(queue, () -> ExternalPlugins.run(app, id, action, null), (state, problem) -> {
            busy = false;
            confirmed = problem == null;
            enabled = problem == null ? state : null;
            if (problem != null) {
                if (action.equals("status")) readError = message(problem);
                else operationError = message(problem);
            } else if (!action.equals("status")) {
                Toast.makeText(this, state ? "已启用" : "已停用", Toast.LENGTH_SHORT).show();
            }
            renderHeader();
            publishStatus();
        });
    }

    private String statusJson() {
        String error = !operationError.isEmpty() ? operationError : readError;
        return PluginBridgeProtocol.status(confirmed ? enabled : null, confirmed, busy, error);
    }

    private void publishStatus() {
        post(portGeneration, PluginBridgeProtocol.event("status", statusJson()));
    }

    // ------------------------------------------------------------------
    // WebView
    // ------------------------------------------------------------------

    private void createWebView() {
        web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setGeolocationEnabled(false);
        settings.setSaveFormData(false);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setSafeBrowsingEnabled(false);
        settings.setUseWideViewPort(false);
        settings.setLoadWithOverviewMode(false);
        settings.setSupportZoom(false);
        settings.setTextZoom(Math.round(getResources().getConfiguration().fontScale * 100));
        web.setBackgroundColor(WorkshopUi.BG);
        web.setVerticalScrollBarEnabled(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setWebViewClient(new PageClient());
        web.setWebChromeClient(new PageConsole(web));
        blockServiceWorkers();
        content.addView(web, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        web.loadUrl(PluginPageRoutes.entryUrl(manifest));
    }

    /** CSP already forbids workers; this also keeps any service worker off the network. */
    private static void blockServiceWorkers() {
        if (!SERVICE_WORKERS_BLOCKED.compareAndSet(false, true)) return;
        ServiceWorkerController controller = ServiceWorkerController.getInstance();
        controller.getServiceWorkerWebSettings().setBlockNetworkLoads(true);
        controller.getServiceWorkerWebSettings().setAllowContentAccess(false);
        controller.getServiceWorkerWebSettings().setAllowFileAccess(false);
        controller.setServiceWorkerClient(new ServiceWorkerClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
                return plain(403, "Forbidden");
            }
        });
    }

    private void destroyWebView() {
        if (web == null) return;
        WebView old = web;
        web = null;
        ViewGroup parent = (ViewGroup) old.getParent();
        if (parent != null) parent.removeView(old);
        old.stopLoading();
        old.destroy();
    }

    private void showFailure(String message) {
        pageError = message;
        pageTracker.resetForFailure();
        closePort();
        destroyWebView();
        fallback.setVisibility(View.VISIBLE);
        rebuild("page-failure", () -> {
            ui.note("加载失败：" + pageError, "warning");
            if (manifest != null) {
                ui.button("重试", true, () -> recreate());
                ui.button("管理", false, this::openManagement);
            }
            ui.button("返回", false, this::finish);
        });
    }

    private final class PageConsole extends WebChromeClient {
        private final WebView owner;

        PageConsole(WebView owner) { this.owner = owner; }

        @Override public boolean onConsoleMessage(ConsoleMessage message) {
            return pageTracker.onConsoleError(
                    owner,
                    message.messageLevel() == ConsoleMessage.MessageLevel.ERROR,
                    message.message(),
                    message.sourceId(),
                    message.lineNumber());
        }
    }

    private final class PageClient extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            // Only this plugin's own pages may become the document; everything else stays out.
            return !pageTracker.allowNavigation(request.getUrl().toString());
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            int generation = pageTracker.generation();
            WebResourceResponse response = serve(request);
            // Intercepted local 404/500 responses need not trigger WebView's network-error callbacks.
            if (response.getStatusCode() >= 400) {
                String url = request.getUrl().toString();
                boolean main = request.isForMainFrame();
                int status = response.getStatusCode();
                onUi(() -> pageTracker.resourceFailed(view, generation, url, main, "HTTP " + status));
            }
            return response;
        }

        @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            pageTracker.onPageStarted(view);
        }

        @Override public void onPageFinished(WebView view, String url) {
            pageTracker.onPageFinished(view);
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            pageTracker.resourceFailed(view, pageTracker.generation(), request.getUrl().toString(),
                    request.isForMainFrame(), String.valueOf(error.getDescription()));
        }

        @Override public void onReceivedHttpError(WebView view, WebResourceRequest request,
                WebResourceResponse response) {
            pageTracker.resourceFailed(view, pageTracker.generation(), request.getUrl().toString(),
                    request.isForMainFrame(), "HTTP " + response.getStatusCode());
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == web) {
                web = null;
                ViewGroup parent = (ViewGroup) view.getParent();
                if (parent != null) parent.removeView(view);
                view.destroy();
                onUi(() -> showFailure("页面进程退出"));
            }
            return true;
        }
    }

    /** Runs on the WebView IO thread. */
    private WebResourceResponse serve(WebResourceRequest request) {
        PluginManifest current = manifest;
        if (current == null) return plain(503, "Unavailable");
        if (!"GET".equalsIgnoreCase(request.getMethod())) return plain(405, "Method Not Allowed");
        PluginPageRoutes.Route route = PluginPageRoutes.route(id, current.pageEntry, request.getUrl().toString());
        try {
            switch (route.kind) {
                case FILE: {
                    File file = repository.pageFile(id, route.value);
                    if (file == null) return plain(404, "Not Found");
                    return response(route.value, new FileInputStream(file));
                }
                case BRIDGE: return response("bridge.js", new ByteArrayInputStream(cachedAsset("plugin-page/bridge.js", true)));
                case BASE_CSS: return response("base.css", new ByteArrayInputStream(cachedAsset("plugin-page/base.css", false)));
                case ICON: {
                    byte[] png = icon(route.value);
                    return png == null ? plain(404, "Not Found")
                            : response("icon.png", new ByteArrayInputStream(png));
                }
                default: return plain(403, "Forbidden");
            }
        } catch (IOException | RuntimeException problem) {
            Log.w(TAG, "Page request failed: " + route.kind, problem);
            return plain(500, "Unavailable");
        }
    }

    private byte[] cachedAsset(String path, boolean isBridge) throws IOException {
        byte[] cached = isBridge ? bridgeAsset : baseCssAsset;
        if (cached != null) return cached;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try (InputStream in = getAssets().open(path)) {
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        }
        byte[] bytes = out.toByteArray();
        if (isBridge) bridgeAsset = bytes;
        else baseCssAsset = bytes;
        return bytes;
    }

    private static WebResourceResponse response(String path, InputStream data) {
        String mime = PluginPageRoutes.mimeType(path);
        String encoding = PluginManifest.pageText(path) ? "utf-8" : null;
        return new WebResourceResponse(mime, encoding, 200, "OK", PluginPageRoutes.headers(), data);
    }

    private static WebResourceResponse plain(int status, String reason) {
        return new WebResourceResponse("text/plain", "utf-8", status, reason, PluginPageRoutes.headers(),
                new ByteArrayInputStream(new byte[0]));
    }

    private byte[] icon(String packageName) {
        synchronized (icons) {
            byte[] cached = icons.get(packageName);
            if (cached != null) return cached;
        }
        Drawable drawable;
        try {
            drawable = getPackageManager().getApplicationIcon(packageName);
        } catch (PackageManager.NameNotFoundException missing) {
            return null;
        }
        Bitmap bitmap = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        drawable.setBounds(0, 0, ICON_PX, ICON_PX);
        drawable.draw(canvas);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        bitmap.recycle();
        byte[] png = out.toByteArray();
        synchronized (icons) { icons.put(packageName, png); }
        return png;
    }

    // ------------------------------------------------------------------
    // 桥接：一个 MessagePort 只交给本插件源的主框架
    // ------------------------------------------------------------------

    private void openPort() {
        if (web == null || manifest == null) return;
        closePort();
        WebMessagePort[] channel = web.createWebMessageChannel();
        port = channel[0];
        final int generation = ++portGeneration;
        port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
            @Override public void onMessage(WebMessagePort source, WebMessage message) {
                handle(generation, message.getData());
            }
        }, new Handler(Looper.getMainLooper()));
        web.postWebMessage(new WebMessage(PluginBridgeProtocol.HANDSHAKE, new WebMessagePort[] {channel[1]}),
                Uri.parse(PluginPageRoutes.origin(id)));
    }

    /** A replaced or closed port invalidates every pending reply; nothing is re-run. */
    private void closePort() {
        portGeneration++;
        if (port != null) {
            try { port.close(); } catch (RuntimeException ignored) { }
            port = null;
        }
    }

    private void post(int generation, String message) {
        if (generation != portGeneration || port == null || destroyed()) return;
        try {
            port.postMessage(new WebMessage(message));
        } catch (RuntimeException closed) {
            Log.w(TAG, "Page channel closed", closed);
        }
    }

    private void handle(int generation, String data) {
        if (generation != portGeneration || manifest == null) return;
        final PluginBridgeProtocol.Request request;
        try {
            request = PluginBridgeProtocol.parse(data, manifest);
        } catch (PluginBridgeProtocol.BadRequest bad) {
            if (bad.id >= 0) post(generation, PluginBridgeProtocol.error(bad.id, bad.getMessage()));
            return;
        }
        Context app = getApplicationContext();
        switch (request.method) {
            case INFO:
                post(generation, PluginBridgeProtocol.reply(request.id, PluginBridgeProtocol.info(manifest)));
                return;
            case STATUS:
                post(generation, PluginBridgeProtocol.reply(request.id, statusJson()));
                return;
            case OPEN_MANAGEMENT:
                openManagement();
                post(generation, PluginBridgeProtocol.reply(request.id, "{}"));
                return;
            case CONFIG_GET:
                answer(generation, request.id, READS, () -> repository.appConfig(id));
                return;
            case APPS:
                answer(generation, request.id, READS, this::apps);
                return;
            case CONFIG_SAVE:
                answer(generation, request.id, DeviceQueues.PLUGIN_PAGE,
                        () -> ExternalPlugins.configure(app, id, request.config));
                return;
            case INVOKE:
                answer(generation, request.id, DeviceQueues.PLUGIN_PAGE,
                        () -> ExternalPlugins.operate(app, id, request.operation));
                return;
            default:
                post(generation, PluginBridgeProtocol.error(request.id, "不支持的页面接口"));
        }
    }

    private void answer(int generation, int requestId, ExecutorService queue, Work<String> work) {
        inBackground(queue, work, (result, problem) -> post(generation, problem == null
                ? PluginBridgeProtocol.reply(requestId, result)
                : PluginBridgeProtocol.error(requestId, message(problem))));
    }

    /** Apps with a launcher entry, including system apps, one row per package. */
    private String apps() {
        PackageManager pm = getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        LinkedHashMap<String, PluginBridgeProtocol.App> found = new LinkedHashMap<>();
        for (ResolveInfo info : pm.queryIntentActivities(launcher, 0)) {
            if (info.activityInfo == null) continue;
            ApplicationInfo application = info.activityInfo.applicationInfo;
            String packageName = info.activityInfo.packageName;
            if (application == null || found.containsKey(packageName)) continue;
            CharSequence label = pm.getApplicationLabel(application);
            found.put(packageName, new PluginBridgeProtocol.App(packageName,
                    label == null ? packageName : label.toString(),
                    (application.flags & ApplicationInfo.FLAG_SYSTEM) != 0));
        }
        List<PluginBridgeProtocol.App> apps = new ArrayList<>(found.values());
        Collator collator = Collator.getInstance(Locale.CHINA);
        Collections.sort(apps, (a, b) -> {
            int byLabel = collator.compare(a.label, b.label);
            return byLabel != 0 ? byLabel : a.packageName.compareTo(b.packageName);
        });
        return PluginBridgeProtocol.apps(apps);
    }

    /** Clears the page's own storage when its plugin is removed. Call on the main thread. */
    static void forgetStorage(String id) {
        if (PluginManifest.isSafeId(id)) WebStorage.getInstance().deleteOrigin(PluginPageRoutes.origin(id));
    }

}
