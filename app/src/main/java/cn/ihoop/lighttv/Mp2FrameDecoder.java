package cn.ihoop.lighttv;

import androidx.annotation.OptIn;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.extractor.MpegAudioUtil;

import java.io.InputStream;
import java.nio.ByteBuffer;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.JavaLayerException;
import javazoom.jl.decoder.SampleBuffer;

@OptIn(markerClass = UnstableApi.class)
final class Mp2FrameDecoder {
    private final int sampleRate;
    private final int channelCount;
    private final MpegAudioUtil.Header format = new MpegAudioUtil.Header();
    private final FrameInput input = new FrameInput();
    private Decoder decoder = new Decoder();
    private Bitstream bitstream;

    Mp2FrameDecoder(int sampleRate, int channelCount) {
        this.sampleRate = sampleRate;
        this.channelCount = channelCount;
    }

    SampleBuffer decode(ByteBuffer frame) throws JavaLayerException {
        if (frame == null || frame.remaining() < 4
                || !format.setForHeaderData(frame.getInt(frame.position()))
                || !MimeTypes.AUDIO_MPEG_L2.equals(format.mimeType) || format.frameSize != frame.remaining()
                || format.sampleRate != sampleRate || format.channels != channelCount) {
            return null;
        }
        // Media3 supplies a single complete MP2 frame. Keep the bitstream and synthesis state across frames.
        input.frame = frame;
        try {
            if (bitstream == null) bitstream = new Bitstream(input);
            Header header = bitstream.readFrame();
            return header == null ? null : (SampleBuffer) decoder.decodeFrame(header, bitstream);
        } finally {
            if (bitstream != null) bitstream.closeFrame();
            input.frame = null;
        }
    }

    void reset() {
        bitstream = null;
        decoder = new Decoder();
    }

    private static final class FrameInput extends InputStream {
        ByteBuffer frame;

        @Override public int available() {
            return frame == null ? 0 : frame.remaining();
        }

        @Override public int read() {
            return available() == 0 ? -1 : frame.get() & 0xff;
        }

        @Override public int read(byte[] bytes, int offset, int count) {
            if (count == 0) return 0;
            int size = Math.min(available(), count);
            if (size == 0) return -1;
            frame.get(bytes, offset, size);
            return size;
        }
    }
}
