package cn.ihoop.lighttv;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.widget.FrameLayout;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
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
    private static final long SWITCH_BUDGET_MS = 300;
    private static final long PRELOAD_DURATION_MS = 250;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final DefaultPreloadManager preloader;
    private final StartupLoadControl buffers = new StartupLoadControl();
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
    private final AnalyticsListener videoEvents = new AnalyticsListener() {
        @Override
        public void onRenderedFirstFrame(EventTime event, Object output, long renderTimeMs) {
            if (failed || firstFrame || event.windowIndex < 0
                    || event.windowIndex >= event.timeline.getWindowCount()) return;
            MediaItem item = event.timeline.getWindow(event.windowIndex, new Timeline.Window()).mediaItem;
            if (!item.mediaId.equals(tuneId)) return;
            frameRendered = true;
            reportPlayingFrame();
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
        DefaultPreloadManager.Builder builder = new DefaultPreloadManager.Builder(screen.getContext(),
                index -> new DefaultPreloadManager.Status(
                        DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS, PRELOAD_DURATION_MS))
                .setRenderersFactory(new DefaultRenderersFactory(screen.getContext()).setEnableDecoderFallback(true))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(network, extractors))
                .setLoadControl(buffers);
        preloader = builder.build();
        player = builder.buildExoPlayer();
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
        player.addAnalyticsListener(videoEvents);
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
        activeUrl = URI.create(item.localConfiguration.uri.toString());
        screen.removeCallbacks(firstFrameTimeout);
        firstFrame = false;
        frameRendered = false;
        failed = false;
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
        PlaybackException error = source.getPlayerError();
        if (error != null && changes.contains(Player.EVENT_PLAYER_ERROR)) {
            int code = error.errorCode;
            boolean decoder = code >= PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                    && code <= PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED;
            boolean network = code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                    || code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT;
            fail(decoder ? R.string.decoder_error : network ? R.string.stream_network_error : R.string.stream_error);
        } else if (source.getPlaybackState() == Player.STATE_ENDED) {
            fail(R.string.stream_error);
        } else if (!firstFrame && source.getPlaybackState() == Player.STATE_READY
                && source.getCurrentTracks().containsType(C.TRACK_TYPE_VIDEO)
                && !source.getCurrentTracks().isTypeSupported(C.TRACK_TYPE_VIDEO)) {
            fail(R.string.decoder_error);
        } else {
            reportPlayingFrame();
        }
    }

    boolean isPlaying() {
        return player.isPlaying();
    }

    private void reportPlayingFrame() {
        if (failed || firstFrame || !frameRendered || !player.isPlaying()) return;
        firstFrame = true;
        buffers.startup = false;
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
        screen.removeCallbacks(firstFrameTimeout);
        player.removeAnalyticsListener(videoEvents);
        player.removeListener(this);
        view.setPlayer(null);
        cancelPending();
        screen.removeAllViews();
        player.release();
        preloader.release();
    }

    private static final class StartupLoadControl extends DefaultLoadControl {
        private static final long STARTUP_BUFFER_US = 1_200_000;
        private volatile boolean startup = true;

        StartupLoadControl() {
            super(new DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
                    8000, 25000, 650, 2500, C.LENGTH_UNSET, false, 0, false);
        }

        @Override
        public boolean shouldStartPlayback(Parameters parameters) {
            if (!super.shouldStartPlayback(parameters)) return false;
            if (!startup || parameters.rebuffering) return true;
            long minimum = parameters.targetLiveOffsetUs == C.TIME_UNSET
                    ? STARTUP_BUFFER_US : Math.min(STARTUP_BUFFER_US, parameters.targetLiveOffsetUs / 2);
            return parameters.bufferedDurationUs >= minimum;
        }
    }
}
