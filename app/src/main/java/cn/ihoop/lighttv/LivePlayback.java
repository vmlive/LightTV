package cn.ihoop.lighttv;

import android.net.Uri;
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
    private final SwitchFrame switchFrame;
    private volatile URI credential;
    private URI activeUrl;
    private static final long FIRST_FRAME_TIMEOUT_MS = 15000;
    private final Runnable firstFrameTimeout = () -> fail(R.string.first_frame_timeout);
    private int tuneId;
    private boolean firstFrame;
    private boolean failed;
    private final AnalyticsListener videoEvents = new AnalyticsListener() {
        @Override
        public void onRenderedFirstFrame(EventTime event, Object output, long renderTimeMs) {
            if (failed || firstFrame || event.windowIndex < 0
                    || event.windowIndex >= event.timeline.getWindowCount()) return;
            MediaItem item = event.timeline.getWindow(event.windowIndex, new Timeline.Window()).mediaItem;
            if (!Integer.toString(tuneId).equals(item.mediaId)) return;
            firstFrame = true;
            screen.removeCallbacks(firstFrameTimeout);
            switchFrame.clear();
            events.visible();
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
        player = new ExoPlayer.Builder(screen.getContext(),
                new DefaultRenderersFactory(screen.getContext()).setEnableDecoderFallback(true))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(network, extractors))
                .setLoadControl(new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(8000, 25000, 650, 2500).build())
                .build();
        view = (PlayerView) LayoutInflater.from(screen.getContext())
                .inflate(R.layout.live_video, screen, false);
        view.setFocusable(false);
        view.setKeepContentOnPlayerReset(true);
        view.setOnClickListener(ignored -> screen.performClick());
        screen.addView(view);
        switchFrame = new SwitchFrame(screen);
        view.setPlayer(player);
        player.addListener(this);
        player.addAnalyticsListener(videoEvents);
    }

    void play(URI url, URI credential) {
        if (firstFrame && !failed && !switchFrame.isWaiting() && url.equals(activeUrl)) {
            events.visible();
            return;
        }
        switchFrame.beforeTune(view.getVideoSurfaceView(), firstFrame && !failed,
                () -> startTune(url, credential));
    }

    private void startTune(URI url, URI credential) {
        activeUrl = url;
        this.credential = credential;
        screen.removeCallbacks(firstFrameTimeout);
        firstFrame = false;
        failed = false;
        String id = Integer.toString(++tuneId);
        player.setMediaItem(new MediaItem.Builder().setMediaId(id)
                .setUri(Uri.parse(url.toASCIIString())).build());
        player.prepare();
        player.play();
        if (!failed && !firstFrame && Integer.toString(tuneId).equals(id)) {
            screen.postDelayed(firstFrameTimeout, FIRST_FRAME_TIMEOUT_MS);
        }
    }

    @Override
    public void onEvents(Player source, Player.Events changes) {
        if (failed || tuneId == 0 || switchFrame.isWaiting()) return;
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
        }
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
        switchFrame.release();
        screen.removeAllViews();
        player.release();
    }

    void clearTransition() {
        switchFrame.clear();
    }
}
