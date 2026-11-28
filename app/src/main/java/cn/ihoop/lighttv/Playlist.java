package cn.ihoop.lighttv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Playlist {
    private static final Pattern GROUP = Pattern.compile(
            "(?:^|\\s)group-title=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern LOGO = Pattern.compile(
            "(?:^|\\s)tvg-logo\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s]+))",
            Pattern.CASE_INSENSITIVE);
    private static final String DEFAULT_GROUP = "其他频道";

    static final class Channel {
        final String group;
        final String name;
        final String key;
        final URI logo;
        final List<URI> sources;

        Channel(String group, String name, URI logo, Set<URI> sources) {
            this.group = group;
            this.name = name;
            this.key = group + "\n" + name;
            this.logo = logo;
            this.sources = Collections.unmodifiableList(new ArrayList<>(sources));
        }
    }

    private static final class Entry {
        URI logo;
        final Set<URI> sources = new LinkedHashSet<>();
    }

    static List<Channel> parse(Reader input, URI playlistUri, URI credentialUri) throws IOException {
        Map<String, Map<String, Entry>> groups = new LinkedHashMap<>();
        String name = null;
        String group = DEFAULT_GROUP;
        URI logo = null;
        BufferedReader reader = new BufferedReader(input);
        for (String line; (line = reader.readLine()) != null;) {
            line = line.replace("\uFEFF", "").trim();
            if (line.startsWith("#EXT-X-")) return Collections.emptyList();
            if (line.startsWith("#EXTINF:")) {
                int comma = titleSeparator(line);
                group = DEFAULT_GROUP;
                name = comma < 0 ? null : line.substring(comma + 1).trim();
                logo = null;
                if (comma > 0) {
                    String metadata = line.substring(0, comma);
                    Matcher matcher = GROUP.matcher(metadata);
                    if (matcher.find() && !matcher.group(1).trim().isEmpty()) {
                        group = matcher.group(1).trim();
                    }
                    logo = logoUri(metadata, playlistUri, credentialUri);
                }
            } else if (name != null && line.startsWith("#EXTGRP:")) {
                String value = line.substring("#EXTGRP:".length()).trim();
                if (!value.isEmpty()) group = value;
            } else if (name != null && !name.isEmpty() && !line.isEmpty() && !line.startsWith("#")) {
                URI url = streamUri(line, playlistUri, credentialUri);
                if (url != null) {
                    Map<String, Entry> names = groups.get(group);
                    if (names == null) {
                        names = new LinkedHashMap<>();
                        groups.put(group, names);
                    }
                    Entry entry = names.get(name);
                    if (entry == null) {
                        entry = new Entry();
                        names.put(name, entry);
                    }
                    if (entry.logo == null) entry.logo = logo;
                    entry.sources.add(url);
                }
            }
        }

        List<Channel> channels = new ArrayList<>();
        for (Map.Entry<String, Map<String, Entry>> groupEntry : groups.entrySet()) {
            for (Map.Entry<String, Entry> channel : groupEntry.getValue().entrySet()) {
                Entry entry = channel.getValue();
                channels.add(new Channel(groupEntry.getKey(), channel.getKey(), entry.logo, entry.sources));
            }
        }
        return channels;
    }

    private static int titleSeparator(String line) {
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char character = line.charAt(i);
            if (quote != 0) {
                if (character == quote) quote = 0;
            } else {
                if (character == ',') return i;
                if (character == '"' || character == '\'') quote = character;
            }
        }
        return -1;
    }

    private static URI logoUri(String metadata, URI playlistUri, URI credentialUri) {
        Matcher matcher = LOGO.matcher(metadata);
        if (!matcher.find()) return null;
        for (int group = 1; group <= matcher.groupCount(); group++) {
            String value = matcher.group(group);
            if (value != null) return httpUri(value.trim(), playlistUri, credentialUri);
        }
        return null;
    }

    private static URI streamUri(String line, URI playlistUri, URI credentialUri) {
        // rtp2httpd uses a trailing $label to name each source.
        int label = line.lastIndexOf('$');
        if (label >= 0 && label < line.length() - 1) line = line.substring(0, label).trim();
        return httpUri(line, playlistUri, credentialUri);
    }

    private static URI httpUri(String line, URI playlistUri, URI credentialUri) {
        if (line.isEmpty()) return null;
        try {
            URI url = playlistUri.resolve(URI.create(line.replace(" ", "%20")));
            String scheme = url.getScheme().toLowerCase(Locale.ROOT);
            if ((!scheme.equals("http") && !scheme.equals("https"))
                    || url.getHost() == null || url.getRawUserInfo() != null) return null;

            return withServerToken(url, credentialUri);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    static URI withServerToken(URI url, URI credentialUri) {
        String token = token(credentialUri);
        if (token == null || !sameOrigin(credentialUri, url) || token(url) != null) return url;

        String value = url.toASCIIString();
        int fragmentStart = value.indexOf('#');
        String fragment = fragmentStart < 0 ? "" : value.substring(fragmentStart);
        if (fragmentStart >= 0) value = value.substring(0, fragmentStart);
        return URI.create(value + (url.getRawQuery() == null ? "?" : "&") + token + fragment);
    }

    private static boolean sameOrigin(URI first, URI second) {
        return first.getScheme().equalsIgnoreCase(second.getScheme())
                && first.getHost().equalsIgnoreCase(second.getHost())
                && port(first) == port(second);
    }

    private static int port(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
    }

    private static String token(URI uri) {
        if (uri.getRawQuery() == null) return null;
        for (String field : uri.getRawQuery().split("&")) {
            if (field.regionMatches(true, 0, "r2h-token=", 0, "r2h-token=".length())) return field;
        }
        return null;
    }
}
