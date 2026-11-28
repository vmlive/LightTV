package cn.ihoop.lighttv;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

final class LimitedInput extends FilterInputStream {
    private int remaining;

    LimitedInput(InputStream input, int limit) {
        super(input);
        remaining = limit;
    }

    @Override
    public int read() throws IOException {
        if (remaining == 0) return checkEnd();
        int value = in.read();
        if (value >= 0) remaining--;
        return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (remaining == 0) return checkEnd();
        int count = in.read(buffer, offset, Math.min(length, remaining));
        if (count > 0) remaining -= count;
        return count;
    }

    private int checkEnd() throws IOException {
        if (in.read() == -1) return -1;
        throw new IOException("Response exceeds size limit");
    }
}
