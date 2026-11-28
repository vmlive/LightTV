package cn.ihoop.lighttv;

import android.util.AtomicFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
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
    private static final long CACHE_MAX_AGE_MS = 15 * 60 * 1000;
    private static final int MAX_SIZE = 8 * 1024 * 1024;
    private final AtomicFile cache;
    private final URI configured;

    PlaylistStore(File cacheDirectory, URI configured) {
        this.cache = new AtomicFile(new File(cacheDirectory, "channel-list.v1"));
        this.configured = configured;
    }

    Playlist cached() {
        long age = System.currentTimeMillis() - cache.getBaseFile().lastModified();
        if (age < 0 || age > CACHE_MAX_AGE_MS) return null;
        try (DataInputStream data = new DataInputStream(cache.openRead())) {
            if (!configured.toASCIIString().equals(data.readUTF())) return null;
            URI resolved = URI.create(data.readUTF());
            Playlist parsed = parse(new LimitedInput(data, MAX_SIZE), resolved);
            return parsed.channels.isEmpty() ? null : parsed;
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }

    Download fetch() throws IOException {
        HttpURLConnection connection = (HttpURLConnection) configured.toURL().openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(12000);
        try (InputStream input = new LimitedInput(connection.getInputStream(), MAX_SIZE)) {
            ByteArrayOutputStream content = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int length; (length = input.read(buffer)) != -1;) {
                content.write(buffer, 0, length);
            }
            byte[] body = content.toByteArray();
            URI resolved = URI.create(connection.getURL().toString());
            return new Download(parse(new ByteArrayInputStream(body), resolved), resolved, body);
        } finally {
            connection.disconnect();
        }
    }

    private Playlist parse(InputStream input, URI resolved) throws IOException {
        return Playlist.parse(new InputStreamReader(input, StandardCharsets.UTF_8),
                resolved, configured);
    }

    final class Download {
        final Playlist playlist;
        private final URI resolved;
        private final byte[] body;

        Download(Playlist playlist, URI resolved, byte[] body) {
            this.playlist = playlist;
            this.resolved = resolved;
            this.body = body;
        }

        void save() {
            if (!playlist.channels.isEmpty()) saveCache(resolved, body);
        }
    }

    private void saveCache(URI resolved, byte[] body) {
        FileOutputStream output = null;
        try {
            output = cache.startWrite();
            DataOutputStream data = new DataOutputStream(output);
            data.writeUTF(configured.toASCIIString());
            data.writeUTF(resolved.toASCIIString());
            data.write(body);
            data.flush();
            cache.finishWrite(output);
        } catch (IOException ignored) {
            if (output != null) cache.failWrite(output);
        }
    }
}
