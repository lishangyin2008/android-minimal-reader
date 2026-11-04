package com.quietreader.app;

import android.webkit.CookieManager;

import java.util.List;
import java.util.Map;

/**
 * Bridges WebView login cookies into ordinary {@link java.net.HttpURLConnection} requests.
 *
 * <p>Only the Cookie header and Set-Cookie response header cross this boundary. Cookies are never
 * logged or included in a network trace.</p>
 */
final class NetworkCookieBridge {
    private final CookieManager manager;

    private NetworkCookieBridge(CookieManager manager) {
        this.manager = manager;
    }

    static NetworkCookieBridge create() {
        try {
            return new NetworkCookieBridge(CookieManager.getInstance());
        } catch (RuntimeException unavailable) {
            // Desktop source tests do not have an Android WebView runtime.
            return new NetworkCookieBridge(null);
        }
    }

    String headerFor(String url) {
        if (manager == null || url == null) return "";
        try {
            String value = manager.getCookie(url);
            if (value == null || value.isEmpty()) return "";
            return value.indexOf('\r') < 0 && value.indexOf('\n') < 0 && value.indexOf(0) < 0
                    ? value : "";
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    /** Stores every response cookie after validating a simple {@code name=value} pair. */
    void storeResponseCookies(String requestUrl, Map<String, List<String>> headers) {
        if (manager == null || requestUrl == null || headers == null) return;
        boolean changed = false;
        try {
            for (Map.Entry<String, List<String>> header : headers.entrySet()) {
                if (header.getKey() == null || !"Set-Cookie".equalsIgnoreCase(header.getKey())) continue;
                List<String> values = header.getValue();
                if (values == null) continue;
                for (String value : values) {
                    if (value == null) continue;
                    // A header value is one cookie; embedded line breaks are rejected, not split.
                    String cookie = sanitizeSetCookie(requestUrl, value);
                    if (cookie.isEmpty()) continue;
                    manager.setCookie(requestUrl, cookie);
                    changed = true;
                }
            }
            if (changed) manager.flush();
        } catch (RuntimeException unavailable) {
            // Cookies are optional; a missing WebView store must not break the book source.
        }
    }

    /**
     * Validates one Set-Cookie header for {@code requestUrl} and returns it with its Domain, Path,
     * Expires, Max-Age, Secure, HttpOnly and SameSite attributes preserved, or "" when it must be
     * dropped. Rules: HTTPS request only; Domain must be the request host or a parent of it (never a
     * public-looking bare label, never a sibling or IP prefix) so a response cannot plant a cookie
     * for another host; Path must be absolute; {@code __Secure-} needs Secure and {@code __Host-}
     * needs Secure, Path=/ and no Domain. Unknown attributes are dropped.
     */
    static String sanitizeSetCookie(String requestUrl, String setCookie) {
        String pair = cookiePair(setCookie);
        if (pair.isEmpty() || requestUrl == null) return "";
        String host;
        try {
            java.net.URL url = new java.net.URL(requestUrl);
            if (!"https".equalsIgnoreCase(url.getProtocol())) return "";
            host = url.getHost().toLowerCase(java.util.Locale.ROOT);
        } catch (java.net.MalformedURLException invalid) {
            return "";
        }
        if (host.isEmpty()) return "";
        String name = pair.substring(0, pair.indexOf('='));
        StringBuilder out = new StringBuilder(pair);
        boolean secure = false;
        boolean hasDomain = false;
        String path = null;
        String[] parts = setCookie.trim().split(";", -1);
        for (int i = 1; i < parts.length; i++) {
            String attribute = parts[i].trim();
            if (attribute.isEmpty()) continue;
            int equals = attribute.indexOf('=');
            String key = (equals < 0 ? attribute : attribute.substring(0, equals)).trim()
                    .toLowerCase(java.util.Locale.ROOT);
            String val = equals < 0 ? "" : attribute.substring(equals + 1).trim();
            switch (key) {
                case "secure":
                    secure = true;
                    out.append("; Secure");
                    break;
                case "httponly":
                    out.append("; HttpOnly");
                    break;
                case "samesite":
                    if (val.equalsIgnoreCase("Lax") || val.equalsIgnoreCase("Strict")
                            || val.equalsIgnoreCase("None")) {
                        out.append("; SameSite=").append(val);
                    }
                    break;
                case "expires":
                case "max-age":
                    if (!val.isEmpty()) {
                        out.append(key.equals("expires") ? "; Expires=" : "; Max-Age=").append(val);
                    }
                    break;
                case "path":
                    if (!val.startsWith("/")) return "";
                    path = val;
                    out.append("; Path=").append(val);
                    break;
                case "domain": {
                    String domain = val.startsWith(".") ? val.substring(1) : val;
                    domain = domain.toLowerCase(java.util.Locale.ROOT);
                    if (domain.isEmpty() || domain.indexOf('.') < 0 && !domain.equals(host)) return "";
                    boolean matches = host.equals(domain)
                            || host.endsWith("." + domain) && !isIpLiteral(host);
                    if (!matches) return "";
                    hasDomain = true;
                    out.append("; Domain=").append(domain);
                    break;
                }
                default:
                    break; // Priority, Partitioned and unknown attributes are not forwarded.
            }
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("__secure-") && !secure) return "";
        if (lower.startsWith("__host-")
                && (!secure || hasDomain || path == null || !path.equals("/"))) return "";
        return out.toString();
    }

    private static boolean isIpLiteral(String host) {
        return host.indexOf(':') >= 0 || host.matches("[0-9.]+");
    }

    /** Extracts and validates the leading name=value pair from one Set-Cookie header. */
    static String cookiePair(String setCookie) {
        if (setCookie == null) return "";
        String value = setCookie.trim();
        if (value.isEmpty() || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0
                || value.indexOf(0) >= 0) {
            return "";
        }
        int semicolon = value.indexOf(';');
        String pair = (semicolon < 0 ? value : value.substring(0, semicolon)).trim();
        int equals = pair.indexOf('=');
        if (equals <= 0) return "";
        String name = pair.substring(0, equals).trim();
        if (name.isEmpty() || name.indexOf(' ') >= 0 || name.indexOf('\t') >= 0) return "";
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x21 || c > 0x7e || c == ';' || c == ',' || c == '"' || c == '\\') {
                return "";
            }
        }
        return pair;
    }
}
