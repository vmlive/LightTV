package cn.ihoop.lighttv;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.concurrent.TimeUnit;

final class GuideInput extends FilterInputStream {
    private static final int BYTES_PER_SECOND = 160 * 1024;
    private long availableAt = System.nanoTime();

    GuideInput(InputStream input) {
        super(input);
    }

    @Override
    public int read() throws IOException {
        waitForBudget();
        int value = in.read();
        if (value >= 0) charge(1);
        return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int count) throws IOException {
        if (count == 0) return 0;
        waitForBudget();
        int length = in.read(buffer, offset, Math.min(count, 8192));
        if (length > 0) charge(length);
        return length;
    }

    private void charge(int length) {
        availableAt = System.nanoTime() + length * 1_000_000_000L / BYTES_PER_SECOND;
    }

    private void waitForBudget() throws InterruptedIOException {
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            long remaining = availableAt - System.nanoTime();
            if (remaining > 0) TimeUnit.NANOSECONDS.sleep(remaining);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Programme guide download stopped");
        }
    }
}
