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
        Playlist playlist = playlist("#EXTM3U x-tvg-url=\"epg.xml.gz\"\n"
                + "#EXTINF:-1 tvg-id=\"news\",有 ID 的频道\n/news.ts\n"
                + "#EXTINF:-1 tvg-name=\"新闻频道\",名称匹配\n/alias.ts\n"
                + "#EXTINF:-1,新闻频道\n/title.ts\n"
                + "#EXTINF:-1,无节目频道\n/empty.ts\n");
        Epg guide = Epg.parse(new ByteArrayInputStream(data.toByteArray()), playlist.channels);
        assertEquals("http://tv.example:5140/epg.xml.gz?r2h-token=test", playlist.guideUrls.get(0).toString());
        List<Epg.Programme> entries = guide.forChannel(playlist.channels.get(0));
        assertEquals(3, entries.size());
        assertEquals("过期节目", entries.get(0).title);
        assertEquals(NOON, guide.timelineAnchor(playlist.channels, NOON));
        assertEquals("新闻 & 直播", entries.get(1).title);
        assertTrue(entries.get(1).isOnAir(NOON));
        assertFalse(entries.get(2).isOnAir(NOON));
        assertEquals(entries, guide.forChannel(playlist.channels.get(1)));
        assertEquals(entries, guide.forChannel(playlist.channels.get(2)));
        assertTrue(guide.forChannel(playlist.channels.get(3)).isEmpty());
    }

    @Test
    public void readsPlainXmlAndKeepsPrivateTokenOnConfiguredOrigin() throws Exception {
        Playlist playlist = playlist("#EXTM3U url-tvg=\"https://guide.example/guide.xml\"\n"
                + "#EXTINF:-1 tvg-id=\"news\",新闻\n/news.ts\n");
        assertEquals("https://guide.example/guide.xml", playlist.guideUrls.get(0).toString());
        String xml = "<tv><programme channel='news' start='202611280345' stop='202611280500'>"
                + "<title>新闻</title></programme></tv>";
        Epg guide = Epg.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), playlist.channels);
        assertTrue(guide.forChannel(playlist.channels.get(0)).get(0).isOnAir(NOON));
    }

    @Test
    public void matchesCctvAliasesAndInfersMissingStopFromNextProgramme() throws Exception {
        Playlist playlist = playlist("#EXTM3U x-tvg-url=\"https://one.example/tv.xml, https://two.example/tv.xml.gz\"\n"
                + "#EXTINF:-1,CCTV-5高清\n/normal.ts\n"
                + "#EXTINF:-1,CCTV-5+ 高清\n/plus.ts\n");
        assertEquals("https://two.example/tv.xml.gz", playlist.guideUrls.get(1).toString());
        assertEquals("http://tv.example:5140/epg.xml?r2h-token=test", playlist.guideUrls.get(2).toString());
        assertEquals("http://tv.example:5140/epg.xml.gz?r2h-token=test", playlist.guideUrls.get(3).toString());
        String xml = "<tv><programme channel='CCTV5' start='20261128113000+08:00'>"
                + "<title>体育新闻</title></programme>"
                + "<programme channel='CCTV5' start='20261128130000 +0800' stop='20261128140000 +0800'>"
                + "<title>比赛</title></programme>"
                + "<programme channel='CCTV5+' start='20261128034500Z' stop='20261128050000Z'>"
                + "<title>体育赛事</title></programme></tv>";
        Epg guide = Epg.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), playlist.channels);
        List<Epg.Programme> normal = guide.forChannel(playlist.channels.get(0));
        assertEquals(2, normal.size());
        assertTrue(normal.get(0).isOnAir(NOON));
        assertEquals(normal.get(1).start, normal.get(0).end);
        assertEquals("体育赛事", guide.forChannel(playlist.channels.get(1)).get(0).title);
    }

    @Test
    public void keepsNearestDateWhenServerGuideHasNoProgrammeToday() throws Exception {
        Playlist playlist = playlist("#EXTM3U\n#EXTINF:-1,CCTV-5 体育高清\n/sports.ts\n");
        String xml = "<tv><programme channel='cctv5.cn' start='2026-11-27T11:30:00.000+08:00'"
                + " stop='2026-11-27T12:30:00+08:00'><title>体育</title></programme></tv>";
        Epg guide = Epg.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), playlist.channels);
        Epg.Programme programme = guide.forChannel(playlist.channels.get(0)).get(0);
        long anchor = guide.timelineAnchor(playlist.channels, NOON);
        assertEquals(NOON - 24 * 60 * 60 * 1000L, anchor);
        assertTrue(programme.isOnAir(anchor));
        assertFalse(programme.isOnAir(NOON));
    }

    @Test
    public void matchesPlaylistSubsetAgainstFullGuideWithDifferentNumbering() throws Exception {
        Playlist list = playlist("#EXTM3U\n"
                + "#EXTINF:-1 tvg-id=\"1\" tvg-name=\"CCTV-1高清\",CCTV-1高清\n/one.ts\n"
                + "#EXTINF:-1 tvg-id=\"5\" tvg-name=\"CCTV-5高清\",CCTV-5高清\n/five.ts\n"
                + "#EXTINF:-1 tvg-id=\"18\" tvg-name=\"CCTV-5+高清\",CCTV-5+高清\n/plus.ts\n"
                + "#EXTINF:-1 tvg-id=\"265\" tvg-name=\"CCTV-16超高清\",CCTV-16超高清\n/sixteen.ts\n"
                + "#EXTINF:-1 tvg-id=\"558\" tvg-name=\"CCTV-4K超高清\",CCTV-4K超高清\n/uhd.ts\n"
                + "#EXTINF:-1 tvg-id=\"19\" tvg-name=\"CGTN\",CGTN\n/cgtn.ts\n"
                + "#EXTINF:-1 tvg-id=\"20\",未收录频道\n/missing.ts\n");
        String xml = "<tv><channel id='1'><display-name>山东卫视</display-name></channel>"
                + "<channel id='20'><display-name>北京卫视</display-name></channel>"
                + "<channel id='main'><display-name>中央电视台１台（综合）</display-name></channel>"
                + "<channel id='plus'><display-name>央视体育赛事频道</display-name></channel>"
                + "<channel id='empty'><display-name>CCTV-16 奥林匹克</display-name></channel>"
                + "<channel id='olympic'><display-name>CCTV-16 奥林匹克</display-name></channel>"
                + "<channel id='english'><display-name>CGTN 英文</display-name></channel>"
                + programme("1", "无关节目") + programme("20", "同号其他频道")
                + programme("main", "综合节目") + programme("CCTV5HD.cn", "体育节目")
                + programme("plus", "赛事节目") + programme("olympic", "奥运节目")
                + programme("央视４ＫＵＨＤ", "超高清节目") + programme("english", "国际新闻") + "</tv>";
        Epg guide = Epg.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), list.channels);
        String[] expected = {"综合节目", "体育节目", "赛事节目", "奥运节目", "超高清节目", "国际新闻"};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], guide.forChannel(list.channels.get(i)).get(0).title);
        }
        assertTrue(guide.forChannel(list.channels.get(6)).isEmpty());
    }

    private static String programme(String channel, String title) {
        return "<programme channel='" + channel + "' start='20261128113000 +0800'"
                + " stop='20261128133000 +0800'><title>" + title + "</title></programme>";
    }

    @Test
    public void showsSourceNamesForUnmatchedGuidesAndAcceptsPlusAlias() throws Exception {
        Playlist list = playlist("#EXTM3U\n#EXTINF:-1,CCTV-5+高清\n/plus.ts\n");
        String xml = "<tv><channel id='other'><display-name>地方频道</display-name></channel>"
                + programme("other", "其他节目") + "</tv>";
        Epg guide = Epg.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), list.channels);
        assertFalse(guide.matches(list.channels));
        assertEquals("地方频道", guide.identitySample());
        String matching = "<tv>" + programme("CCTV5PLUS", "赛事直播") + "</tv>";
        Epg result = Epg.parse(new ByteArrayInputStream(matching.getBytes(StandardCharsets.UTF_8)),
                list.channels);
        assertEquals("赛事直播", result.forChannel(list.channels.get(0)).get(0).title);
    }

    @Test
    public void readsIndentedXmltvChannelNamesAndProgrammeTitles() throws Exception {
        Playlist list = playlist("#EXTM3U\n#EXTINF:-1 tvg-id=\"18\",CCTV-5+高清\n/plus.ts\n");
        String xml = "<tv>\n"
                + "  <channel id='other-number'>\n"
                + "    <display-name lang='zh'>CCTV-5+高清</display-name>\n"
                + "  </channel>\n"
                + "  <programme channel='other-number' start='20261128113000 +0800' stop='20261128133000 +0800'>\n"
                + "    <title lang='zh'>赛事直播</title>\n"
                + "  </programme>\n"
                + "</tv>";
        Epg guide = Epg.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), list.channels);
        assertEquals("赛事直播", guide.forChannel(list.channels.get(0)).get(0).title);
    }

    private static Playlist playlist(String input) throws Exception {
        return Playlist.parse(new StringReader(input), LIST, LIST);
    }
}
