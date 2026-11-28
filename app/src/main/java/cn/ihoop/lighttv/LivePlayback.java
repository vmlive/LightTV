package cn.ihoop.lighttv;

import android.net.Uri;
import android.view.LayoutInflater;
import android.widget.FrameLayout;

import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.ui.PlayerView;

import java.net.URI;

@OptIn(markerClass = UnstableApi.class)
final class LivePlayback implements Player.Listener {
    interface Events {
        void visible();
        void failed();
    }

    private final FrameLayout screen;
    private final Events events;
    private final PlayerView view;
    private final ExoPlayer player;
    private volatile URI credential;
    private boolean ready;
    private boolean failed;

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
        view.setPlayer(player);
        player.addListener(this);
    }

    void play(URI url, URI credential) {
        this.credential = credential;
        ready = false;
        failed = false;
        player.setMediaItem(MediaItem.fromUri(Uri.parse(url.toASCIIString())));
        player.prepare();
        player.play();
    }

    @Override
    public void onEvents(Player source, Player.Events changes) {
        if (failed) return;
        if (source.getPlayerError() != null || source.getPlaybackState() == Player.STATE_ENDED) {
            failed = true;
            events.failed();
        } else if (!ready && source.getPlaybackState() == Player.STATE_READY) {
            ready = true;
            events.visible();
        }
    }

    void release() {
        player.removeListener(this);
        view.setPlayer(null);
        screen.removeView(view);
        player.release();
    }
}
