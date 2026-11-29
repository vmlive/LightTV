package cn.ihoop.lighttv;

import android.util.AtomicFile;

import org.xmlpull.v1.XmlPullParserException;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

final class GuideStore {
    private static final int CACHE_LIMIT = 16 * 1024 * 1024;
    private static final long REFRESH_AGE_MS = 30 * 60 * 1000;
    private static final Object CACHE_LOCK = new Object();
    private final AtomicFile cache;
    private final AtomicFile legacy;

    GuideStore(File directory) {
        cache = new AtomicFile(new File(directory, "programme-guide.v2"));
        legacy = new AtomicFile(new File(directory, "programme-guide.v1"));
    }

    Cached cached(Playlist playlist, long now, long maxAge) {
        synchronized (CACHE_LOCK) {
            Cached indexed = readCache(cache, true, playlist, now, maxAge);
            return indexed == null ? readCache(legacy, false, playlist, now, maxAge) : indexed;
        }
    }

    void refresh(Playlist playlist, PlaylistStore.Refresh refresh) {
        long now = System.currentTimeMillis();
        Cached recent = cached(playlist, now, REFRESH_AGE_MS);
        if (recent != null && recent.epg.timelineAnchor(playlist.channels, now) == now) return;
        for (URI address : playlist.guideUrls) {
            if (!refresh.isActive()) return;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) address.toURL().openConnection();
                connection.setConnectTimeout(1800);
                connection.setReadTimeout(2200);
                connection.setRequestProperty("Accept-Encoding", "gzip");
                refresh.attach(connection);
                try (InputStream input = new RequestInput(connection.getInputStream(), refresh)) {
                    Epg guide = Epg.parse(input, playlist.channels);
                    if (guide.matches(playlist.channels)) {
                        synchronized (CACHE_LOCK) {
                            if (refresh.isActive()) save(address, guide, playlist);
                        }
                        return;
                    }
                }
            } catch (IOException | IllegalArgumentException | XmlPullParserException ignored) {
                // Try another guide source while the app is still out of playback.
            } finally {
                if (connection != null) refresh.disconnect(connection);
            }
        }
    }

    private Cached readCache(AtomicFile file, boolean indexed, Playlist playlist, long now, long maxAge) {
        long age = now - file.getBaseFile().lastModified();
        if (age < 0 || age > maxAge) return null;
        try (DataInputStream input = new DataInputStream(
                new LimitedInput(new BufferedInputStream(file.openRead()), CACHE_LIMIT))) {
            URI source = URI.create(input.readUTF());
            if (!playlist.guideUrls.contains(source)) return null;
            Epg guide = indexed ? readSnapshot(input) : Epg.parse(input, playlist.channels);
            return guide.matches(playlist.channels) ? new Cached(guide, age) : null;
        } catch (IOException | IllegalArgumentException | XmlPullParserException ignored) {
            return null;
        }
    }

    void save(URI source, Epg guide, Playlist playlist) {
        FileOutputStream output = null;
        try {
            List<Playlist.Channel> matched = new ArrayList<>();
            for (Playlist.Channel channel : playlist.channels) {
                if (!guide.forChannel(channel).isEmpty()) matched.add(channel);
            }
            if (matched.isEmpty()) return;
            output = cache.startWrite();
            DataOutputStream data = new DataOutputStream(new BufferedOutputStream(output));
            data.writeUTF(source.toASCIIString());
            data.writeInt(matched.size());
            for (Playlist.Channel channel : matched) {
                data.writeUTF(channel.key);
                List<Epg.Programme> entries = guide.forChannel(channel);
                data.writeInt(entries.size());
                for (Epg.Programme entry : entries) {
                    data.writeLong(entry.start);
                    data.writeLong(entry.end);
                    data.writeUTF(entry.title);
                }
            }
            data.flush();
            cache.finishWrite(output);
        } catch (IOException ignored) {
            if (output != null) cache.failWrite(output);
        }
    }

    private static Epg readSnapshot(DataInputStream input) throws IOException {
        Epg guide = new Epg();
        int channels = PlaylistSnapshot.readCount(input, 100_000);
        for (int i = 0; i < channels; i++) {
            String key = input.readUTF();
            int count = PlaylistSnapshot.readCount(input, 100_000);
            List<Epg.Programme> entries = new ArrayList<>(count);
            for (int j = 0; j < count; j++) {
                entries.add(new Epg.Programme(input.readLong(), input.readLong(), input.readUTF()));
            }
            guide.addCachedChannel(key, entries);
        }
        return guide;
    }

    static final class Cached {
        final Epg epg;
        final long age;

        Cached(Epg epg, long age) {
            this.epg = epg;
            this.age = age;
        }
    }
}
