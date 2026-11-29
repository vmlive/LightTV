package cn.ihoop.lighttv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.net.URI;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

public final class ServerAddressTest {
    @Test
    public void usesAdvertisedPortAndPlaylistPath() {
        assertEquals("http://192.0.2.10:5140/tv/playlist.m3u",
                ServerAddress.advertised("192.0.2.10", 5140, txt("/tv/playlist.m3u")).toString());
        assertEquals("http://[fd00::1]:8080/playlist.m3u",
                ServerAddress.advertised("fd00::1", 8080, null).toString());
    }

    @Test
    public void restrictsAdvertisedPathToTheResolvedServerAndDiscardsInvalidRecords() {
        for (String path : new String[]{"https://other.example/playlist.m3u", "//other.example/playlist.m3u",
                "/playlist.m3u?r2h-token=broadcast", "/playlist.m3u#fragment", ""}) {
            assertThrows(IllegalArgumentException.class,
                    () -> ServerAddress.advertised("192.0.2.10", 5140, txt(path)));
        }
        assertThrows(IllegalArgumentException.class, () -> ServerAddress.advertised("192.0.2.10", 0, null));
    }

    @Test
    public void manualHostUses5140AndAllowsExplicitPorts() {
        assertEquals("http://192.0.2.10:5140/playlist.m3u", ServerAddress.entered(" 192.0.2.10 ", "").toString());
        assertEquals("http://tv.home.arpa:8020/playlist.m3u", ServerAddress.entered("tv.home.arpa:8020", "").toString());
        assertEquals("http://[fd00::1]:5140/playlist.m3u", ServerAddress.entered("[fd00::1]", "").toString());
    }

    @Test
    public void preservesFullUrlAndEncodesOnlyTheSeparateToken() {
        String full = "https://tv.example/tv/list%20hd.m3u?quality=4k%2B&token=keep&R2H-TOKEN=old";
        assertEquals(full, ServerAddress.entered(full, "").toString());
        assertEquals("https://tv.example/tv/list%20hd.m3u?quality=4k%2B&token=keep&r2h-token=a%20%26b",
                ServerAddress.entered(full, "a &b").toString());
        assertEquals("https://tv.example/tv/list%20hd.m3u?quality=4k%2B&token=keep",
                ServerAddress.withoutToken(URI.create(full)));
    }

    @Test
    public void rejectsInvalidManualUrls() {
        for (String address : new String[]{"", "ftp://tv.example/list.m3u", "http://user@tv.example/",
                "tv.example:", "tv.example:65536", "http://tv.example/#fragment"}) {
            assertThrows(IllegalArgumentException.class, () -> ServerAddress.entered(address, ""));
        }
    }

    private static byte[] txt(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
