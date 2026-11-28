package cn.ihoop.lighttv;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Activity;
import android.app.ActivityManager;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
    private static final long BACKGROUND_WAIT_LIMIT_MS = 10000;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final ExecutorService guideLoader = Executors.newSingleThreadExecutor(task ->
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                task.run();
            }, "LightTV-EPG"));
    private final Runnable updateWhenReady = this::refreshWhenReady;
    private Playlist playlist;
    private Playlist deferredPlaylist;
    private boolean backgroundStarted;
    private boolean guideAvailable;
    private boolean guideFresh;
    private int foregroundRun;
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
        backgroundStarted = false;
        foregroundRun++;
        if (deferredPlaylist != null) {
            Playlist latest = deferredPlaylist;
            deferredPlaylist = null;
            applyChannels(latest, false);
        }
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
            prepareBackground();
        }
    }

    @Override
    protected void onStop() {
        foregroundRun++;
        main.removeCallbacks(updateWhenReady);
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
        guideLoader.shutdownNow();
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
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) applyChannels(loaded, cached);
            });
            if (loaded != null) {
                if (cached) playlistStore.migrateIfNeeded(loaded);
                else playlistStore.save(loaded);
            }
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

    private void applyChannels(Playlist loaded, boolean cached) {
        loading = false;
        usingCachedPlaylist = cached;
        if (loaded == null) {
            showStatus(R.string.playlist_error);
            return;
        }
        if (playback != null) logStartup(cached ? "playlist cached" : "playlist downloaded");
        playlist = loaded;
        backgroundStarted = false;
        guideAvailable = false;
        guideFresh = false;
        menu.setEpg(Epg.EMPTY, 0, 0);
        channels = loaded.channels;
        menu.setChannels(channels);
        playingChannel = null;
        String last = getSharedPreferences(PREFERENCES, MODE_PRIVATE).getString("channel", "");
        selectChannel(Math.max(0, loaded.indexOf(last)));
        if (menu.getVisibility() == View.VISIBLE) openGuide();
        prepareBackground();
    }

    private void prepareBackground() {
        Playlist current = playlist;
        if (playback == null || current == null) return;
        int run = foregroundRun;
        guideLoader.execute(() -> {
            long now = System.currentTimeMillis();
            GuideStore.Cached cached = guideStore.cached(current, now, GUIDE_FALLBACK_AGE_MS);
            if (cached == null) return;
            long anchor = cached.epg.timelineAnchor(current.channels, now);
            runOnUiThread(() -> {
                if (!isCurrent(run, current) || guideFresh) return;
                guideAvailable = true;
                guideFresh = cached.age <= GUIDE_REFRESH_MS && anchor == now;
                menu.setEpg(cached.epg, anchor == now ? 0 : anchor,
                        anchor == now ? 0 : R.string.guide_other_date);
            });
        });
        main.removeCallbacks(updateWhenReady);
        main.post(updateWhenReady);
    }

    private void refreshWhenReady() {
        if (playback == null || playlist == null || loading || backgroundStarted) return;
        if (!playback.hasBackgroundHeadroom()
                && SystemClock.elapsedRealtime() - startupAt < BACKGROUND_WAIT_LIMIT_MS) {
            main.postDelayed(updateWhenReady, 350);
            return;
        }
        backgroundStarted = true;
        int run = foregroundRun;
        Playlist before = playlist;
        loader.execute(() -> {
            Playlist refreshed = fetchPlaylist();
            if (refreshed != null && (!refreshed.channels.equals(before.channels)
                    || !refreshed.guideUrls.equals(before.guideUrls))) playlistStore.save(refreshed);
            else if (refreshed != null) playlistStore.migrateIfNeeded(before);
            runOnUiThread(() -> {
                if (!isCurrent(run, before)) return;
                if (refreshed != null) mergePlaylist(refreshed);
                refreshGuide(run, playlist);
            });
        });
    }

    private void mergePlaylist(Playlist refreshed) {
        if (refreshed.channels.equals(channels) && refreshed.guideUrls.equals(playlist.guideUrls)) return;
        Playlist.Channel current = channels.get(channelIndex);
        URI source = current.sources.get(sourceIndex);
        int index = refreshed.indexOf(current.key);
        int newSource = index < 0 ? -1 : refreshed.channels.get(index).sources.indexOf(source);
        if (newSource < 0) {
            deferredPlaylist = refreshed;
            return;
        }
        deferredPlaylist = null;
        guideFresh = false;
        playlist = refreshed;
        channels = refreshed.channels;
        channelIndex = index;
        sourceIndex = newSource;
        alternatives = Math.min(alternatives, channels.get(channelIndex).sources.size() - 1);
        if (playingChannel != null) {
            int playing = refreshed.indexOf(playingChannel.key);
            if (playing >= 0) playingChannel = channels.get(playing);
        }
        menu.replaceChannels(channels, playingChannel);
    }

    private void refreshGuide(int run, Playlist current) {
        if (guideFresh || current.guideUrls.isEmpty()) return;
        guideLoader.execute(() -> {
            GuideResult guide = loadGuide(current);
            runOnUiThread(() -> {
                if (!isCurrent(run, current)) return;
                if (guide.epg != Epg.EMPTY) {
                    guideAvailable = true;
                    guideFresh = true;
                    menu.setEpg(guide.epg, guide.anchor, guide.status);
                } else if (!guideAvailable) {
                    menu.setGuideStatus(guide.status, guide.sample);
                }
                logStartup("programme guide finished");
            });
        });
    }

    private boolean isCurrent(int run, Playlist current) {
        return run == foregroundRun && playback != null && playlist == current
                && !isFinishing() && !isDestroyed();
    }

    private void logStartup(String stage) {
        Log.d("LightTV", stage + " at " + (SystemClock.elapsedRealtime() - startupAt) + " ms");
    }

    private GuideResult loadGuide(Playlist current) {
        if (current.guideUrls.isEmpty()) {
            return new GuideResult(Epg.EMPTY, 0, R.string.no_guide_source, "");
        }
        long now = System.currentTimeMillis();
        Epg closest = null;
        long closestTime = 0;
        int result = R.string.guide_download_failed;
        String sample = "";
        for (URI address : current.guideUrls) {
            if (Thread.currentThread().isInterrupted()) break;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) address.toURL().openConnection();
                connection.setConnectTimeout(4500);
                connection.setReadTimeout(6000);
                connection.setRequestProperty("Accept-Encoding", "gzip");
                try (InputStream input = new GuideInput(connection.getInputStream())) {
                    Epg guide = Epg.parse(input, current.channels);
                    if (guide.matches(current.channels)) {
                        long anchor = guide.timelineAnchor(current.channels, now);
                        if (anchor == now) {
                            if (!Thread.currentThread().isInterrupted()) guideStore.save(address, guide, current);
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
                // Try the next advertised or server-default source.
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
