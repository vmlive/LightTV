package cn.ihoop.lighttv;

import android.util.AtomicFile;

import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;

final class GuideStore {
    private static final int CACHE_LIMIT = 2 * 1024 * 1024;
    private final AtomicFile cache;

    GuideStore(File directory) {
        cache = new AtomicFile(new File(directory, "programme-guide.v1"));
    }

    Epg cached(Playlist playlist, long now, long maxAge) {
        long age = now - cache.getBaseFile().lastModified();
        if (age < 0 || age > maxAge) return null;
        try (DataInputStream input = new DataInputStream(cache.openRead())) {
            URI source = URI.create(input.readUTF());
            if (!playlist.guideUrls.contains(source)) return null;
            Epg guide = Epg.parse(new LimitedInput(input, CACHE_LIMIT), playlist.channels);
            return guide.matches(playlist.channels) ? guide : null;
        } catch (IOException | IllegalArgumentException | XmlPullParserException ignored) {
            return null;
        }
    }

    Download read(InputStream input, Playlist playlist) throws IOException, XmlPullParserException {
        Capture capture = new Capture(input);
        Epg epg = Epg.parse(capture, playlist.channels);
        return new Download(epg, capture.bytes);
    }

    final class Download {
        final Epg guide;
        private final ByteArrayOutputStream bytes;

        Download(Epg guide, ByteArrayOutputStream bytes) {
            this.guide = guide;
            this.bytes = bytes;
        }

        void save(URI source) {
            if (bytes == null || Thread.currentThread().isInterrupted()) return;
            FileOutputStream output = null;
            try {
                output = cache.startWrite();
                DataOutputStream data = new DataOutputStream(output);
                data.writeUTF(source.toASCIIString());
                bytes.writeTo(data);
                data.flush();
                cache.finishWrite(output);
            } catch (IOException ignored) {
                if (output != null) cache.failWrite(output);
            }
        }
    }

    private static final class Capture extends FilterInputStream {
        private ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        Capture(InputStream input) {
            super(input);
        }

        @Override
        public int read() throws IOException {
            int value = in.read();
            if (value != -1 && bytes != null) {
                if (bytes.size() == CACHE_LIMIT) bytes = null;
                else bytes.write(value);
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = in.read(buffer, offset, length);
            if (count > 0 && bytes != null) {
                if (count > CACHE_LIMIT - bytes.size()) bytes = null;
                else bytes.write(buffer, offset, count);
            }
            return count;
        }
    }
}
