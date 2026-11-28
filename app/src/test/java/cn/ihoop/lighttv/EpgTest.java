package cn.ihoop.lighttv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import org.junit.Test;

public final class EpgTest {
    // 2026-11-28 12:00 in UTC+08:00.
    private static final long NOON = 1795838400000L;
    private static final URI LIST = URI.create("http://tv.example:5140/playlist.m3u?r2h-token=test");

    @Test
    public void loadsGzippedXmltvAndMatchesIdsAndDisplayNames() throws Exception {
        String xml = "<?xml version='1.0' encoding='UTF-8'?>"
                + "<!DOCTYPE tv SYSTEM 'http://invalid.example/xmltv.dtd'>"
                + "<tv><channel id='news'><display-name>新闻频道</display-name></channel>"
                + "<programme channel='news' start='20261128130000 +0800' stop='20261128140000 +0800'>"
                + "<title>午后新闻</title></programme>"
                + "<programme channel='news' start='20261128113000 +0800' stop='20261128130000 +0800'>"
                + "<title>新闻 &amp; 直播</title></programme>"
                + "<programme channel='news' start='20261101010000 +0800' stop='20261101020000 +0800'>"
                + "<title>过期节目</title></programme></tv>";
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try (GZIPOutputStream zipped = new GZIPOutputStream(data)) {
            zipped.write(xml.getBytes(StandardCharsets.UTF_8));
        }
        Epg guide = Epg.parse(new ByteArrayInputStream(data.toByteArray()), NOON);
        Playlist playlist = playlist("#EXTM3U x-tvg-url=\"epg.xml.gz\"\n"
                + "#EXTINF:-1 tvg-id=\"news\",有 ID 的频道\n/news.ts\n"
                + "#EXTINF:-1 tvg-name=\"新闻频道\",名称匹配\n/alias.ts\n"
                + "#EXTINF:-1,新闻频道\n/title.ts\n"
                + "#EXTINF:-1,无节目频道\n/empty.ts\n");
        assertEquals("http://tv.example:5140/epg.xml.gz?r2h-token=test", playlist.epg.toString());
        List<Epg.Programme> entries = guide.forChannel(playlist.channels.get(0));
        assertEquals(2, entries.size());
        assertEquals("新闻 & 直播", entries.get(0).title);
        assertTrue(entries.get(0).isOnAir(NOON));
        assertFalse(entries.get(1).isOnAir(NOON));
        assertEquals(entries, guide.forChannel(playlist.channels.get(1)));
        assertEquals(entries, guide.forChannel(playlist.channels.get(2)));
        assertTrue(guide.forChannel(playlist.channels.get(3)).isEmpty());
    }

    @Test
    public void readsPlainXmlAndKeepsPrivateTokenOnConfiguredOrigin() throws Exception {
        Playlist playlist = playlist("#EXTM3U url-tvg=\"https://guide.example/guide.xml\"\n"
                + "#EXTINF:-1 tvg-id=\"news\",新闻\n/news.ts\n");
        assertEquals("https://guide.example/guide.xml", playlist.epg.toString());
        String xml = "<tv><programme channel='news' start='202611280345' stop='202611280500'>"
                + "<title>新闻</title></programme></tv>";
        Epg guide = Epg.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), NOON);
        assertTrue(guide.forChannel(playlist.channels.get(0)).get(0).isOnAir(NOON));
    }

    private static Playlist playlist(String input) throws Exception {
        return Playlist.parse(new StringReader(input), LIST, LIST);
    }
}
