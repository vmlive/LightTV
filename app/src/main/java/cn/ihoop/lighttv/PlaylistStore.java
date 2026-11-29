package cn.ihoop.lighttv;

import android.os.Process;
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
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

final class PlaylistStore {
    private static final int MAX_SIZE = 8 * 1024 * 1024;
    private static final long REFRESH_AGE_MS = 30 * 60 * 1000;
    private static final Object CACHE_LOCK = new Object();
    private static final ExecutorService REFRESHER = Executors.newSingleThreadExecutor(task ->
            new Thread(() -> {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                task.run();
            }, "LightTV-standby"));
    private static final AtomicReference<Refresh> CURRENT_REFRESH = new AtomicReference<>();
    private final AtomicFile cache;
    private final AtomicFile legacy;
    private final URI configured;

    PlaylistStore(File directory, URI configured) {
        cache = new AtomicFile(new File(directory, "channel-list.v2"));
        legacy = new AtomicFile(new File(directory, "channel-list.v1"));
        this.configured = configured;
    }

    Playlist cached() {
        synchronized (CACHE_LOCK) {
            Playlist snapshot = readCache(cache, true);
            return snapshot == null ? readCache(legacy, false) : snapshot;
        }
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

    Playlist fetch(Request request, boolean discovered) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) (discovered
                ? configured.toURL().openConnection(Proxy.NO_PROXY) : configured.toURL().openConnection());
        boolean standby = request instanceof Refresh;
        connection.setConnectTimeout(discovered || standby ? 1800 : 5000);
        connection.setReadTimeout(discovered || standby ? 1800 : 8000);
        connection.setInstanceFollowRedirects(!discovered);
        request.attach(connection);
        try {
            int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_UNAUTHORIZED || status == HttpURLConnection.HTTP_FORBIDDEN) {
                throw new AuthenticationRequired();
            }
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("Unexpected playlist response");
            try (InputStream input = new LimitedInput(new RequestInput(connection.getInputStream(), request), MAX_SIZE)) {
                return parse(input, URI.create(connection.getURL().toString()));
            }
        } finally {
            request.disconnect(connection);
        }
    }

    static final class AuthenticationRequired extends IOException {}

    void refreshAfterPlayback(Playlist current, GuideStore guideStore) {
        Refresh refresh = new Refresh();
        if (!CURRENT_REFRESH.compareAndSet(null, refresh)) return;
        REFRESHER.execute(() -> {
            try {
                if (!refresh.isActive()) return;
                Playlist next = current;
                long age = System.currentTimeMillis() - cache.getBaseFile().lastModified();
                if (age < 0 || age >= REFRESH_AGE_MS) {
                    try {
                        Playlist latest = fetch(refresh, false);
                        if (!latest.channels.isEmpty() && refresh.isActive()) {
                            synchronized (CACHE_LOCK) {
                                if (refresh.isActive()) {
                                    saveUnlocked(latest);
                                    next = latest;
                                }
                            }
                        }
                    } catch (IOException | IllegalArgumentException ignored) {
                        // Keep the last good list when the standby refresh cannot complete.
                    }
                }
                if (refresh.isActive()) guideStore.refresh(next, refresh);
            } finally {
                CURRENT_REFRESH.compareAndSet(refresh, null);
            }
        });
    }

    static void cancelStandbyRefresh() {
        Refresh refresh = CURRENT_REFRESH.getAndSet(null);
        if (refresh != null) refresh.cancel();
    }

    static class Request {
        private final AtomicReference<HttpURLConnection> connection = new AtomicReference<>();
        private volatile boolean cancelled;

        boolean isActive() {
            return !cancelled && !Thread.currentThread().isInterrupted();
        }

        void cancel() {
            cancelled = true;
            HttpURLConnection current = connection.getAndSet(null);
            if (current != null) {
                // Some Android HTTP implementations block while disconnecting.
                new Thread(current::disconnect, "LightTV-cancel-playlist").start();
            }
        }

        void attach(HttpURLConnection next) throws InterruptedIOException {
            connection.set(next);
            if (!isActive()) {
                disconnect(next);
                throw new InterruptedIOException("Playlist request cancelled");
            }
        }

        void disconnect(HttpURLConnection current) {
            if (connection.compareAndSet(current, null)) current.disconnect();
        }
    }

    static final class Refresh extends Request {
        @Override
        boolean isActive() {
            return CURRENT_REFRESH.get() == this && super.isActive();
        }
    }

    private Playlist parse(InputStream input, URI resolved) throws IOException {
        return Playlist.parse(new InputStreamReader(input, StandardCharsets.UTF_8), resolved, configured);
    }

    void save(Playlist playlist) {
        synchronized (CACHE_LOCK) {
            saveUnlocked(playlist);
        }
    }

    private void saveUnlocked(Playlist playlist) {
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
