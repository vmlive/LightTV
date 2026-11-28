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


import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LightTV extends Activity {
    private static final URI PLAYLIST_URI = URI.create(BuildConfig.PLAYLIST_URL);
    // Keep the preferences file created by the previous launcher activity.
    private static final String PREFERENCES = "PlayerActivity";
    private static final long GUIDE_REFRESH_MS = 30 * 60 * 1000;
    private static final long GUIDE_FALLBACK_AGE_MS = 24 * 60 * 60 * 1000;
    private static final long GUIDE_STARTUP_LIMIT_MS = 1100;

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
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
    private boolean retryCachedPlaylist;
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
        startupAt = SystemClock.elapsedRealtime();
        if (channels.isEmpty() && !loading) loadChannels(true);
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
        if (!channels.isEmpty()) {
            playSelectedSource();
        }
    }

    @Override
    protected void onStop() {
        closeMenu();
        if (playingChannel != null) {
            getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                    .putString("channel", playingChannel.key).apply();
        }
        playback.release();
        playback = null;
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
        retryCachedPlaylist = false;
        status.setVisibility(View.GONE);
        loader.execute(() -> {
            Playlist result = allowCache ? playlistStore.cached() : null;
            boolean cached = result != null;
            PlaylistStore.Download download = null;
            try {
                if (result == null) {
                    download = playlistStore.fetch();
                    result = download.playlist;
                }
            } catch (IOException | IllegalArgumentException ignored) {
                result = null;
            }
            Playlist loaded = result;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    applyChannels(loaded, cached);
                }
            });
            if (loaded == null || loaded.channels.isEmpty()) return;
            if (download != null) download.save();
            GuideResult guide = loadGuide(loaded);
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) finishStartup(guide);
            });
        });
    }

    private void applyChannels(Playlist loaded, boolean cached) {
        usingCachedPlaylist = cached;
        if (loaded == null || loaded.channels.isEmpty()) {
            loading = false;
            showStatus(R.string.playlist_error);
            return;
        }
        logStartup(cached ? "playlist cached" : "playlist downloaded");
        menu.setEpg(Epg.EMPTY, 0, 0);
        channels = loaded.channels;
        menu.setChannels(channels);
        playingChannel = null;
        String last = getSharedPreferences(PREFERENCES, MODE_PRIVATE).getString("channel", "");
        int restored = 0;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).key.equals(last)) {
                restored = i;
                break;
            }
        }
        selectChannel(restored);
        if (menu.getVisibility() == View.VISIBLE) openGuide();
    }

    private void finishStartup(GuideResult guide) {
        loading = false;
        if (retryCachedPlaylist) {
            usingCachedPlaylist = false;
            loadChannels(false);
            return;
        }
        menu.setEpg(guide.epg, guide.anchor, guide.status);
        if (!guide.sample.isEmpty()) menu.setGuideStatus(guide.status, guide.sample);
        logStartup("programme guide finished");
        if (playback != null) playback.setStartupHold(false);
    }

    private void logStartup(String stage) {
        Log.d("LightTV", stage + " at " + (SystemClock.elapsedRealtime() - startupAt) + " ms");
    }

    private GuideResult loadGuide(Playlist current) {
        if (current.guideUrls.isEmpty()) {
            return new GuideResult(Epg.EMPTY, 0, R.string.no_guide_source, "");
        }
        long now = System.currentTimeMillis();
        Epg closest = guideStore.cached(current, now, GUIDE_REFRESH_MS);
        long closestTime = closest == null ? 0 : closest.timelineAnchor(current.channels, now);
        if (closest != null && closestTime == now) return new GuideResult(closest, 0, 0, "");
        if (closest == null) {
            closest = guideStore.cached(current, now, GUIDE_FALLBACK_AGE_MS);
            closestTime = closest == null ? 0 : closest.timelineAnchor(current.channels, now);
        }

        int result = R.string.guide_download_failed;
        String sample = "";
        long deadline = SystemClock.elapsedRealtime() + GUIDE_STARTUP_LIMIT_MS;
        for (URI address : current.guideUrls) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0 || Thread.currentThread().isInterrupted()) break;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) address.toURL().openConnection();
                int timeout = (int) Math.min(remaining, 550);
                connection.setConnectTimeout(timeout);
                connection.setReadTimeout(timeout);
                connection.setRequestProperty("Accept-Encoding", "gzip");
                try (InputStream input = new GuideInput(connection.getInputStream(), deadline)) {
                    GuideStore.Download download = guideStore.read(input, current);
                    Epg guide = download.guide;
                    if (guide.matches(current.channels)) {
                        long anchor = guide.timelineAnchor(current.channels, now);
                        if (anchor == now) {
                            download.save(address);
                            return new GuideResult(guide, 0, 0, "");
                        }
                        if (closest == null || Math.abs(now - anchor) < Math.abs(now - closestTime)) {
                            closest = guide;
                            closestTime = anchor;
                        }
                    }
                    if (guide.hasProgrammes()) {
                        result = R.string.guide_no_match;
                        if (sample.isEmpty()) sample = guide.identitySample();
                    } else if (result != R.string.guide_no_match) {
                        result = R.string.guide_empty;
                    }
                }
            } catch (IOException | IllegalArgumentException | XmlPullParserException ignored) {
                // Try the next guide within the startup budget.
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        if (closest == null) return new GuideResult(Epg.EMPTY, 0, result, sample);
        return closestTime == now ? new GuideResult(closest, 0, 0, "")
                : new GuideResult(closest, closestTime, R.string.guide_other_date, "");
    }

    private static final class GuideResult {
        final Epg epg;
        final long anchor;
        final int status;
        final String sample;

        GuideResult(Epg epg, long anchor, int status, String sample) {
            this.epg = epg;
            this.anchor = anchor;
            this.status = status;
            this.sample = sample;
        }
    }

    private void selectChannel(int index) {
        retryCachedPlaylist = false;
        channelIndex = wrap(index, channels.size());
        sourceIndex = 0;
        playSelectedSource();
    }

    private void playSelectedSource() {
        alternatives = channels.get(channelIndex).sources.size() - 1;
        tune();
    }

    private void tune() {
        if (playback == null) return;
        Playlist.Channel channel = channels.get(channelIndex);
        status.setVisibility(View.GONE);
        playback.setStartupHold(loading);
        playback.play(channel.sources.get(sourceIndex), PLAYLIST_URI);
    }

    private void tryNextSource(int message) {
        if (alternatives > 0) {
            alternatives--;
            moveSource(1);
            tune();
        } else {
            if (usingCachedPlaylist && initialPlayback) {
                if (loading) retryCachedPlaylist = true;
                else {
                    usingCachedPlaylist = false;
                    loadChannels(false);
                }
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
