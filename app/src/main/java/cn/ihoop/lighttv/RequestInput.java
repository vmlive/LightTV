package cn.ihoop.lighttv;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;

final class RequestInput extends FilterInputStream {
    private final PlaylistStore.Request request;

    RequestInput(InputStream input, PlaylistStore.Request request) {
        super(input);
        this.request = request;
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
        if (!request.isActive()) throw new InterruptedIOException("Request cancelled");
    }
}
