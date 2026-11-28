package cn.ihoop.lighttv;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.OptIn;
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

import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@OptIn(markerClass = UnstableApi.class)
public final class PlayerActivity extends Activity {
    private static final URI PLAYLIST_URI = URI.create(BuildConfig.PLAYLIST_URL);

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private List<Playlist.Channel> channels = Collections.emptyList();
    private final Runnable hideInfo = () -> hideChannelInfo();
    private PlayerView video;
    private ChannelMenu menu;
    private TextView status;
    private TextView info;
    private ExoPlayer player;
    private boolean loading;
    private int channelIndex;
    private int sourceIndex;
    private int alternatives;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        video = new PlayerView(this);
        video.setUseController(false);
        video.setKeepContentOnPlayerReset(false);
        root.addView(video, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        video.setOnClickListener(view -> openMenuOrReload());

        info = overlayText();
        info.setSingleLine();
        info.setEllipsize(TextUtils.TruncateAt.END);
        info.setMaxWidth(getResources().getDisplayMetrics().widthPixels / 2);
        FrameLayout.LayoutParams infoParams = new FrameLayout.LayoutParams(
                WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP | Gravity.END);
        infoParams.setMargins(dp(24), dp(24), dp(24), 0);
        root.addView(info, infoParams);

        status = overlayText();
        status.setOnClickListener(view -> openMenuOrReload());
        FrameLayout.LayoutParams statusParams = new FrameLayout.LayoutParams(
                WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        statusParams.bottomMargin = dp(30);
        root.addView(status, statusParams);

        menu = new ChannelMenu(this, channel -> {
            closeMenu();
            selectChannel(channels.indexOf(channel));
        });
        int panelWidth = Math.min(dp(540), getResources().getDisplayMetrics().widthPixels * 4 / 5);
        root.addView(menu, new FrameLayout.LayoutParams(panelWidth, MATCH_PARENT, Gravity.START));
        menu.setVisibility(View.GONE);
        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        DefaultHttpDataSource.Factory network = new DefaultHttpDataSource.Factory()
                .setUserAgent("LightTV/0.2")
                .setConnectTimeoutMs(8000)
                .setReadTimeoutMs(12000);
        DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
                .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS);
        ResolvingDataSource.Factory authenticatedNetwork = new ResolvingDataSource.Factory(
                network, request -> {
                    try {
                        URI url = URI.create(request.uri.toString());
                        URI authenticated = Playlist.withServerToken(url, PLAYLIST_URI);
                        if (!url.equals(authenticated)) {
                            return request.withUri(Uri.parse(authenticated.toASCIIString()));
                        }
                    } catch (IllegalArgumentException ignored) {
                        // Let Media3 handle URIs that Java's URI parser does not accept.
                    }
                    return request;
                });
        player = new ExoPlayer.Builder(this, new DefaultRenderersFactory(this)
                .setEnableDecoderFallback(true))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(authenticatedNetwork, extractors))
                .setLoadControl(new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(2500, 15000, 800, 1500).build())
                .build();
        video.setPlayer(player);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    status.setVisibility(View.GONE);
                } else if (state == Player.STATE_ENDED) {
                    tryNextSource();
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                tryNextSource();
            }
        });
        if (channels.isEmpty()) loadChannels();
        else playSelectedSource();
    }

    @Override
    protected void onStop() {
        closeMenu();
        video.setPlayer(null);
        player.release();
        player = null;
        info.removeCallbacks(hideInfo);
        hideChannelInfo();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        loader.shutdownNow();
        super.onDestroy();
    }

    private void loadChannels() {
        if (loading) return;
        loading = true;
        showStatus(R.string.loading_channels);
        loader.execute(() -> {
            List<Playlist.Channel> result;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) PLAYLIST_URI.toURL().openConnection();
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(12000);
                try (InputStreamReader reader = new InputStreamReader(connection.getInputStream(),
                        StandardCharsets.UTF_8)) {
                    result = Playlist.parse(reader, URI.create(connection.getURL().toString()), PLAYLIST_URI);
                }
            } catch (IOException | IllegalArgumentException ignored) {
                result = Collections.emptyList();
            } finally {
                if (connection != null) connection.disconnect();
            }
            List<Playlist.Channel> loaded = result;
            runOnUiThread(() -> applyChannels(loaded));
        });
    }

    private void applyChannels(List<Playlist.Channel> loaded) {
        if (isFinishing() || isDestroyed()) return;
        loading = false;
        if (loaded.isEmpty()) {
            showStatus(R.string.playlist_error);
            return;
        }
        channels = loaded;
        menu.setChannels(loaded);
        String last = getPreferences(MODE_PRIVATE).getString("channel", "");
        int restored = 0;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).key.equals(last)) {
                restored = i;
                break;
            }
        }
        selectChannel(restored);
    }

    private void selectChannel(int index) {
        channelIndex = wrap(index, channels.size());
        sourceIndex = 0;
        Playlist.Channel channel = channels.get(channelIndex);
        getPreferences(MODE_PRIVATE).edit().putString("channel", channel.key).apply();
        playSelectedSource();
    }

    private void playSelectedSource() {
        alternatives = channels.get(channelIndex).sources.size() - 1;
        tune();
    }

    private void tune() {
        if (player == null) return;
        Playlist.Channel channel = channels.get(channelIndex);
        info.setText(getString(R.string.now_playing, channel.name, sourceIndex + 1,
                channel.sources.size()));
        info.setVisibility(View.VISIBLE);
        info.removeCallbacks(hideInfo);
        info.postDelayed(hideInfo, 3200);
        showStatus(R.string.connecting);
        player.setMediaItem(MediaItem.fromUri(Uri.parse(channel.sources.get(sourceIndex).toASCIIString())));
        player.prepare();
        player.play();
    }

    private void tryNextSource() {
        if (alternatives > 0) {
            alternatives--;
            moveSource(1);
            tune();
        } else {
            showStatus(R.string.stream_error);
        }
    }

    private void moveSource(int direction) {
        sourceIndex = wrap(sourceIndex + direction, channels.get(channelIndex).sources.size());
    }

    private static int wrap(int index, int size) {
        return (index + size) % size;
    }

    private void openMenuOrReload() {
        if (channels.isEmpty()) loadChannels();
        else menu.open(channels.get(channelIndex));
    }

    private void closeMenu() {
        menu.setVisibility(View.GONE);
        video.requestFocus();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        boolean firstPress = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
        if (menu.getVisibility() == View.VISIBLE) {
            if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (firstPress) {
                    if (key == KeyEvent.KEYCODE_DPAD_LEFT) menu.focusGroups();
                    else menu.focusChannels();
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_MENU) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) openMenuOrReload();
            return true;
        }
        if (!channels.isEmpty()) {
            switch (key) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_CHANNEL_UP:
                    if (firstPress) selectChannel(channelIndex - 1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_CHANNEL_DOWN:
                    if (firstPress) selectChannel(channelIndex + 1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (firstPress) {
                        moveSource(key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                        playSelectedSource();
                    }
                    return true;
                default:
                    break;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (menu.getVisibility() == View.VISIBLE) closeMenu();
        else finish();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    private void hideChannelInfo() {
        info.setVisibility(View.GONE);
    }

    private void showStatus(int text) {
        status.setText(text);
        status.setVisibility(View.VISIBLE);
    }

    private TextView overlayText() {
        TextView view = new TextView(this);
        view.setTextColor(Color.WHITE);
        view.setBackgroundColor(0xE6101923);
        view.setTextSize(17);
        view.setPadding(dp(16), dp(8), dp(16), dp(8));
        view.setVisibility(View.GONE);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
