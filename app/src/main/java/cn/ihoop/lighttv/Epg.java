package cn.ihoop.lighttv;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.text.ParsePosition;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

final class Epg {
    static final Epg EMPTY = new Epg();
    private static final long HOUR = 3600000L;
    private static final Pattern TIME = Pattern.compile(
            "^(\\d{14}|\\d{12})\\s*(?:Z|([+-]\\d{2}):?(\\d{2}))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ISO_TIME = Pattern.compile(
            "^(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2})(?::(\\d{2})(?:[.,]\\d+)?)?"
                    + "\\s*(?:Z|([+-]\\d{2}):?(\\d{2}))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUFFIX = Pattern.compile("(?:(?:超高清|高清|标清|fhd|uhd|hd|频道))+$");
    private static final Pattern DOMAIN = Pattern.compile("\\.(?:cn|china)$");
    private static final Pattern NUMBER = Pattern.compile("[0-9]+");
    private static final Pattern CCTV_FIVE_PLUS = Pattern.compile("^(?:cctv|央视|中央电视台)0?5(?:plus|p)(?:体育赛事)?$");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}+]");
    private static final Pattern CCTV = Pattern.compile("^(?:cctv|央视|中央电视台)0?(1[0-7]|[1-9])(?:台)?(\\+?)"
            + "(综合|财经|综艺|中文国际|国际|体育赛事|体育|电影|国防军事|军事|电视剧|"
            + "纪录|记录|科教|戏曲|社会与法|新闻|少儿|音乐|奥林匹克|奥运|农业农村)?$");
    private final Map<String, List<Programme>> programmes = new HashMap<>();
    private final Map<String, List<Programme>> channelSnapshot = new HashMap<>();
    private final Map<String, List<String>> aliases = new HashMap<>();
    private final Set<String> namedIds = new HashSet<>();
    private final List<String> sampleNames = new ArrayList<>();
    private final List<String> sampleIds = new ArrayList<>();
    private boolean unmatched;

    static final class Programme {
        final long start;
        final long end;
        final String title;

        Programme(long start, long end, String title) {
            this.start = start;
            this.end = end;
            this.title = title;
        }

        boolean isOnAir(long now) {
            return start <= now && now < end;
        }
    }

    List<Programme> forChannel(Playlist.Channel channel) {
        List<Programme> indexed = channelSnapshot.get(channel.key);
        if (indexed != null) return indexed;
        boolean numeric = channel.tvgId != null && NUMBER.matcher(channel.tvgId).matches();
        List<Programme> list = numeric ? null : programmes.get(channel.tvgId);
        if (list == null && !numeric) list = byName(channel.tvgId);
        if (list == null) list = byName(channel.tvgName);
        if (list == null) list = byName(channel.name);
        // Numeric IDs in exported IPTV lists are often local numbering.
        if (list == null && numeric && !namedIds.contains(channel.tvgId)) {
            list = programmes.get(channel.tvgId);
        }
        return list == null ? Collections.emptyList() : list;
    }

    private List<Programme> byName(String name) {
        List<String> candidates = aliases.get(normalize(name));
        if (candidates == null) return null;
        for (String id : candidates) {
            List<Programme> entries = programmes.get(id);
            if (entries != null) return entries;
        }
        return null;
    }

    private void addAlias(String alias, String id) {
        if (alias.isEmpty()) return;
        List<String> candidates = aliases.get(alias);
        if (candidates == null) {
            candidates = new ArrayList<>();
            aliases.put(alias, candidates);
        }
        if (!candidates.contains(id)) candidates.add(id);
    }

    private static String normalize(String name) {
        if (name == null) return "";
        String key = Normalizer.normalize(name, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
        key = DOMAIN.matcher(key).replaceFirst("");
        key = SEPARATORS.matcher(key).replaceAll("");
        String shortened = SUFFIX.matcher(key).replaceFirst("");
        if (!shortened.isEmpty()) key = shortened;
        if (key.matches("^(?:cctv|央视|中央电视台)4k(?:超高清)?$")) return "cctv4k";
        if (key.matches("^(?:cgtn|中国国际电视台)(?:新闻)?(?:英语|英文)?$")) return "cgtn";
        if (key.matches("^(?:cctv|央视|中央电视台)体育赛事$")
                || CCTV_FIVE_PLUS.matcher(key).matches()) return "cctv5+";
        Matcher cctv = CCTV.matcher(key);
        if (!cctv.matches()) return key;
        String number = cctv.group(1);
        String plus = "5".equals(number) && "体育赛事".equals(cctv.group(3)) ? "+" : cctv.group(2);
        return "cctv" + number + plus;
    }

    boolean hasProgrammes() {
        return unmatched || !programmes.isEmpty() || !channelSnapshot.isEmpty();
    }

    void addCachedChannel(String key, List<Programme> entries) {
        channelSnapshot.put(key, entries);
    }

    String identitySample() {
        StringBuilder text = new StringBuilder();
        for (String value : sampleNames.isEmpty() ? sampleIds : sampleNames) {
            if (text.length() > 0) text.append("、");
            text.append(value);
        }
        return text.toString();
    }

    private static void recordSample(List<String> samples, String value) {
        if (samples.size() == 3 || value == null) return;
        String label = value.replaceAll("[\\p{Cntrl}\\p{Cf}]", "").trim();
        if (label.contains("://") || label.contains("?") || label.contains("@")) return;
        if (label.length() > 20) label = label.substring(0, 19) + "…";
        if (!label.isEmpty() && !samples.contains(label)) samples.add(label);
    }

    boolean matches(List<Playlist.Channel> channels) {
        for (Playlist.Channel channel : channels) {
            if (!forChannel(channel).isEmpty()) return true;
        }
        return false;
    }

    long timelineAnchor(List<Playlist.Channel> channels, long now) {
        long distance = Long.MAX_VALUE;
        long anchor = now;
        for (Playlist.Channel channel : channels) {
            for (Programme programme : forChannel(channel)) {
                if (programme.end > now && programme.start < now + HOUR) return now;
                long gap = programme.end <= now ? now - programme.end : programme.start - now;
                if (gap < distance) {
                    distance = gap;
                    anchor = programme.end <= now
                            ? Math.max(programme.start, programme.end - HOUR / 2) : programme.start;
                }
            }
        }
        return anchor;
    }

    static Epg parse(InputStream input, List<Playlist.Channel> channels)
            throws IOException, XmlPullParserException {
        BufferedInputStream buffer = new BufferedInputStream(input);
        buffer.mark(2);
        boolean gzip = buffer.read() == 0x1f && buffer.read() == 0x8b;
        buffer.reset();
        try (InputStream xml = new LimitedInput(gzip ? new GZIPInputStream(buffer) : buffer, 64 * 1024 * 1024)) {
            return readXml(xml, channels);
        }
    }

    private static Epg readXml(InputStream input, List<Playlist.Channel> channels)
            throws XmlPullParserException, IOException {
        XmlPullParser parser = XmlPullParserFactory.newInstance().newPullParser();
        if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        }
        parser.setInput(input, null);
        if (parser.nextTag() != XmlPullParser.START_TAG || !"tv".equals(parser.getName())) {
            throw new IOException("Expected XMLTV");
        }

        Epg guide = new Epg();
        Set<String> wanted = new HashSet<>();
        for (Playlist.Channel channel : channels) {
            wanted.add(normalize(channel.tvgId));
            wanted.add(normalize(channel.tvgName));
            wanted.add(normalize(channel.name));
        }
        wanted.remove("");
        Set<String> accepted = new HashSet<>();
        Set<String> unrelated = new HashSet<>();
        SimpleDateFormat time = new SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ROOT);
        time.setLenient(false);
        for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (event != XmlPullParser.START_TAG || parser.getDepth() != 2) continue;
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if ("channel".equals(parser.getName())) {
                String id = parser.getAttributeValue(null, "id");
                if (id != null) {
                    while (nextInsideEntry(parser)) {
                        if (parser.getEventType() == XmlPullParser.START_TAG && parser.getDepth() == 3
                                && "display-name".equals(parser.getName())) {
                            String label = parser.nextText();
                            recordSample(guide.sampleNames, label);
                            String alias = normalize(label);
                            if (!alias.isEmpty() && !alias.equals(normalize(id))) guide.namedIds.add(id);
                            guide.addAlias(alias, id);
                            if (wanted.contains(alias)) accepted.add(id);
                        }
                    }
                }
            } else if ("programme".equals(parser.getName())) {
                String id = parser.getAttributeValue(null, "channel");
                recordSample(guide.sampleIds, id);
                if (id == null || unrelated.contains(id)) continue;
                if (!accepted.contains(id) && !wanted.contains(normalize(id))) {
                    unrelated.add(id);
                    guide.unmatched = true;
                    continue;
                }
                accepted.add(id);
                long start = readTime(time, parser.getAttributeValue(null, "start"));
                long end = readTime(time, parser.getAttributeValue(null, "stop"));
                if (start <= 0) continue;
                String title = null;
                while (nextInsideEntry(parser)) {
                    if (title == null && parser.getEventType() == XmlPullParser.START_TAG
                            && parser.getDepth() == 3 && "title".equals(parser.getName())) {
                        title = parser.nextText().trim();
                    }
                }
                if (title != null && !title.isEmpty()) {
                    List<Programme> entries = guide.programmes.get(id);
                    if (entries == null) {
                        entries = new ArrayList<>();
                        guide.programmes.put(id, entries);
                    }
                    entries.add(new Programme(start, end, title));
                }
            }
        }
        for (List<Programme> entries : guide.programmes.values()) {
            Collections.sort(entries, (first, second) -> Long.compare(first.start, second.start));
            for (int index = 0; index < entries.size(); index++) {
                Programme current = entries.get(index);
                if (current.end > current.start) continue;
                long end = current.start + HOUR / 2;
                if (index + 1 < entries.size() && entries.get(index + 1).start > current.start) {
                    end = entries.get(index + 1).start;
                }
                entries.set(index, new Programme(current.start, end, current.title));
            }
        }
        for (String id : guide.programmes.keySet()) {
            String alias = normalize(id);
            guide.addAlias(alias, id);
        }
        return guide;
    }

    private static boolean nextInsideEntry(XmlPullParser parser)
            throws XmlPullParserException, IOException {
        int event = parser.next();
        return event != XmlPullParser.END_DOCUMENT
                && !(event == XmlPullParser.END_TAG && parser.getDepth() == 2);
    }

    private static long readTime(SimpleDateFormat format, String value) {
        if (value == null) return -1;
        String compact = value.trim();
        Matcher match = TIME.matcher(compact);
        String date;
        String zone;
        if (match.matches()) {
            date = match.group(1);
            if (date.length() == 12) date += "00";
            zone = match.group(2) == null ? "+0000" : match.group(2) + match.group(3);
        } else {
            Matcher iso = ISO_TIME.matcher(compact);
            if (!iso.matches()) return -1;
            date = iso.group(1) + iso.group(2) + iso.group(3) + iso.group(4) + iso.group(5)
                    + (iso.group(6) == null ? "00" : iso.group(6));
            zone = iso.group(7) == null ? "+0000" : iso.group(7) + iso.group(8);
        }
        String timestamp = date + " " + zone;
        ParsePosition parsed = new ParsePosition(0);
        Date instant = format.parse(timestamp, parsed);
        return instant != null && parsed.getIndex() == timestamp.length() ? instant.getTime() : -1;
    }
}
