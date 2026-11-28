package cn.ihoop.lighttv;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;

final class GuideInput extends FilterInputStream {
    private final PlaylistStore.Refresh refresh;

    GuideInput(InputStream input, PlaylistStore.Refresh refresh) {
        super(input);
        this.refresh = refresh;
    }

    @Override
    public int read() throws IOException {
        checkActive();
        return in.read();
    }

    @Override
    public int read(byte[] buffer, int offset, int count) throws IOException {
        checkActive();
        return in.read(buffer, offset, count);
    }

    private void checkActive() throws InterruptedIOException {
        if (!refresh.isActive()) throw new InterruptedIOException("Standby guide refresh cancelled");
    }
}
