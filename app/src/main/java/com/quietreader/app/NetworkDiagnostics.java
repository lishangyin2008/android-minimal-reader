package com.quietreader.app;

import java.io.ByteArrayOutputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java helpers shared by network fetching and tests.
 *
 * <p>The trace deliberately records only URLs and HTTP status/Location data. Cookie, Authorization,
 * request-body, and other credential headers never enter a trace. URL userinfo is removed and common
 * credential-bearing query values are redacted while the rest of the redirect URL stays visible.</p>
 */
final class NetworkDiagnostics {
    private static final Pattern HEADER_CHARSET =
            Pattern.compile("(?i)charset\\s*=\\s*\"?\\s*([A-Za-z0-9_.:-]+)");
    private static final Pattern META_CHARSET =
            Pattern.compile("(?i)<meta[^>]+charset\\s*=\\s*[\"']?\\s*([A-Za-z0-9_.:-]+)");
    private static final Set<String> SENSITIVE_QUERY_NAMES = Set.of(
            "access_token", "refresh_token", "id_token", "apikey", "api_key", "auth", "authorization",
            "code", "feedback", "jwt", "key", "passwd", "password", "pass", "pwd", "secret",
            "session", "sessionid", "phpsessid", "sid", "ticket", "token", "csrf", "csrf_token",
            "signature", "sign", "username", "user", "login", "email", "cookie");

    private NetworkDiagnostics() {}

