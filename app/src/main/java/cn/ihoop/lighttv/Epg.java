package cn.ihoop.lighttv;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

final class Epg {
    static final Epg EMPTY = new Epg();
    private static final long HOUR = 3600000L;
    private static final Pattern TIME = Pattern.compile(
            "^(\\d{14}|\\d{12})\\s*(?:(Z)|([+-]\\d{2}):?(\\d{2}))?$");
    private static final Pattern SUFFIX = Pattern.compile("(?:超高清|高清|标清|fhd|uhd|hd|频道)$");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}+]");
    private final Map<String, List<Programme>> programmes = new HashMap<>();
    private final Map<String, String> displayNames = new HashMap<>();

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
        List<Programme> list = programmes.get(channel.tvgId);
        if (list == null) list = programmes.get(displayNames.get(normalize(channel.tvgId)));
        if (list == null) list = programmes.get(displayNames.get(normalize(channel.tvgName)));
        if (list == null) list = programmes.get(displayNames.get(normalize(channel.name)));
        return list == null ? Collections.emptyList() : list;
    }

    private static String normalize(String name) {
        if (name == null) return "";
        String key = SEPARATORS.matcher(name.toLowerCase(Locale.ROOT)).replaceAll("");
        String shortened = SUFFIX.matcher(key).replaceFirst("");
        return shortened.isEmpty() ? key : shortened;
    }

    boolean hasProgrammes() {
        return !programmes.isEmpty();
    }

    boolean matches(List<Playlist.Channel> channels) {
        for (Playlist.Channel channel : channels) {
            if (!forChannel(channel).isEmpty()) return true;
        }
        return false;
    }

    static Epg parse(InputStream input, long now) throws IOException, XmlPullParserException {
        BufferedInputStream buffer = new BufferedInputStream(input);
        buffer.mark(2);
        boolean gzip = buffer.read() == 0x1f && buffer.read() == 0x8b;
        buffer.reset();
        try (InputStream xml = new LimitedInput(gzip ? new GZIPInputStream(buffer) : buffer, 64 * 1024 * 1024)) {
            return readXml(xml, now);
        }
    }

    private static Epg readXml(InputStream input, long now) throws XmlPullParserException, IOException {
        XmlPullParser parser = XmlPullParserFactory.newInstance().newPullParser();
        if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        }
        parser.setInput(input, null);
        if (parser.nextTag() != XmlPullParser.START_TAG || !"tv".equals(parser.getName())) {
            throw new IOException("Expected XMLTV");
        }

        Epg guide = new Epg();
        SimpleDateFormat time = new SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ROOT);
        time.setLenient(false);
        for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            if (event != XmlPullParser.START_TAG || parser.getDepth() != 2) continue;
            if ("channel".equals(parser.getName())) {
                String id = parser.getAttributeValue(null, "id");
                if (id != null) {
                    while (parser.next() != XmlPullParser.END_DOCUMENT && parser.getDepth() >= 3) {
                        if (parser.getEventType() == XmlPullParser.START_TAG && parser.getDepth() == 3
                                && "display-name".equals(parser.getName())) {
                            String alias = normalize(parser.nextText());
                            if (!alias.isEmpty() && !guide.displayNames.containsKey(alias)) {
                                guide.displayNames.put(alias, id);
                            }
                        }
                    }
                }
            } else if ("programme".equals(parser.getName())) {
                String id = parser.getAttributeValue(null, "channel");
                long start = readTime(time, parser.getAttributeValue(null, "start"));
                long end = readTime(time, parser.getAttributeValue(null, "stop"));
                if (id == null || start <= 0 || (end <= start ? start + HOUR : end) < now - 12 * HOUR
                        || start > now + 36 * HOUR) continue;
                String title = null;
                while (parser.next() != XmlPullParser.END_DOCUMENT && parser.getDepth() >= 3) {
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
            if (!alias.isEmpty() && !guide.displayNames.containsKey(alias)) guide.displayNames.put(alias, id);
        }
        return guide;
    }

    private static long readTime(SimpleDateFormat format, String value) {
        if (value == null) return -1;
        Matcher match = TIME.matcher(value.trim());
        if (!match.matches()) return -1;
        String date = match.group(1);
        if (date.length() == 12) date += "00";
        String zone = match.group(3) == null ? "+0000" : match.group(3) + match.group(4);
        String timestamp = date + " " + zone;
        ParsePosition parsed = new ParsePosition(0);
        Date instant = format.parse(timestamp, parsed);
        return instant != null && parsed.getIndex() == timestamp.length() ? instant.getTime() : -1;
    }
}
