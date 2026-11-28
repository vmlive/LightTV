package cn.ihoop.lighttv;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Activity;
import android.app.ActivityManager;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;



import java.io.IOException;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LightTV extends Activity {
    private static final URI PLAYLIST_URI = URI.create(BuildConfig.PLAYLIST_URL);
    // Keep the preferences file created by the previous launcher activity.
    private static final String PREFERENCES = "PlayerActivity";
    private static final long GUIDE_FALLBACK_AGE_MS = 24 * 60 * 60 * 1000;

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private Playlist playlist;
    private List<Playlist.Channel> channels = Collections.emptyList();
    private Playlist.Channel playingChannel;
    private PlaylistStore playlistStore;
    private GuideStore guideStore;
    private boolean usingCachedPlaylist;
    private boolean initialPlayback;
    private FrameLayout video;
    private ChannelMenu menu;
    private TextView status;
    private LivePlayback playback;
    private boolean loading;
    private long startupAt;
    private int channelIndex;
    private int sourceIndex;
    private int alternatives;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        playlistStore = new PlaylistStore(getCacheDir(), PLAYLIST_URI);
        guideStore = new GuideStore(getCacheDir());
        setTitle(R.string.app_name);
        setTaskDescription(new ActivityManager.TaskDescription(getString(R.string.app_name),
                BitmapFactory.decodeResource(getResources(), R.mipmap.tv_icon), 0xFF122D55));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        video = new FrameLayout(this);
        video.setFocusable(true);
        root.addView(video, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        video.setOnClickListener(view -> openMenuOrReload());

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
        root.addView(menu, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        menu.setVisibility(View.GONE);
        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        initialPlayback = true;
        PlaylistStore.cancelStandbyRefresh();
        startupAt = SystemClock.elapsedRealtime();
        if (!loading) loadChannels(true);
        playback = new LivePlayback(video, new LivePlayback.Events() {
            @Override
            public void visible() {
                if (initialPlayback) logStartup("first playing frame");
                initialPlayback = false;
                playingChannel = channels.get(channelIndex);
                status.setVisibility(View.GONE);
            }

            @Override
            public void failed(int message) {
                tryNextSource(message);
            }
        });
    }

    @Override
    protected void onStop() {
        closeMenu();
        if (playingChannel != null) {
            getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                    .putString("channel", playingChannel.key).apply();
        }
        boolean hadPlayback = playingChannel != null;
        playback.release();
        playback = null;
        if (hadPlayback && playlist != null) playlistStore.refreshAfterPlayback(playlist, guideStore);
        playingChannel = null;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        loader.shutdownNow();
        super.onDestroy();
    }

    private void loadChannels(boolean allowCache) {
        loading = true;
        status.setVisibility(View.GONE);
        loader.execute(() -> {
            Playlist result = allowCache ? playlistStore.cached() : null;
            boolean cached = result != null;
            if (result == null) result = fetchPlaylist();
            Playlist loaded = result;
            GuideStore.Cached guide = null;
            if (loaded != null) {
                if (cached) playlistStore.migrateIfNeeded(loaded);
                else playlistStore.save(loaded);
                guide = guideStore.cached(loaded, System.currentTimeMillis(), GUIDE_FALLBACK_AGE_MS);
            }
            GuideStore.Cached readyGuide = guide;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) applyChannels(loaded, cached, readyGuide);
            });
        });
    }

    private Playlist fetchPlaylist() {
        try {
            Playlist loaded = playlistStore.fetch();
            return loaded.channels.isEmpty() ? null : loaded;
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }

    private void applyChannels(Playlist loaded, boolean cached, GuideStore.Cached guide) {
        loading = false;
        usingCachedPlaylist = cached;
        if (loaded == null) {
            showStatus(R.string.playlist_error);
            return;
        }
        if (playback != null) logStartup(cached ? "playlist cached" : "playlist downloaded");
        playlist = loaded;
        if (guide == null) {
            menu.setEpg(Epg.EMPTY, 0, loaded.guideUrls.isEmpty()
                    ? R.string.no_guide_source : R.string.guide_after_playback);
        } else {
            long now = System.currentTimeMillis();
            long anchor = guide.epg.timelineAnchor(loaded.channels, now);
            menu.setEpg(guide.epg, anchor == now ? 0 : anchor,
                    anchor == now ? 0 : R.string.guide_other_date);
        }
        channels = loaded.channels;
        menu.setChannels(channels);
        playingChannel = null;
        String last = getSharedPreferences(PREFERENCES, MODE_PRIVATE).getString("channel", "");
        selectChannel(Math.max(0, loaded.indexOf(last)));
        if (menu.getVisibility() == View.VISIBLE) openGuide();
    }

    private void logStartup(String stage) {
        Log.d("LightTV", stage + " at " + (SystemClock.elapsedRealtime() - startupAt) + " ms");
    }

    private void selectChannel(int index) {
        channelIndex = wrap(index, channels.size());
        sourceIndex = 0;
        playSelectedSource();
    }

    private void playSelectedSource() {
        alternatives = channels.get(channelIndex).sources.size() - 1;
        tune();
    }

    private void tune() {
        if (playback == null || loading) return;
        Playlist.Channel channel = channels.get(channelIndex);
        status.setVisibility(View.GONE);
        playback.play(channel.sources.get(sourceIndex), PLAYLIST_URI);
    }

    private void tryNextSource(int message) {
        if (alternatives > 0) {
            alternatives--;
            moveSource(1);
            tune();
        } else {
            if (usingCachedPlaylist && initialPlayback && !loading) {
                usingCachedPlaylist = false;
                loadChannels(false);
                return;
            }
            showStatus(message);
        }
    }

    private void moveSource(int direction) {
        sourceIndex = wrap(sourceIndex + direction, channels.get(channelIndex).sources.size());
    }

    private static int wrap(int index, int size) {
        return (index + size) % size;
    }

    private void openMenuOrReload() {
        if (!channels.isEmpty()) openGuide();
        else if (!loading) loadChannels(false);
    }

    private void openGuide() {
        Playlist.Channel current = playingChannel != null
                ? playingChannel : channels.isEmpty() ? null : channels.get(channelIndex);
        menu.open(current);
    }

    private void closeMenu() {
        menu.close();
        video.requestFocus();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        boolean firstPress = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
        if (menu.getVisibility() == View.VISIBLE) {
            if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (firstPress) menu.moveHorizontal(key == KeyEvent.KEYCODE_DPAD_RIGHT);
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) openGuide();
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) {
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
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (firstPress) {
                        moveSource(1);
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
