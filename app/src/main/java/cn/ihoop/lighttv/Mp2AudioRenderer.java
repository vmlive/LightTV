package cn.ihoop.lighttv;

import android.os.Handler;
import android.util.Log;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoder;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DecoderAudioRenderer;

import javazoom.jl.decoder.JavaLayerException;
import javazoom.jl.decoder.SampleBuffer;

@OptIn(markerClass = UnstableApi.class)
final class Mp2AudioRenderer extends DecoderAudioRenderer<Mp2AudioRenderer.PcmDecoder> {
    Mp2AudioRenderer(Handler handler, AudioRendererEventListener events, AudioSink sink) {
        super(handler, events, sink);
    }

    @Override public String getName() {
        return "LightTV MP2";
    }

    @Override protected int supportsFormatInternal(Format format) {
        if (!MimeTypes.AUDIO_MPEG_L2.equals(format.sampleMimeType)) return C.FORMAT_UNSUPPORTED_TYPE;
        if (format.drmInitData != null) return C.FORMAT_UNSUPPORTED_DRM;
        return format.sampleRate > 0 && format.channelCount >= 1 && format.channelCount <= 2
                && sinkSupportsFormat(pcmFormat(format)) ? C.FORMAT_HANDLED : C.FORMAT_UNSUPPORTED_SUBTYPE;
    }

    @Override protected PcmDecoder createDecoder(Format format, CryptoConfig crypto) {
        return new PcmDecoder(format);
    }

    @Override protected Format getOutputFormat(PcmDecoder decoder) {
        return decoder.outputFormat;
    }

    private static Format pcmFormat(Format input) {
        return new Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setSampleRate(input.sampleRate)
                .setChannelCount(input.channelCount)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .build();
    }

    static final class PcmDecoder
            extends SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException> {
        final Format outputFormat;
        private final Mp2FrameDecoder frames;
        private boolean loggedBadFrame;

        PcmDecoder(Format input) {
            super(new DecoderInputBuffer[4], new SimpleDecoderOutputBuffer[4]);
            outputFormat = pcmFormat(input);
            frames = new Mp2FrameDecoder(input.sampleRate, input.channelCount);
        }

        @Override public String getName() {
            return "JLayer MP2";
        }

        @Override protected DecoderInputBuffer createInputBuffer() {
            return new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
        }

        @Override protected SimpleDecoderOutputBuffer createOutputBuffer() {
            return new SimpleDecoderOutputBuffer(this::releaseOutputBuffer);
        }

        @Override protected DecoderException createUnexpectedDecodeException(Throwable error) {
            return new DecoderException("MP2 decoder failed", error);
        }

        @Override protected DecoderException decode(DecoderInputBuffer input,
                SimpleDecoderOutputBuffer output, boolean reset) {
            if (reset) frames.reset();
            SampleBuffer samples = null;
            try {
                samples = frames.decode(input.data);
            } catch (JavaLayerException | IndexOutOfBoundsException invalidFrame) {
                frames.reset();
            }
            if (samples == null || samples.getBufferLength() == 0) {
                if (!loggedBadFrame) {
                    Log.w("LightTV", "MP2 audio frame could not be decoded");
                    loggedBadFrame = true;
                }
                output.shouldBeSkipped = true;
            } else {
                int size = samples.getBufferLength();
                output.init(input.timeUs, size * 2).asShortBuffer().put(samples.getBuffer(), 0, size);
            }
            return null;
        }
    }
}
