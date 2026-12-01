package cn.ihoop.lighttv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.media3.extractor.MpegAudioUtil;

import org.junit.Test;

import java.io.InputStream;
import java.nio.ByteBuffer;

import javazoom.jl.decoder.SampleBuffer;

public final class Mp2FrameDecoderTest {
    @Test
    public void decodesConsecutiveStereoFramesIntoAudiblePcm() throws Exception {
        checkFrames("mp2-stereo.mp2", 48000, 2);
    }

    @Test
    public void decodesConsecutiveMonoFramesIntoAudiblePcm() throws Exception {
        checkFrames("mp2-mono.mp2", 44100, 1);
    }

    @Test
    public void skipsTruncatedFrameAndDecodesAgainAfterReset() throws Exception {
        ByteBuffer stream = read("mp2-stereo.mp2");
        Mp2FrameDecoder decoder = new Mp2FrameDecoder(48000, 2);
        assertNull(decoder.decode(ByteBuffer.wrap(new byte[3])));
        ByteBuffer incomplete = stream.duplicate();
        incomplete.limit(20);
        assertNull(decoder.decode(incomplete));
        assertNotNull(decoder.decode(nextFrame(stream)));
        decoder.reset();
        assertNotNull(decoder.decode(nextFrame(stream)));
    }

    private static void checkFrames(String resource, int rate, int channels) throws Exception {
        ByteBuffer stream = read(resource);
        Mp2FrameDecoder decoder = new Mp2FrameDecoder(rate, channels);
        int frames = 0;
        while (stream.hasRemaining()) {
            SampleBuffer pcm = decoder.decode(nextFrame(stream));
            assertNotNull(pcm);
            assertEquals(rate, pcm.getSampleFrequency());
            assertEquals(channels, pcm.getChannelCount());
            assertEquals(1152 * channels, pcm.getBufferLength());
            int max = 0;
            for (int i = 0; i < pcm.getBufferLength(); i++) {
                max = Math.max(max, Math.abs(pcm.getBuffer()[i]));
            }
            assertTrue("Decoded PCM should contain the test tone", max > 500);
            frames++;
        }
        assertTrue(frames > 1);
    }

    private static ByteBuffer nextFrame(ByteBuffer stream) {
        int size = MpegAudioUtil.getFrameSize(stream.getInt(stream.position()));
        assertTrue(size > 0 && size <= stream.remaining());
        ByteBuffer frame = stream.slice();
        frame.limit(size);
        stream.position(stream.position() + size);
        return frame;
    }

    private static ByteBuffer read(String resource) throws Exception {
        try (InputStream stream = Mp2FrameDecoderTest.class.getResourceAsStream("/" + resource)) {
            assertNotNull(stream);
            return ByteBuffer.wrap(stream.readAllBytes());
        }
    }
}
