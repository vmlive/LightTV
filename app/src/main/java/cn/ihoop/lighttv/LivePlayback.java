package cn.ihoop.lighttv;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.LayoutInflater;
import android.widget.FrameLayout;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager;
import androidx.media3.exoplayer.source.preload.PreloadException;
import androidx.media3.exoplayer.source.preload.PreloadManagerListener;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.ui.PlayerView;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

@OptIn(markerClass = UnstableApi.class)
final class LivePlayback implements Player.Listener {
    interface Events {
        void visible();
        void failed(int message);
    }

    private final FrameLayout screen;
    private final Events events;
    private final PlayerView view;
    private final ExoPlayer player;
    private final DisplayManager displays;
    private static final long SWITCH_BUDGET_MS = 300;
    private static final long PRELOAD_DURATION_MS = 250;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final DefaultPreloadManager preloader;
    private final StartupLoadControl buffers = new StartupLoadControl();
    private boolean initialTune = true;
    private final Runnable tuneDeadline = () -> startPending(true);
    private MediaItem pending;
    private MediaItem managedActive;
    private int nextTuneId;
    private volatile URI credential;
    private URI activeUrl;
    private static final long FIRST_FRAME_TIMEOUT_MS = 15000;
    private final Runnable firstFrameTimeout = () -> fail(R.string.first_frame_timeout);
    private String tuneId;
    private boolean firstFrame;
    private boolean frameRendered;
    private boolean failed;
    private long firstPlayingAt = -1;
    private long rebufferAt = -1;
    private float displayRefreshRate;
    private final DisplayManager.DisplayListener displayEvents = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) {}
        @Override public void onDisplayRemoved(int displayId) {}

        @Override
        public void onDisplayChanged(int displayId) {
            Display display = screen.getDisplay();
            if (display == null || display.getDisplayId() != displayId || firstPlayingAt < 0) return;
            float nextRate = display.getRefreshRate();
            if (nextRate == displayRefreshRate) return;
            long sinceFirst = SystemClock.elapsedRealtime() - firstPlayingAt;
            if (sinceFirst <= 20000) {
                Log.d("LightTV", "display refresh " + displayRefreshRate + " -> " + nextRate
                        + " Hz, " + sinceFirst + " ms after first frame");
            }
            displayRefreshRate = nextRate;
        }
    };
    private String videoDecoder;
    private Format videoFormat;
    private volatile DecoderRetry decoderRetry;
    private final AnalyticsListener playbackEvents = new AnalyticsListener() {
        @Override
        public void onVideoDecoderInitialized(EventTime event, String decoderName,
                long initializedAt, long initializationDuration) {
            if (isCurrent(event)) videoDecoder = decoderName;
        }

        @Override
        public void onVideoInputFormatChanged(EventTime event, Format format,
                DecoderReuseEvaluation evaluation) {
            if (isCurrent(event)) videoFormat = format;
        }

        @Override
        public void onRenderedFirstFrame(EventTime event, Object output, long renderTimeMs) {
            if (failed || firstFrame || !isCurrent(event)) return;
            frameRendered = true;
            reportPlayingFrame();
        }

        @Override
        public void onDroppedVideoFrames(EventTime event, int count, long elapsedMs) {
            if (firstPlayingAt < 0 || !isCurrent(event)) return;
            long sinceFirst = SystemClock.elapsedRealtime() - firstPlayingAt;
            if (sinceFirst <= 20000) {
                Log.d("LightTV", "dropped video frames=" + count + " over " + elapsedMs
                        + " ms, " + sinceFirst + " ms after first frame");
            }
        }

        @Override
        public void onTracksChanged(EventTime event, Tracks tracks) {
            if (!isCurrent(event) || tracks.getGroups().isEmpty() || tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) return;
            StringBuilder audio = new StringBuilder();
            for (Tracks.Group group : tracks.getGroups()) {
                if (group.getType() != C.TRACK_TYPE_AUDIO) continue;
                for (int i = 0; i < group.length; i++) {
                    if (audio.length() > 0) audio.append(", ");
                    audio.append(group.getTrackFormat(i).sampleMimeType);
                }
            }
            Log.w("LightTV", audio.length() == 0 ? "stream has no audio track" : "no audio track selected: " + audio);
        }

        @Override
        public void onAudioInputFormatChanged(EventTime event, Format format, DecoderReuseEvaluation evaluation) {
            if (isCurrent(event)) {
                Log.d("LightTV", "audio format " + format.sampleMimeType + " " + format.channelCount
                        + "ch " + format.sampleRate + " Hz");
            }
        }

        @Override
        public void onAudioDecoderInitialized(EventTime event, String decoderName,
                long initializedAt, long initializationDuration) {
            if (isCurrent(event)) Log.d("LightTV", "audio decoder " + decoderName);
        }

        @Override
        public void onAudioTrackInitialized(EventTime event, AudioSink.AudioTrackConfig config) {
            if (isCurrent(event)) {
                Log.d("LightTV", "audio output encoding=" + config.encoding + ", sampleRate="
                        + config.sampleRate + ", channelMask=" + config.channelConfig);
            }
        }

        @Override
        public void onAudioSinkError(EventTime event, Exception error) {
            if (isCurrent(event)) Log.w("LightTV", "audio output failed: " + error.getClass().getSimpleName());
        }

        @Override
        public void onAudioUnderrun(EventTime event, int bufferSize, long bufferSizeMs,
                long elapsedSinceLastFeedMs) {
            if (firstPlayingAt < 0 || !isCurrent(event)) return;
            long sinceFirst = SystemClock.elapsedRealtime() - firstPlayingAt;
            if (sinceFirst <= 20000) {
                Log.d("LightTV", "audio underrun at " + sinceFirst + " ms after first frame, "
                        + "last audio feed " + elapsedSinceLastFeedMs + " ms ago, buffered="
                        + player.getTotalBufferedDuration() + " ms");
            }
        }
    };

    LivePlayback(FrameLayout screen, Events events) {
        this.screen = screen;
        this.events = events;
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent("LightTV/" + BuildConfig.VERSION_NAME)
                .setConnectTimeoutMs(8000).setReadTimeoutMs(12000);
        ResolvingDataSource.Factory network = new ResolvingDataSource.Factory(http, request -> {
            URI server = credential;
            if (server == null) return request;
            try {
                URI original = URI.create(request.uri.toString());
                URI resolved = Playlist.withServerToken(original, server);
                if (!original.equals(resolved)) return request.withUri(Uri.parse(resolved.toASCIIString()));
            } catch (IllegalArgumentException ignored) {
                // Media3 also accepts URLs that java.net.URI rejects.
            }
            return request;
        });
        DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
                .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS);
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(screen.getContext()) {
            @Override
            protected void buildAudioRenderers(Context context, int extensionRendererMode,
                    MediaCodecSelector selector, boolean enableFallback, AudioSink sink, Handler eventHandler,
                    AudioRendererEventListener listener, ArrayList<Renderer> out) {
                // Prefer PCM decoding for MP2 even on TVs that advertise a broken MPEG audio decoder.
                out.add(new Mp2AudioRenderer(eventHandler, listener, new DefaultAudioSink.Builder(context).build()));
                super.buildAudioRenderers(context, extensionRendererMode, selector, enableFallback, sink,
                        eventHandler, listener, out);
            }
        };
        DefaultPreloadManager.Builder builder = new DefaultPreloadManager.Builder(screen.getContext(),
                index -> new DefaultPreloadManager.Status(
                        DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS, PRELOAD_DURATION_MS))
                .setRenderersFactory(renderers
                        .setEnableDecoderFallback(true)
                        .setMediaCodecSelector(this::getDecoderInfos))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(network, extractors))
                .setLoadControl(buffers);
        preloader = builder.build();
        // Some TV firmware briefly interrupts output when the renderer requests a new display rate.
        player = builder.buildExoPlayer(new ExoPlayer.Builder(screen.getContext())
                .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF));
        preloader.addListener(new PreloadManagerListener() {
            @Override
            public void onCompleted(MediaItem item) {
                if (item.equals(pending)) startPending(true);
            }

            @Override
            public void onError(PreloadException error) {
                if (error.mediaItem.equals(pending)) startPending(false);
            }
        });
        view = (PlayerView) LayoutInflater.from(screen.getContext())
                .inflate(R.layout.live_video, screen, false);
        view.setFocusable(false);
        view.setKeepContentOnPlayerReset(true);
        view.setOnClickListener(ignored -> screen.performClick());
        screen.addView(view);
        view.setPlayer(player);
        player.addListener(this);
        player.addAnalyticsListener(playbackEvents);
        displays = (DisplayManager) screen.getContext().getSystemService(Context.DISPLAY_SERVICE);
        if (displays != null) displays.registerDisplayListener(displayEvents, main);
    }

    void play(URI url, URI credential) {
        cancelPending();
        if (firstFrame && !failed && url.equals(activeUrl)) {
            events.visible();
            return;
        }
        this.credential = credential;
        MediaItem item = new MediaItem.Builder().setMediaId(Integer.toString(++nextTuneId))
                .setUri(Uri.parse(url.toASCIIString())).build();
        // Limit overlap to one requested stream while the current one is playing steadily.
        if (firstFrame && !failed && player.isPlaying() && Playlist.sameOrigin(credential, url)) {
            pending = item;
            preloader.add(item, 0);
            main.postDelayed(tuneDeadline, SWITCH_BUDGET_MS);
            preloader.invalidate();
        } else {
            startTune(item, null);
        }
    }

    private void startPending(boolean reuse) {
        MediaItem item = pending;
        if (item == null) return;
        pending = null;
        main.removeCallbacks(tuneDeadline);
        MediaSource source = reuse ? preloader.getMediaSource(item) : null;
        if (source == null) preloader.remove(item);
        startTune(item, source);
    }

    private void cancelPending() {
        main.removeCallbacks(tuneDeadline);
        if (pending != null) {
            MediaItem item = pending;
            pending = null;
            preloader.remove(item);
            preloader.invalidate();
        }
    }

    private void startTune(MediaItem item, MediaSource source) {
        startTune(item, source, null);
    }

    private void startTune(MediaItem item, MediaSource source, DecoderRetry retry) {
        buffers.startupReserve = initialTune ? new StartupReserve() : null;
        activeUrl = URI.create(item.localConfiguration.uri.toString());
        screen.removeCallbacks(firstFrameTimeout);
        firstFrame = false;
        frameRendered = false;
        firstPlayingAt = -1;
        rebufferAt = -1;
        failed = false;
        videoDecoder = null;
        videoFormat = null;
        decoderRetry = retry;
        tuneId = item.mediaId;
        MediaItem previous = managedActive;
        managedActive = source == null ? null : item;
        if (source == null) player.setMediaItem(item);
        else player.setMediaSource(source);
        if (previous != null) preloader.remove(previous);
        preloader.invalidate();
        player.prepare();
        player.play();
        if (!failed && !firstFrame && item.mediaId.equals(tuneId)) {
            screen.postDelayed(firstFrameTimeout, FIRST_FRAME_TIMEOUT_MS);
        }
    }

    @Override
    public void onEvents(Player source, Player.Events changes) {
        if (failed || tuneId == null) return;
        if (pending != null) {
            if (source.getPlaybackState() != Player.STATE_READY) startPending(true);
            return;
        }
        if (firstFrame && changes.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) {
            logBufferingChange(source);
        }
        PlaybackException error = source.getPlayerError();
        if (error != null && changes.contains(Player.EVENT_PLAYER_ERROR)) {
            int code = error.errorCode;
            boolean decoder = code >= PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                    && code <= PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED;
            if (decoder) {
                logDecoderError(error);
                if (code == PlaybackException.ERROR_CODE_DECODING_FAILED && retryUhdDecoder()) return;
            }
            boolean network = code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                    || code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT;
            fail(decoder ? R.string.decoder_error : network ? R.string.stream_network_error : R.string.stream_error);
        } else if (source.getPlaybackState() == Player.STATE_ENDED) {
            fail(R.string.stream_error);
        } else {
            reportPlayingFrame();
        }
    }

    private void logBufferingChange(Player source) {
        long now = SystemClock.elapsedRealtime();
        if (source.getPlaybackState() == Player.STATE_BUFFERING && rebufferAt < 0
                && now - firstPlayingAt <= 20000) {
            rebufferAt = now;
            Log.d("LightTV", "rebuffer at " + (now - firstPlayingAt)
                    + " ms after first frame, buffered=" + source.getTotalBufferedDuration() + " ms");
        } else if (source.getPlaybackState() == Player.STATE_READY && rebufferAt >= 0) {
            Log.d("LightTV", "rebuffer ended after " + (now - rebufferAt) + " ms");
            rebufferAt = -1;
        }
    }

    private boolean isCurrent(AnalyticsListener.EventTime event) {
        return event.windowIndex >= 0 && event.windowIndex < event.timeline.getWindowCount()
                && event.timeline.getWindow(event.windowIndex, new Timeline.Window())
                        .mediaItem.mediaId.equals(tuneId);
    }

    private void logDecoderError(PlaybackException error) {
        if (error instanceof ExoPlaybackException) {
            ExoPlaybackException renderer = (ExoPlaybackException) error;
            if (renderer.type == ExoPlaybackException.TYPE_RENDERER) {
                if (renderer.rendererFormat != null) videoFormat = renderer.rendererFormat;
                Exception cause = renderer.getRendererException();
                if (cause instanceof MediaCodecDecoderException) {
                    MediaCodecInfo info = ((MediaCodecDecoderException) cause).codecInfo;
                    if (info != null) videoDecoder = info.name;
                }
            }
        }
        Format format = videoFormat;
        String details = format == null ? "unknown format" : format.sampleMimeType + " "
                + format.width + "x" + format.height + " " + format.frameRate + "fps";
        Log.w("LightTV", error.getErrorCodeName() + " " + videoDecoder + " " + details);
    }

    private List<MediaCodecInfo> getDecoderInfos(String mime, boolean secure, boolean tunneling)
            throws MediaCodecUtil.DecoderQueryException {
        List<MediaCodecInfo> available = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling);
        DecoderRetry retry = decoderRetry;
        if (retry == null || !mime.equals(retry.format.sampleMimeType)) return available;
        return alternateDecoders(available, retry);
    }

    private static List<MediaCodecInfo> alternateDecoders(List<MediaCodecInfo> available, DecoderRetry retry)
            throws MediaCodecUtil.DecoderQueryException {
        List<MediaCodecInfo> supported = new ArrayList<>();
        for (MediaCodecInfo codec : available) {
            if (codec.hardwareAccelerated && !codec.name.equals(retry.failedName)
                    && codec.isFormatSupported(retry.format)) {
                supported.add(codec);
            }
        }
        return supported;
    }

    private boolean retryUhdDecoder() {
        if (decoderRetry != null || videoDecoder == null || videoFormat == null) return false;
        Format format = videoFormat;
        if (!MimeTypes.isVideo(format.sampleMimeType) || (format.width < 3000 && format.height < 1800)) {
            return false;
        }
        DecoderRetry retry = new DecoderRetry(videoDecoder, format);
        try {
            List<MediaCodecInfo> available = MediaCodecSelector.DEFAULT
                    .getDecoderInfos(format.sampleMimeType, false, false);
            if (alternateDecoders(available, retry).isEmpty()) return false;
        } catch (MediaCodecUtil.DecoderQueryException ignored) {
            return false;
        }
        player.stop();
        MediaItem item = new MediaItem.Builder().setMediaId(Integer.toString(++nextTuneId))
                .setUri(Uri.parse(activeUrl.toASCIIString())).build();
        startTune(item, null, retry);
        return true;
    }

    private void reportPlayingFrame() {
        if (failed || firstFrame || !frameRendered || !player.isPlaying()) return;
        firstFrame = true;
        firstPlayingAt = SystemClock.elapsedRealtime();
        Display display = screen.getDisplay();
        displayRefreshRate = display == null ? 0 : display.getRefreshRate();
        if (initialTune) {
            Log.d("LightTV", "startup first frame, buffered=" + player.getTotalBufferedDuration() + " ms");
        }
        initialTune = false;
        buffers.startupReserve = null;
        screen.removeCallbacks(firstFrameTimeout);
        events.visible();
    }

    private void fail(int message) {
        if (failed) return;
        failed = true;
        screen.removeCallbacks(firstFrameTimeout);
        player.stop();
        events.failed(message);
    }

    void release() {
        if (displays != null) displays.unregisterDisplayListener(displayEvents);
        screen.removeCallbacks(firstFrameTimeout);
        player.removeAnalyticsListener(playbackEvents);
        player.removeListener(this);
        view.setPlayer(null);
        cancelPending();
        screen.removeAllViews();
        player.release();
        preloader.release();
    }

    private static final class StartupLoadControl extends DefaultLoadControl {
        private volatile StartupReserve startupReserve;

        StartupLoadControl() {
            super(new DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
                    8000, 25000, 650, 2500, C.LENGTH_UNSET, false, 0, false);
        }

        @Override
        public boolean shouldStartPlayback(Parameters parameters) {
            if (!super.shouldStartPlayback(parameters)) return false;
            StartupReserve reserve = startupReserve;
            return reserve == null || parameters.rebuffering || reserve.canStart(
                    parameters.bufferedDurationUs, parameters.targetLiveOffsetUs,
                    SystemClock.elapsedRealtime());
        }
    }

    static final class StartupReserve {
        private static final long TARGET_US = 1_800_000;
        private static final long EXTRA_WAIT_MS = 800;
        private long deadlineMs = C.TIME_UNSET;

        // Start the extra wait only when Media3 is ready to play with its regular buffer.
        boolean canStart(long bufferedUs, long liveOffsetUs, long nowMs) {
            long targetUs = liveOffsetUs == C.TIME_UNSET ? TARGET_US : Math.min(TARGET_US, liveOffsetUs / 2);
            if (bufferedUs >= targetUs) return true;
            if (deadlineMs == C.TIME_UNSET) deadlineMs = nowMs + EXTRA_WAIT_MS;
            return nowMs >= deadlineMs;
        }
    }

    private static final class DecoderRetry {
        final String failedName;
        final Format format;

        DecoderRetry(String failedName, Format format) {
            this.failedName = failedName;
            this.format = format;
        }
    }
}
