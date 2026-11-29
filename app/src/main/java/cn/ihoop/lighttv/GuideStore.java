package cn.ihoop.lighttv;

import android.util.AtomicFile;
import android.util.Log;

import org.xmlpull.v1.XmlPullParserException;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

final class GuideStore {
    private static final int CACHE_LIMIT = 16 * 1024 * 1024;
    private static final int DOWNLOAD_LIMIT = 64 * 1024 * 1024;
    private static final long REFRESH_AGE_MS = 30 * 60 * 1000;
    private static final Object CACHE_LOCK = new Object();
    private static final AtomicReference<Listener> OBSERVER = new AtomicReference<>();
    private final AtomicFile cache;
    private final AtomicFile legacy;
    private final File download;

    interface Listener {
        void guideSaved(Cached guide);
    }

    GuideStore(File directory) {
        cache = new AtomicFile(new File(directory, "programme-guide.v2"));
        legacy = new AtomicFile(new File(directory, "programme-guide.v1"));
        download = new File(directory, "programme-guide.download");
    }

    static void observe(Listener listener) {
        OBSERVER.set(listener);
    }

    static void stopObserving(Listener listener) {
        OBSERVER.compareAndSet(listener, null);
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
            boolean received = false;
            try {
                int bytes = receive(address, refresh);
                received = true;
                Log.d("LightTV", "guide received " + bytes + " bytes");
                // Only network reads are cancelled when playback resumes. Finish indexing this file.
                Epg guide;
                try (InputStream input = new FileInputStream(download)) {
                    guide = Epg.parse(input, playlist.channels);
                }
                if (!guide.matches(playlist.channels)) {
                    Log.d("LightTV", "guide parsed with no matching programmes");
                    continue;
                }
                synchronized (CACHE_LOCK) {
                    save(address, guide, playlist);
                }
                Log.d("LightTV", "guide cache saved");
                Listener listener = OBSERVER.get();
                if (listener != null) listener.guideSaved(new Cached(address, guide));
                return;
            } catch (IOException | IllegalArgumentException | XmlPullParserException failure) {
                if (received || refresh.isActive()) {
                    Log.w("LightTV", "guide " + (received ? "index" : "download") + " failed ("
                            + failure.getClass().getSimpleName() + ")");
                } else {
                    Log.d("LightTV", "guide download cancelled before completion");
                }
            } finally {
                if (download.isFile() && !download.delete()) Log.d("LightTV", "guide download cleanup failed");
            }
        }
    }

    private int receive(URI address, PlaylistStore.Request request) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) address.toURL().openConnection();
        connection.setConnectTimeout(1800);
        connection.setReadTimeout(2200);
        connection.setRequestProperty("Accept-Encoding", "gzip");
        request.attach(connection);
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("EPG HTTP error");
            int expected = connection.getContentLength();
            if (expected > DOWNLOAD_LIMIT) throw new IOException("EPG response exceeds size limit");
            try (InputStream input = new LimitedInput(new RequestInput(connection.getInputStream(), request),
                    DOWNLOAD_LIMIT);
                    FileOutputStream output = new FileOutputStream(download)) {
                byte[] buffer = new byte[16384];
                int received = 0;
                while (expected < 0 || received < expected) {
                    int limit = expected < 0 ? buffer.length : Math.min(buffer.length, expected - received);
                    int count = input.read(buffer, 0, limit);
                    if (count < 0) break;
                    output.write(buffer, 0, count);
                    received += count;
                }
                if (expected >= 0 && received != expected) throw new EOFException("Incomplete EPG");
                return received;
            }
        } finally {
            request.disconnect(connection);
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
            return guide.matches(playlist.channels) ? new Cached(source, guide) : null;
        } catch (IOException | IllegalArgumentException | XmlPullParserException ignored) {
            return null;
        }
    }

    private void save(URI source, Epg guide, Playlist playlist) throws IOException {
        FileOutputStream output = null;
        try {
            List<Playlist.Channel> matched = new ArrayList<>();
            for (Playlist.Channel channel : playlist.channels) {
                if (!guide.forChannel(channel).isEmpty()) matched.add(channel);
            }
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
            if (data.size() > CACHE_LIMIT) throw new IOException("EPG index exceeds cache size limit");
            data.flush();
            cache.finishWrite(output);
        } catch (IOException failure) {
            if (output != null) cache.failWrite(output);
            throw failure;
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
        final URI source;
        final Epg epg;

        Cached(URI source, Epg epg) {
            this.source = source;
            this.epg = epg;
        }
    }
}