    /** Encodes one query/form component in {@code charsetName}; null or auto means UTF-8. */
    static String encodeFormComponent(String value, String charsetName) throws SourceRuleException {
        Charset charset = encodingCharsetForConfiguration(charsetName);
        if (charset == null) charset = StandardCharsets.UTF_8;
        String source = value == null ? "" : value;
        byte[] encodedBytes;
        try {
            // Strict: String.getBytes()/URLEncoder would silently turn an unmappable character
            // into '?', searching the site for a different keyword than the user typed.
            java.nio.ByteBuffer buffer = charset.newEncoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .encode(java.nio.CharBuffer.wrap(source));
            encodedBytes = new byte[buffer.remaining()];
            buffer.get(encodedBytes);
        } catch (java.nio.charset.CharacterCodingException unmappable) {
            throw new SourceRuleException("搜索关键词含有 " + charset.name()
                    + " 无法表示的字符，已停止搜索而不是替换为“?”");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte raw : encodedBytes) {
            int b = raw & 0xff;
            if ((b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z') || (b >= '0' && b <= '9')
                    || b == '-' || b == '_' || b == '.' || b == '*') {
                out.write(b);
            } else if (b == ' ') {
                out.write('+');
            } else {
                out.write('%');
                out.write(Character.toUpperCase(Character.forDigit((b >>> 4) & 0xf, 16)));
                out.write(Character.toUpperCase(Character.forDigit(b & 0xf, 16)));
            }
        }
        return new String(out.toByteArray(), StandardCharsets.US_ASCII);
    }

    /**
     * Decodes one response. A BOM always wins. An explicitly configured source charset is next so a
     * site with a missing or incorrect header can still be read as GBK; otherwise header, HTML meta
     * declaration, and the project's existing automatic decoder are tried in that order.
     */
    static String decodeResponse(byte[] data, String contentType, String configuredCharset) {
        if (data == null) return "";
        if (hasBom(data)) return TxtBook.decode(data);
        Charset charset = charsetForConfiguration(configuredCharset);
        if (charset == null) charset = charsetFromHeader(contentType);
        if (charset == null) charset = charsetFromMeta(data);
        if (charset == null) return TxtBook.decode(data);
        try {
            return new String(data, charset);
        } catch (RuntimeException unsupported) {
            return TxtBook.decode(data);
        }
    }

    /** Sanitised, complete URL suitable for a user-visible trace or error message. */
    static String safeUrl(String raw) {
        return safeUrl(raw, 0);
    }

    private static String safeUrl(String raw, int depth) {
        if (raw == null) return "";
        String value = stripControls(raw).trim();
        if (value.isEmpty()) return "";

        int schemeEnd = value.indexOf("://");
        if (schemeEnd >= 0) {
            int authorityStart = schemeEnd + 3;
            int authorityEnd = value.length();
            int slash = value.indexOf('/', authorityStart);
            int query = value.indexOf('?', authorityStart);
            int fragment = value.indexOf('#', authorityStart);
            if (slash >= 0) authorityEnd = Math.min(authorityEnd, slash);
            if (query >= 0) authorityEnd = Math.min(authorityEnd, query);
            if (fragment >= 0) authorityEnd = Math.min(authorityEnd, fragment);
            int at = value.lastIndexOf('@', authorityEnd - 1);
            if (at >= authorityStart) {
                value = value.substring(0, authorityStart) + value.substring(at + 1);
            }
        }

        int fragmentAt = value.indexOf('#');
        String fragment = fragmentAt >= 0 ? value.substring(fragmentAt) : "";
        String withoutFragment = fragmentAt >= 0 ? value.substring(0, fragmentAt) : value;
        if (fragment.indexOf('=') >= 0) {
            // OAuth-style fragments such as #access_token=... carry credentials too.
            fragment = "#" + sanitizeQuery(fragment.substring(1), depth + 1);
        }
        int queryAt = withoutFragment.indexOf('?');
        if (queryAt < 0) return withoutFragment + fragment;
        String prefix = withoutFragment.substring(0, queryAt + 1);
        String query = withoutFragment.substring(queryAt + 1);
        return prefix + sanitizeQuery(query, depth) + fragment;
    }

    /** One fully redacted URL pair when a trace is rendered as text. */
    private static String sanitizeQuery(String query, int depth) {
        if (query.isEmpty()) return query;
        StringBuilder out = new StringBuilder(query.length());
        int start = 0;
        while (start <= query.length()) {
            int end = query.indexOf('&', start);
            if (end < 0) end = query.length();
            if (out.length() > 0) out.append('&');
            String pair = query.substring(start, end);
            out.append(sanitizeQueryPair(pair, depth));
            if (end == query.length()) break;
            start = end + 1;
        }
        return out.toString();
    }

    private static String sanitizeQueryPair(String pair, int depth) {
        int equals = pair.indexOf('=');
        String rawName = equals < 0 ? pair : pair.substring(0, equals);
        String rawValue = equals < 0 ? "" : pair.substring(equals + 1);
        String decodedName = decodeForm(rawName);
        if (isSensitiveName(decodedName)) {
            return rawName + "=[redacted]";
        }
        if (!rawValue.isEmpty()) {
            String decodedValue = decodeForm(rawValue);
            // Absolute or relative redirect targets (jumpurl=/login.php?token=x) get the same
            // treatment; beyond the depth cap the whole value is hidden rather than trusted.
            boolean nestedUrl = hasHttpScheme(decodedValue)
                    || decodedValue.startsWith("/") && decodedValue.indexOf('?') > 0
                    || decodedValue.startsWith("//");
            if (nestedUrl && depth >= 4) return rawName + "=[redacted]";
            if (nestedUrl) {
                String safeNested = safeUrl(decodedValue, depth + 1);
                String encodedNested;
                try {
                    encodedNested = URLEncoder.encode(safeNested, "UTF-8");
                } catch (Exception impossible) {
                    encodedNested = safeNested;
                }
                return rawName + "=" + encodedNested;
            }
        }
        return pair;
    }

    private static boolean isSensitiveName(String name) {
        String normalized = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        return SENSITIVE_QUERY_NAMES.contains(normalized);
    }

    private static String decodeForm(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (Exception invalid) {
            return value;
        }
    }

    private static boolean hasHttpScheme(String value) {
        String lower = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static String stripControls(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\r' && c != '\n' && c != 0) out.append(c);
        }
        return out.toString();
    }

    private static boolean hasBom(byte[] data) {
        return data.length >= 2
                && (((data[0] & 0xff) == 0xff && (data[1] & 0xff) == 0xfe)
                || ((data[0] & 0xff) == 0xfe && (data[1] & 0xff) == 0xff))
                || data.length >= 3
                && (data[0] & 0xff) == 0xef && (data[1] & 0xff) == 0xbb
                && (data[2] & 0xff) == 0xbf;
    }

    private static Charset charsetFromHeader(String contentType) {
        if (contentType == null) return null;
        Matcher matcher = HEADER_CHARSET.matcher(contentType);
        return matcher.find() ? toCharset(matcher.group(1)) : null;
    }

    private static Charset charsetFromMeta(byte[] data) {
        int length = Math.min(data.length, 4096);
        String head = new String(data, 0, length, StandardCharsets.ISO_8859_1);
        Matcher matcher = META_CHARSET.matcher(head);
        return matcher.find() ? toCharset(matcher.group(1)) : null;
    }

    private static Charset charsetForConfiguration(String value) {
        if (value == null) return null;
        String normalized = value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (normalized.isEmpty() || normalized.equals("auto") || normalized.equals("automatic")) {
            return null;
        }
        return toCharset(normalized);
    }

    /** Charset used to encode a query: GBK/GB2312 stay GBK, since sites do not parse GB18030 4-byte. */
    private static Charset encodingCharsetForConfiguration(String value) {
        if (value == null) return null;
        String normalized = value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (normalized.equals("gbk") || normalized.equals("gb2312")) {
            return Charset.isSupported("GBK") ? Charset.forName("GBK") : null;
        }
        return charsetForConfiguration(value);
    }

    private static Charset toCharset(String name) {
        if (name == null) return null;
        String normalized = name.trim();
        if (normalized.isEmpty()) return null;
        String lower = normalized.toLowerCase(Locale.ROOT).replace('_', '-');
        if (lower.equals("gb2312") || lower.equals("gbk") || lower.equals("gb-2312-80")) {
            normalized = "GB18030";
        }
        try {
            return Charset.isSupported(normalized) ? Charset.forName(normalized) : null;
        } catch (RuntimeException unsupported) {
            return null;
        }
    }

    /** Returned by users of {@link #safeUrl}; kept private to make the intent read clearly. */
    private static List<String> safeUrls(List<String> urls) {
        List<String> safe = new ArrayList<>();
        for (String url : urls) safe.add(safeUrl(url));
        return Collections.unmodifiableList(safe);
    }

    /** A complete record of one request attempt. */
    static final class Trace {
        enum Kind { WEBSITE_REDIRECT, HTTP_STATUS, APP_RESOLVED, RETRY }

        static final class Hop {
            final Kind kind;
            final String from;
            final int status;
            final String rawLocation;
            final String to;

            private Hop(Kind kind, String from, int status, String rawLocation, String to) {
                this.kind = kind;
                this.from = safeUrl(from);
                this.status = status;
                this.rawLocation = kind == Kind.RETRY ? stripControls(rawLocation) : safeUrl(rawLocation);
                this.to = safeUrl(to);
            }

            String describe() {
                if (kind == Kind.WEBSITE_REDIRECT) {
                    return "website-redirect " + status + ": " + from + " -> " + to
                            + " (raw Location: " + rawLocation + ")";
                }
                if (kind == Kind.RETRY) {
                    return "retry attempt " + status + (rawLocation.isEmpty() ? ""
                            : " after: " + rawLocation);
                }
                if (kind == Kind.HTTP_STATUS) {
                    return "website-status " + status + ": " + from;
                }
                return "app-resolved: " + from + " + " + rawLocation + " -> " + to;
            }
        }

        final String requestedUrl;
        final String finalUrl;
        final int finalStatus;
        final String error;
        final List<Hop> hops;

        private Trace(String requestedUrl, String finalUrl, int finalStatus, String error,
                      List<Hop> hops) {
            this.requestedUrl = safeUrl(requestedUrl);
            this.finalUrl = safeUrl(finalUrl);
            this.finalStatus = finalStatus;
            this.error = error == null ? "" : stripControls(error);
            this.hops = Collections.unmodifiableList(new ArrayList<>(hops));
        }

        /** Adds bounded parser evidence without replacing the actual network request/redirect chain. */
        Trace withAppResolution(String page, String raw, String resolved) {
            if (hops.size() >= 128) return this;
            List<Hop> next = new ArrayList<>(hops);
            next.add(new Hop(Kind.APP_RESOLVED, page, 0, raw, resolved));
            return new Trace(requestedUrl, finalUrl, finalStatus, error, next);
        }

        boolean isHttpsViolation() {
            for (Hop hop : hops) {
                if (hop.kind == Kind.WEBSITE_REDIRECT) {
                    try {
                        URL parsed = new URL(hop.to);
                        if (!"https".equalsIgnoreCase(parsed.getProtocol())) return true;
                    } catch (MalformedURLException invalid) {
                        return true;
                    }
                }
            }
            return false;
        }

        String describe() {
            StringBuilder out = new StringBuilder();
            out.append("requested: ").append(requestedUrl);
            for (Hop hop : hops) out.append(" | ").append(hop.describe());
            out.append(" | final: ").append(finalUrl.isEmpty() ? "(none)" : finalUrl)
                    .append(" status=").append(finalStatus);
            if (!error.isEmpty()) out.append(" | error: ").append(error);
            return out.toString();
        }

        static Builder builder(String requestedUrl) {
            return new Builder(requestedUrl);
        }
    }

    static final class Builder {
        private final String requestedUrl;
        private final List<Trace.Hop> hops = new ArrayList<>();

        private Builder(String requestedUrl) {
            this.requestedUrl = requestedUrl;
        }

        void websiteRedirect(String from, int status, String rawLocation, String to) {
            hops.add(new Trace.Hop(Trace.Kind.WEBSITE_REDIRECT, from, status, rawLocation, to));
        }

        void retry(int attempt, String reason) {
            hops.add(new Trace.Hop(Trace.Kind.RETRY, "", attempt, reason, ""));
        }

        void httpStatus(String from, int status) {
            hops.add(new Trace.Hop(Trace.Kind.HTTP_STATUS, from, status, "", from));
        }

        void appResolved(String page, String rawLocation, String to) {
            hops.add(new Trace.Hop(Trace.Kind.APP_RESOLVED, page, 0, rawLocation, to));
        }

        Trace finish(String finalUrl, int finalStatus, String error) {
            return new Trace(requestedUrl, finalUrl, finalStatus, error, hops);
        }
    }

    /** Kept package-visible for the network test and for legacy helper callers. */
    static List<String> sanitizeAll(List<String> urls) {
        return safeUrls(urls);
    }
}
