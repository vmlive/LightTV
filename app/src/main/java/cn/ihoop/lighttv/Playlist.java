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
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Playlist {
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "(?:^|\\s)([\\w-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s]+))");
    private static final String DEFAULT_GROUP = "其他频道";
    final List<Channel> channels;
    final List<URI> guideUrls;

    Playlist(List<Channel> channels, List<URI> guideUrls) {
        this.channels = Collections.unmodifiableList(new ArrayList<>(channels));
        this.guideUrls = Collections.unmodifiableList(new ArrayList<>(guideUrls));
    }

    int indexOf(String key) {
        for (int index = 0; index < channels.size(); index++) {
            if (channels.get(index).key.equals(key)) return index;
        }
        return -1;
    }

    static final class Channel {
        final String group;
        final String name;
        final String key;
        final String tvgId;
        final String tvgName;
        final URI logo;
        final List<URI> sources;

        Channel(String group, String name, Entry entry) {
            this(group, name, entry.tvgId, entry.tvgName, entry.logo, new ArrayList<>(entry.sources));
        }

        Channel(String group, String name, String tvgId, String tvgName, URI logo, List<URI> sources) {
            this.group = group;
            this.name = name;
            this.key = group + "\n" + name;
            this.tvgId = tvgId;
            this.tvgName = tvgName;
            this.logo = logo;
            this.sources = Collections.unmodifiableList(new ArrayList<>(sources));
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Channel)) return false;
            Channel channel = (Channel) other;
            return key.equals(channel.key) && Objects.equals(tvgId, channel.tvgId)
                    && Objects.equals(tvgName, channel.tvgName) && Objects.equals(logo, channel.logo)
                    && sources.equals(channel.sources);
        }

        @Override
        public int hashCode() {
            return Objects.hash(key, tvgId, tvgName, logo, sources);
        }
    }

    private static final class Entry {
        final String group;
        final String name;
        URI logo;
        String tvgId;
        String tvgName;
        final Set<URI> sources = new LinkedHashSet<>();

        Entry(String group, String name) {
            this.group = group;
            this.name = name;
        }
    }

    static Playlist parse(Reader input, URI playlistUri, URI credentialUri) throws IOException {
        Map<String, Entry> entries = new LinkedHashMap<>();
        String name = null;
        String group = DEFAULT_GROUP;
        URI logo = null;
        Set<URI> guideUrls = new LinkedHashSet<>();
        String tvgId = null;
        String tvgName = null;
        BufferedReader reader = new BufferedReader(input);
        for (String line; (line = reader.readLine()) != null;) {
            line = line.replace("\uFEFF", "").trim();
            if (line.startsWith("#EXT-X-")) return new Playlist(Collections.emptyList(), Collections.emptyList());
            if (line.startsWith("#EXTM3U")) {
                Map<String, String> header = attributes(line);
                for (String key : new String[]{"x-tvg-url", "url-tvg"}) {
                    String value = header.get(key);
                    if (value == null) continue;
                    for (String location : value.split(",\\s*(?=https?://|/)", 4)) {
                        URI epg = httpUri(location.trim(), playlistUri, credentialUri);
                        if (epg != null && guideUrls.size() < 4) guideUrls.add(epg);
                    }
                }
            } else if (line.startsWith("#EXTINF:")) {
                int comma = titleSeparator(line);
                group = DEFAULT_GROUP;
                name = comma < 0 ? null : line.substring(comma + 1).trim();
                logo = null;
                tvgId = null;
                tvgName = null;
                if (comma > 0) {
                    Map<String, String> metadata = attributes(line.substring(0, comma));
                    if (metadata.containsKey("group-title")) group = metadata.get("group-title");
                    String logoUrl = metadata.get("tvg-logo");
                    if (logoUrl != null) logo = httpUri(logoUrl, playlistUri, credentialUri);
                    tvgId = metadata.get("tvg-id");
                    tvgName = metadata.get("tvg-name");
                }
            } else if (name != null && line.startsWith("#EXTGRP:")) {
                String value = line.substring("#EXTGRP:".length()).trim();
                if (!value.isEmpty()) group = value;
            } else if (name != null && !name.isEmpty() && !line.isEmpty() && !line.startsWith("#")) {
                URI url = streamUri(line, playlistUri, credentialUri);
                if (url != null) {
                    String key = group + "\n" + name;
                    Entry entry = entries.get(key);
                    if (entry == null) {
                        entry = new Entry(group, name);
                        entries.put(key, entry);
                    }
                    if (entry.logo == null) entry.logo = logo;
                    if (entry.tvgId == null) entry.tvgId = tvgId;
                    if (entry.tvgName == null) entry.tvgName = tvgName;
                    entry.sources.add(url);
                }
            }
        }

        List<Channel> channels = new ArrayList<>();
        for (Entry entry : entries.values()) {
            channels.add(new Channel(entry.group, entry.name, entry));
        }
        if (!channels.isEmpty() && playlistUri.getPath().endsWith("/playlist.m3u")) {
            guideUrls.add(httpUri("epg.xml", playlistUri, credentialUri));
            guideUrls.add(httpUri("epg.xml.gz", playlistUri, credentialUri));
        }
        return new Playlist(channels, new ArrayList<>(guideUrls));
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

    private static Map<String, String> attributes(String metadata) {
        Map<String, String> result = new LinkedHashMap<>();
        Matcher matcher = ATTRIBUTE.matcher(metadata);
        while (matcher.find()) {
            for (int group = 2; group <= matcher.groupCount(); group++) {
                String value = matcher.group(group);
                if (value != null && !value.trim().isEmpty()) {
                    result.put(matcher.group(1).toLowerCase(Locale.ROOT), value.trim());
                }
            }
        }
        return result;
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

    static boolean sameOrigin(URI first, URI second) {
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
