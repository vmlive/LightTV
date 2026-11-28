package cn.ihoop.lighttv;

import android.os.SystemClock;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;

final class GuideInput extends FilterInputStream {
    private final long deadline;

    GuideInput(InputStream input, long deadline) {
        super(input);
        this.deadline = deadline;
    }

    @Override
    public int read() throws IOException {
        checkDeadline();
        return in.read();
    }

    @Override
    public int read(byte[] buffer, int offset, int count) throws IOException {
        checkDeadline();
        return in.read(buffer, offset, count);
    }

    private void checkDeadline() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || SystemClock.elapsedRealtime() >= deadline) {
            throw new InterruptedIOException("Programme guide startup download stopped");
        }
    }
}
