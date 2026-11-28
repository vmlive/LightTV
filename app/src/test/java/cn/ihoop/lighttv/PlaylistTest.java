package cn.ihoop.lighttv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.util.List;

import org.junit.Test;

public final class PlaylistTest {
    private static final URI CONFIGURED = URI.create(
            "http://tv.example:5140/iptv/playlist.m3u?r2h-token=test%26value");

    @Test
    public void groupsChannelsAndCombinesRtp2httpSources() throws Exception {
        List<Playlist.Channel> channels = parse(
                "\uFEFF#EXTM3U\n"
                + "#EXTINF:-1 group-title=\"本地,卫视\", 新闻,HD\n"
                + "/rtp/239.0.0.1:5000$高清\n"
                + "/rtp/239.0.0.2:5000?fcc=192.0.2.5:5000$备用\n"
                + "#EXTINF:-1 group-title=\"本地,卫视\", 新闻,HD\n"
                + "/rtp/239.0.0.1:5000\n"
                + "#EXTINF:-1,电影\n"
                + "#EXTGRP:影视\n"
                + "streams/movie.m3u8\n",
                CONFIGURED);
        assertEquals(2, channels.size());
        assertEquals("本地,卫视", channels.get(0).group);
        assertEquals("新闻,HD", channels.get(0).name);
        assertEquals(2, channels.get(0).sources.size());
        assertEquals("http://tv.example:5140/rtp/239.0.0.1:5000?r2h-token=test%26value",
                channels.get(0).sources.get(0).toString());
        assertEquals("fcc=192.0.2.5:5000&r2h-token=test%26value",
                channels.get(0).sources.get(1).getRawQuery());
        assertEquals("影视", channels.get(1).group);
        assertEquals("/iptv/streams/movie.m3u8", channels.get(1).sources.get(0).getPath());
    }

    @Test
    public void preservesSourceCredentialAndKeepsTokenOnConfiguredOrigin() throws Exception {
        List<URI> sources = parse("#EXTINF:-1,新闻\n"
                + "http://tv.example:5140/s?R2H-TOKEN=override\n"
                + "http://tv.example:5141/s\n"
                + "https://other.example/s.m3u8\n", CONFIGURED).get(0).sources;
        assertEquals("R2H-TOKEN=override", sources.get(0).getRawQuery());
        assertEquals("http://tv.example:5141/s", sources.get(1).toString());
        assertEquals("https://other.example/s.m3u8", sources.get(2).toString());
    }

    @Test
    public void resolvesRedirectedPlaylistWithoutForwardingTokenToNewOrigin() throws Exception {
        String playlist = "#EXTINF:-1,新闻\nstream.ts#live\n";
        List<URI> sameOrigin = parse(playlist,
                URI.create("http://tv.example:5140/moved/playlist.m3u")).get(0).sources;
        assertEquals("http://tv.example:5140/moved/stream.ts?r2h-token=test%26value#live",
                sameOrigin.get(0).toString());
        assertEquals("https://other.example/moved/stream.ts#live", parse(playlist,
                URI.create("https://other.example/moved/playlist.m3u")).get(0).sources.get(0).toString());
    }

    @Test
    public void rejectsNonHttpStreamsAndInvalidUrls() throws Exception {
        assertTrue(parse("#EXTINF:-1,坏源\nrtp://239.0.0.1:5000\n"
                + "http://%bad/\nhttp://user@tv.example:5140/s\n", CONFIGURED).isEmpty());
    }

    @Test
    public void rejectsHlsSegmentPlaylistAsChannelList() throws Exception {
        assertTrue(parse("#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,片段\npart.ts\n",
                CONFIGURED).isEmpty());
    }

    private static List<Playlist.Channel> parse(String playlist, URI responseUri)
            throws IOException {
        return Playlist.parse(new StringReader(playlist), responseUri, CONFIGURED);
    }
}
