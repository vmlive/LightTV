package cn.ihoop.lighttv;

import android.net.Uri;
import android.view.LayoutInflater;
import android.widget.FrameLayout;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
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
final class LivePlayback {
    interface Events {
        void visible();
        void failed();
    }

    private final FrameLayout screen;
    private final Events events;
    private Session active;
    private Session staging;
    private boolean singleDecoder;

    LivePlayback(FrameLayout screen, Events events) {
        this.screen = screen;
        this.events = events;
    }

    void play(URI url, URI credential) {
        discardStaging();
        if (active != null && active.started && !singleDecoder) {
            staging = new Session(url, credential, true);
            Session target = staging;
            target.start();
            screen.postDelayed(target.timeout, isFcc(url) ? 2800 : 4200);
        } else {
            replace(url, credential);
        }
    }

    boolean hasPicture() {
        return active != null && active.started && !active.failed;
    }

    void release() {
        discardStaging();
        Session previous = active;
        active = null;
        if (previous != null) previous.release();
    }

    private void replace(URI url, URI credential) {
        release();
        active = new Session(url, credential, false);
        active.start();
    }

    private void discardStaging() {
        Session previous = staging;
        staging = null;
        if (previous != null) previous.release();
    }

    private void show(Session target) {
        if (target == staging) {
            Session previous = active;
            active = target;
            staging = null;
            screen.removeCallbacks(target.timeout);
            target.view.bringToFront();
            if (previous != null) previous.release();
            target.player.setVolume(1f);
        } else if (target != active) {
            return;
        }
        if (!target.started) {
            target.started = true;
            events.visible();
        }
    }

    private void hardSwitch(Session target) {
        if (target != staging) return;
        replace(target.url, target.credential);
    }

    static boolean isFcc(URI url) {
        String query = url.getRawQuery();
        if (query == null) return false;
        for (String param : query.split("&")) {
            if (param.regionMatches(true, 0, "fcc=", 0, 4) && param.length() > 4) return true;
        }
        return false;
    }

    private final class Session implements Player.Listener {
        final URI url;
        final URI credential;
        final ExoPlayer player;
        final PlayerView view;
        final Runnable timeout = () -> hardSwitch(this);
        boolean started;
        boolean failed;

        Session(URI url, URI credential, boolean muted) {
            this.url = url;
            this.credential = credential;
            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                    .setUserAgent("LightTV/" + BuildConfig.VERSION_NAME)
                    .setConnectTimeoutMs(8000).setReadTimeoutMs(12000);
            ResolvingDataSource.Factory network = new ResolvingDataSource.Factory(http, request -> {
                try {
                    URI original = URI.create(request.uri.toString());
                    URI resolved = Playlist.withServerToken(original, credential);
                    if (!original.equals(resolved)) return request.withUri(Uri.parse(resolved.toASCIIString()));
                } catch (IllegalArgumentException ignored) {
                    // Media3 also accepts some URLs that java.net.URI rejects.
                }
                return request;
            });
            DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
                    .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS);
            boolean fcc = isFcc(url);
            player = new ExoPlayer.Builder(screen.getContext(),
                    new DefaultRenderersFactory(screen.getContext()).setEnableDecoderFallback(true))
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(network, extractors))
                    .setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMs(
                            fcc ? 1500 : 2500, 15000, fcc ? 300 : 800, 1500).build())
                    .build();
            player.setVolume(muted ? 0f : 1f);
            view = (PlayerView) LayoutInflater.from(screen.getContext())
                    .inflate(R.layout.live_video, screen, false);
            view.setFocusable(false);
            view.setOnClickListener(ignored -> screen.performClick());
            screen.addView(view, 0);
            view.setPlayer(player);
            player.addListener(this);
        }

        void start() {
            player.setMediaItem(MediaItem.fromUri(Uri.parse(url.toASCIIString())));
            player.prepare();
            player.play();
        }

        void release() {
            screen.removeCallbacks(timeout);
            player.removeListener(this);
            view.setPlayer(null);
            screen.removeView(view);
            player.release();
        }

        @Override
        public void onRenderedFirstFrame() {
            show(this);
        }

        @Override
        public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_READY && !player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                show(this);
            } else if (state == Player.STATE_ENDED) {
                fail();
            }
        }

        @Override
        public void onPlayerError(PlaybackException error) {
            if (staging == this && (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                    || error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED)) {
                singleDecoder = true;
                hardSwitch(this);
            } else {
                fail();
            }
        }

        private void fail() {
            if (failed) return;
            failed = true;
            if (staging == this) {
                discardStaging();
                events.failed();
            } else if (active == this && staging == null) {
                events.failed();
            }
        }
    }
}
