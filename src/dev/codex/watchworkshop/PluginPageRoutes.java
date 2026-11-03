package dev.codex.watchworkshop;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Maps app-v1 page requests to package files and manager-owned resources. Every plugin has its
 * own virtual HTTPS origin under the reserved .invalid TLD, so nothing ever reaches the network
 * and page storage is not shared between plugins. No Android dependency; tested on the JVM.
 */
final class PluginPageRoutes {
    static final String HOST_SUFFIX = ".owornate.invalid";
    static final String RESERVED = "__owo";
    /** Inline script and event handlers are refused, so injected text cannot become code. */
    static final String CONTENT_SECURITY_POLICY = "default-src 'none'; script-src 'self'; "
            + "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; "
            + "connect-src 'self'; media-src 'self'; frame-src 'self'; worker-src 'none'; "
            + "manifest-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'; "
            + "frame-ancestors 'self'";
    private static final Pattern PACKAGE = Pattern.compile(
            "[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+");

    enum Kind { FILE, BRIDGE, BASE_CSS, ICON, REJECT }

    static final class Route {
        final Kind kind;
        /** Path relative to page/ for FILE, package name for ICON, empty otherwise. */
        final String value;

        private Route(Kind kind, String value) {
            this.kind = kind;
            this.value = value;
        }

        boolean document() {
            if (kind != Kind.FILE) return false;
            String extension = PluginManifest.pageExtension(value);
            return "html".equals(extension) || "htm".equals(extension);
        }
    }

    private static final Route REJECTED = new Route(Kind.REJECT, "");

    private PluginPageRoutes() {}

    static String host(String id) {
        if (!PluginManifest.isSafeId(id)) throw new IllegalArgumentException("插件 id 不合法");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
            StringBuilder label = new StringBuilder("p-");
            for (int i = 0; i < 16; i++) label.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xff));
            return label.append(HOST_SUFFIX).toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    static String origin(String id) { return "https://" + host(id); }

    /** Page segments only contain unreserved URL characters, so no encoding is needed. */
    static String entryUrl(PluginManifest manifest) {
        return origin(manifest.id) + "/" + manifest.pageEntry;
    }

    /** Resolves a request. Anything that is not this plugin's origin is rejected. */
    static Route route(String id, String entry, String url) {
        final URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException | NullPointerException e) {
            return REJECTED;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null
                || uri.getPort() != -1 || uri.getHost() == null
                || !host(id).equals(uri.getHost().toLowerCase(Locale.ROOT))) {
            return REJECTED;
        }
        String path = uri.getPath();
        if (path == null || path.isEmpty() || path.equals("/")) return new Route(Kind.FILE, entry);
        if (!path.startsWith("/") || path.endsWith("/")) return REJECTED;
        path = path.substring(1);
        if (path.equals(RESERVED + "/bridge.js")) return new Route(Kind.BRIDGE, "");
        if (path.equals(RESERVED + "/base.css")) return new Route(Kind.BASE_CSS, "");
        String iconPrefix = RESERVED + "/icon/";
        if (path.startsWith(iconPrefix) && path.endsWith(".png")) {
            String name = path.substring(iconPrefix.length(), path.length() - 4);
            return name.length() <= 255 && PACKAGE.matcher(name).matches()
                    ? new Route(Kind.ICON, name) : REJECTED;
        }
        return PluginManifest.pagePathProblem(path) == null ? new Route(Kind.FILE, path) : REJECTED;
    }

    static String mimeType(String path) {
        switch (PluginManifest.pageExtension(path)) {
            case "html": case "htm": return "text/html";
            case "css": return "text/css";
            case "js": case "mjs": return "text/javascript";
            case "json": return "application/json";
            case "svg": return "image/svg+xml";
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "woff": return "font/woff";
            case "woff2": return "font/woff2";
            case "ttf": return "font/ttf";
            default: return "application/octet-stream";
        }
    }

    /** Headers attached to every response, including errors. */
    static Map<String, String> headers() {
        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Security-Policy", CONTENT_SECURITY_POLICY);
        headers.put("X-Content-Type-Options", "nosniff");
        headers.put("Referrer-Policy", "no-referrer");
        headers.put("Cache-Control", "no-store");
        return Collections.unmodifiableMap(headers);
    }
}
