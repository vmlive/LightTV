package cn.ihoop.lighttv;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

final class ServerAddress {
    private static final int DEFAULT_PORT = 5140;
    private static final String DEFAULT_PATH = "/playlist.m3u";
    private static final String TOKEN_PARAM = "r2h-token=";

    static URI advertised(String host, int port, byte[] pathRecord) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException();
        String path = pathRecord == null ? DEFAULT_PATH : new String(pathRecord, StandardCharsets.UTF_8);
        URI relative = URI.create(path);
        if (!path.startsWith("/") || path.startsWith("//") || relative.getRawQuery() != null
                || relative.getRawFragment() != null) {
            throw new IllegalArgumentException();
        }
        try {
            URI origin = new URI("http", null, host, port, null, null, null);
            return origin.resolve(relative);
        } catch (URISyntaxException invalid) {
            throw new IllegalArgumentException(invalid);
        }
    }

    static URI entered(String text, String token) {
        text = text.trim();
        boolean fullUrl = text.contains("://");
        URI input = URI.create(fullUrl ? text : "http://" + text);
        if (!("http".equalsIgnoreCase(input.getScheme()) || "https".equalsIgnoreCase(input.getScheme()))
                || input.getHost() == null || input.getRawUserInfo() != null || input.getRawFragment() != null
                || input.getRawAuthority().endsWith(":") || input.getPort() == 0 || input.getPort() > 65535) {
            throw new IllegalArgumentException();
        }
        String address = input.getScheme() + "://" + input.getRawAuthority();
        if (!fullUrl && input.getPort() == -1) address += ":" + DEFAULT_PORT;
        String path = input.getRawPath();
        String query = token.isEmpty() ? input.getRawQuery() : replaceToken(input, TOKEN_PARAM + encode(token));
        return URI.create(address + (path.isEmpty() ? DEFAULT_PATH : path) + querySuffix(query));
    }

    static String withoutToken(URI address) {
        String text = address.toASCIIString();
        return address.getRawQuery() == null ? text
                : text.substring(0, text.indexOf('?')) + querySuffix(replaceToken(address, null));
    }

    private static String replaceToken(URI address, String replacement) {
        StringBuilder query = new StringBuilder();
        String raw = address.getRawQuery();
        if (raw != null) {
            for (String field : raw.split("&")) {
                if (!field.isEmpty() && !field.regionMatches(true, 0, TOKEN_PARAM, 0, TOKEN_PARAM.length())) {
                    if (query.length() > 0) query.append('&');
                    query.append(field);
                }
            }
        }
        if (replacement != null) {
            if (query.length() > 0) query.append('&');
            query.append(replacement);
        }
        return query.toString();
    }

    private static String querySuffix(String query) {
        return query == null || query.isEmpty() ? "" : "?" + query;
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
