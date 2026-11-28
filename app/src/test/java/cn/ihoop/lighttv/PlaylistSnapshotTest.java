package cn.ihoop.lighttv;

import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.StringReader;
import java.net.URI;

import org.junit.Test;

public final class PlaylistSnapshotTest {
    @Test
    public void restoresChannelOrderMetadataAndResolvedSourcesWithoutParsingM3uAgain() throws Exception {
        URI address = URI.create("http://tv.example/playlist.m3u?r2h-token=test");
        Playlist playlist = Playlist.parse(new StringReader(
                "#EXTM3U x-tvg-url=\"guide.xml.gz\"\n"
                + "#EXTINF:-1 group-title=\"新闻\" tvg-id=\"1\" tvg-name=\"频道一\" tvg-logo=\"one.png\",频道一\n"
                + "/one.ts?fcc=example\n/one-backup.ts\n#EXTINF:-1,频道二\n/two.ts\n"),
                address, address);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PlaylistSnapshot.write(new DataOutputStream(bytes), playlist);
        Playlist restored = PlaylistSnapshot.read(new DataInputStream(
                new ByteArrayInputStream(bytes.toByteArray())));
        assertEquals(playlist.channels, restored.channels);
        assertEquals(playlist.guideUrls, restored.guideUrls);
        assertEquals(0, restored.indexOf("新闻\n频道一"));
    }
}
