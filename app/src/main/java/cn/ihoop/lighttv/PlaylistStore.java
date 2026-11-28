package cn.ihoop.lighttv;

import android.util.AtomicFile;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

final class PlaylistStore {
    private static final int MAX_SIZE = 8 * 1024 * 1024;
    private final AtomicFile cache;
    private final AtomicFile legacy;
    private final URI configured;

    PlaylistStore(File directory, URI configured) {
        cache = new AtomicFile(new File(directory, "channel-list.v2"));
        legacy = new AtomicFile(new File(directory, "channel-list.v1"));
        this.configured = configured;
    }

    Playlist cached() {
        Playlist snapshot = readCache(cache, true);
        return snapshot == null ? readCache(legacy, false) : snapshot;
    }

    private Playlist readCache(AtomicFile file, boolean structured) {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(file.openRead()))) {
            if (!configured.toASCIIString().equals(input.readUTF())) return null;
            Playlist playlist = structured
                    ? PlaylistSnapshot.read(new DataInputStream(new LimitedInput(input, 2 * MAX_SIZE)))
                    : parse(new LimitedInput(input, MAX_SIZE), URI.create(input.readUTF()));
            return playlist.channels.isEmpty() ? null : playlist;
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }

    Playlist fetch() throws IOException {
        HttpURLConnection connection = (HttpURLConnection) configured.toURL().openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(8000);
        try (InputStream input = new LimitedInput(connection.getInputStream(), MAX_SIZE)) {
            return parse(input, URI.create(connection.getURL().toString()));
        } finally {
            connection.disconnect();
        }
    }

    private Playlist parse(InputStream input, URI resolved) throws IOException {
        return Playlist.parse(new InputStreamReader(input, StandardCharsets.UTF_8), resolved, configured);
    }

    void save(Playlist playlist) {
        if (playlist.channels.isEmpty()) return;
        FileOutputStream output = null;
        try {
            output = cache.startWrite();
            DataOutputStream data = new DataOutputStream(new BufferedOutputStream(output));
            data.writeUTF(configured.toASCIIString());
            PlaylistSnapshot.write(data, playlist);
            data.flush();
            cache.finishWrite(output);
        } catch (IOException ignored) {
            if (output != null) cache.failWrite(output);
        }
    }

    void migrateIfNeeded(Playlist playlist) {
        if (!cache.getBaseFile().isFile()) save(playlist);
    }
}
