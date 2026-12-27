package com.bydwatch.companion.lab;

import java.net.URI;
import java.util.Locale;

/** Normalizes the Overdrive head-unit URL entered in the Car Web screen. */
public final class CarWebUrl {

    public static final int DEFAULT_PORT = 8080;
    public static final int HTTPS_PORT = 443;

    private CarWebUrl() {}

    private static int defaultPort(String scheme) {
        return "https".equals(scheme) ? HTTPS_PORT : DEFAULT_PORT;
    }

    public static String normalize(String input) {
        if (input == null) return "";
        String text = input.trim();
        if (text.isEmpty()) return "";
        if (!text.startsWith("http://") && !text.startsWith("https://")) {
            text = "http://" + text;
        }
        try {
            URI uri = new URI(text);
            String scheme = uri.getScheme();
            if (!"http".equals(scheme) && !"https".equals(scheme)) return "";
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return "";
            int port = uri.getPort() >= 0 ? uri.getPort() : defaultPort(scheme);
            String path = uri.getPath();
            if (path == null || path.isEmpty()) path = "/";
            return new URI(scheme, uri.getUserInfo(), host, port, path,
                    uri.getQuery(), uri.getFragment()).toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * The server root: scheme, host and port only. The Advanced field is an address, but people
     * paste a page URL from the browser (for example {@code /login.html?redirect=/index.html});
     * keeping that path would turn API calls into {@code …/login.html?redirect=/index.html/auth/status}.
     */
    public static String origin(String input) {
        String normalized = normalize(input);
        if (normalized.isEmpty()) return "";
        try {
            URI uri = new URI(normalized);
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(),
                    "/", null, null).toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * True when both addresses point at the same scheme, host and port. Used to decide whether a
     * navigated page still belongs to the configured car, so a different port or a switch between
     * plain HTTP and HTTPS counts as another origin.
     */
    public static boolean sameOrigin(String first, String second) {
        String left = origin(first);
        if (left.isEmpty()) return false;
        return left.equalsIgnoreCase(origin(second));
    }

    /**
     * Normalized lowercase host (no trailing dot, no IPv6 brackets) for a URL or bare host:port,
     * or empty string when invalid.
     */
    public static String host(String input) {
        String normalized = normalize(input);
        if (normalized.isEmpty()) return "";
        try {
            URI uri = new URI(normalized);
            return normalizeHost(uri.getHost());
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * True when both addresses resolve to the same host regardless of scheme or port.
     * Android WebView {@code CookieManager} keys cookies by host/path rather than port.
     */
    public static boolean sameHost(String first, String second) {
        String left = host(first);
        if (left.isEmpty()) return false;
        return left.equals(host(second));
    }

    /**
     * True when two endpoints share an obvious Android WebView {@code CookieManager} scope:
     * identical host (even on different ports or schemes), or a DNS parent/subdomain relationship
     * where {@code Domain=} cookies on the parent apply to the subdomain.
     *
     * <p>Limitation: {@code CookieManager} is process-global. Sibling subdomains under a shared
     * non-PSL parent domain (for example {@code a.home.lan} and {@code b.home.lan}) cannot be
     * proven isolated without a Public Suffix List check or separate WebView profiles.
     */
    public static boolean hostsShareCookieScope(String first, String second) {
        String left = host(first);
        String right = host(second);
        if (left.isEmpty() || right.isEmpty()) return false;
        if (left.equals(right)) return true;
        if (isIpLiteral(left) || isIpLiteral(right)) return false;
        return left.endsWith("." + right) || right.endsWith("." + left);
    }

    static boolean isIpLiteral(String normalizedHost) {
        if (normalizedHost == null || normalizedHost.isEmpty()) return false;
        if (normalizedHost.indexOf(':') >= 0) return true; // IPv6 literal
        int dots = 0;
        int part = 0;
        int partLen = 0;
        for (int i = 0; i < normalizedHost.length(); i++) {
            char ch = normalizedHost.charAt(i);
            if (ch == '.') {
                if (partLen == 0 || part > 255) return false;
                dots++;
                part = 0;
                partLen = 0;
            } else if (ch >= '0' && ch <= '9') {
                part = part * 10 + (ch - '0');
                partLen++;
                if (partLen > 3 || part > 255) return false;
            } else {
                return false;
            }
        }
        return dots == 3 && partLen > 0 && part <= 255;
    }

    private static String normalizeHost(String rawHost) {
        if (rawHost == null) return "";
        String value = rawHost.trim().toLowerCase(Locale.ROOT);
        while (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.startsWith("[") && value.endsWith("]") && value.length() > 2) {
            value = value.substring(1, value.length() - 1);
        }
        return value;
    }

    /**
     * True when the address points at a specific page (a path beyond "/" or a query string),
     * as opposed to a bare server root.
     */
    public static boolean hasPage(String input) {
        String normalized = normalize(input);
        if (normalized.isEmpty()) return false;
        try {
            URI uri = new URI(normalized);
            String path = uri.getPath();
            boolean pagePath = path != null && !path.isEmpty() && !"/".equals(path);
            return pagePath || uri.getQuery() != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * True when the address points at OverDrive's Live View page (ignoring query and fragment).
     */
    public static boolean isLiveView(String input) {
        String normalized = normalize(input);
        if (normalized.isEmpty()) return false;
        try {
            URI uri = new URI(normalized);
            String path = uri.getPath();
            if (path == null) return false;
            return "/live-view.html".equalsIgnoreCase(path)
                    || "/live-view".equalsIgnoreCase(path);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * What the WebView should open. A pasted page URL is used exactly as entered; a bare
     * address is combined with the selected page instead.
     */
    public static String entry(String address, String page) {
        String normalized = normalize(address);
        if (normalized.isEmpty()) return "";
        return hasPage(normalized) ? normalized : resolve(normalized, page);
    }

    public static String fromGateway(String gateway) {
        if (gateway == null || gateway.trim().isEmpty()) return "";
        return normalize(gateway.trim() + ":" + DEFAULT_PORT);
    }

    /** Append a sanitized element ID as a fragment, replacing any existing fragment. */
    public static String withFragment(String url, String id) {
        if (url == null || url.isEmpty()) return url;
        String safe = id != null ? id.replaceAll("[^A-Za-z0-9_-]", "") : "";
        if (safe.isEmpty()) return url;
        int hash = url.indexOf('#');
        String base = hash >= 0 ? url.substring(0, hash) : url;
        return base + "#" + safe;
    }

    /**
     * Resolve a preset path against the configured car address.
     * An absolute page URL wins; a relative page with no base resolves to nothing.
     */
    public static String resolve(String base, String page) {
        String rawPage = page != null ? page.trim() : "";
        if (rawPage.startsWith("http://") || rawPage.startsWith("https://")) {
            return normalize(rawPage);
        }
        String normalizedBase = normalize(base);
        if (normalizedBase.isEmpty()) return "";
        try {
            URI baseUri = new URI(normalizedBase);
            String path = rawPage;
            while (path.startsWith("/")) path = path.substring(1);
            String query = null;
            int queryAt = path.indexOf('?');
            if (queryAt >= 0) {
                query = path.substring(queryAt + 1);
                path = path.substring(0, queryAt);
            }
            return new URI(baseUri.getScheme(), null, baseUri.getHost(), baseUri.getPort(),
                    "/" + path, query, null).toString();
        } catch (Exception e) {
            return "";
        }
    }
}
