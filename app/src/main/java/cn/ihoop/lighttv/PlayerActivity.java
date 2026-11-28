package cn.ihoop.lighttv;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Activity;
import android.app.ActivityManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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
import java.util.concurrent.Future;

public final class PlayerActivity extends Activity {
    private static final URI PLAYLIST_URI = URI.create(BuildConfig.PLAYLIST_URL);
    private static final long GUIDE_REFRESH_MS = 30 * 60 * 1000;
    private static final long GUIDE_START_DELAY_MS = 5000;

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final ExecutorService guideLoader = Executors.newSingleThreadExecutor(task ->
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                task.run();
            }, "LightTV-EPG"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private List<Playlist.Channel> channels = Collections.emptyList();
    private Playlist playlist;
    private Future<?> guideTask;
    private int guideRun;
    private final Runnable guideRefresh = this::refreshGuide;
    private PlaylistStore playlistStore;
    private boolean usingCachedPlaylist;
    private View startup;
    private ProgressBar startupProgress;
    private FrameLayout video;
    private ChannelMenu menu;
    private TextView status;
    private LivePlayback playback;
    private boolean loading;
    private int channelIndex;
    private int sourceIndex;
    private int alternatives;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        playlistStore = new PlaylistStore(getCacheDir(), PLAYLIST_URI);
        setTaskDescription(new ActivityManager.TaskDescription(getString(R.string.app_name)));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        video = new FrameLayout(this);
        video.setFocusable(true);
        root.addView(video, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        video.setOnClickListener(view -> openMenuOrReload());

        startup = startupView();
        root.addView(startup, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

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
        startup.setVisibility(View.VISIBLE);
        startupProgress.setVisibility(View.VISIBLE);
        if (channels.isEmpty() && !loading) loadChannels(true);
        playback = new LivePlayback(video, new LivePlayback.Events() {
            @Override
            public void visible() {
                if (startup.getVisibility() == View.VISIBLE) {
                    startup.setVisibility(View.GONE);
                    main.postDelayed(guideRefresh, GUIDE_START_DELAY_MS);
                }
                status.setVisibility(View.GONE);
                getPreferences(MODE_PRIVATE).edit()
                        .putString("channel", channels.get(channelIndex).key).apply();
            }

            @Override
            public void failed(int message) {
                tryNextSource(message);
            }
        });
        if (!channels.isEmpty()) playSelectedSource();
    }

    @Override
    protected void onStop() {
        closeMenu();
        cancelGuide();
        playback.release();
        playback = null;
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
        if (startup.getVisibility() == View.VISIBLE) startupProgress.setVisibility(View.VISIBLE);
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
            if (download != null) download.save();
        });
    }

    private void applyChannels(Playlist loaded, boolean cached) {
        loading = false;
        usingCachedPlaylist = cached;
        if (loaded == null || loaded.channels.isEmpty()) {
            showStatus(R.string.playlist_error);
            return;
        }
        playlist = loaded;
        cancelGuide();
        menu.setEpg(Epg.EMPTY, 0, loaded.guideUrls.isEmpty() ? R.string.no_guide_source : 0);
        channels = loaded.channels;
        menu.setChannels(channels);
        String last = getPreferences(MODE_PRIVATE).getString("channel", "");
        int restored = 0;
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).key.equals(last)) {
                restored = i;
                break;
            }
        }
        selectChannel(restored);
        if (menu.getVisibility() == View.VISIBLE) menu.open(channels.get(channelIndex));
    }

    private static HttpURLConnection connect(URI address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) address.toURL().openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(12000);
        return connection;
    }

    private void refreshGuide() {
        Playlist current = playlist;
        if (playback == null || current == null || current.guideUrls.isEmpty() || guideTask != null) return;
        if (startup.getVisibility() == View.GONE && status.getVisibility() == View.GONE
                && !playback.isPlaying()) {
            main.postDelayed(guideRefresh, GUIDE_START_DELAY_MS);
            return;
        }
        int run = ++guideRun;
        guideTask = guideLoader.submit(() -> {
            int result = R.string.guide_download_failed;
            String sample = "";
            Epg closest = null;
            long closestTime = 0;
            long now = System.currentTimeMillis();
            for (URI address : current.guideUrls) {
                if (Thread.currentThread().isInterrupted()) return;
                HttpURLConnection connection = null;
                try {
                    connection = connect(address);
                    try (InputStream input = connection.getInputStream()) {
                        Epg guide = Epg.parse(input, current.channels);
                        if (guide.matches(current.channels)) {
                            long anchor = guide.timelineAnchor(current.channels, now);
                            if (anchor == now) {
                                reportGuide(run, guide, 0, 0, "");
                                return;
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
                    // Try the next advertised or server-default XMLTV endpoint.
                } finally {
                    if (connection != null) connection.disconnect();
                }
            }
            reportGuide(run, closest, closestTime, closest == null ? result : R.string.guide_other_date, sample);
        });
    }

    private void cancelGuide() {
        ++guideRun;
        main.removeCallbacks(guideRefresh);
        if (guideTask != null) guideTask.cancel(true);
        guideTask = null;
    }

    private void reportGuide(int run, Epg guide, long anchor, int result, String sample) {
        runOnUiThread(() -> {
            if (run != guideRun || playback == null || isFinishing() || isDestroyed()) return;
            guideTask = null;
            if (guide == null) {
                menu.setGuideStatus(result, sample);
            } else {
                menu.setEpg(guide, anchor, result);
            }
            main.postDelayed(guideRefresh, guide == null ? 60000 : GUIDE_REFRESH_MS);
        });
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
        if (startup.getVisibility() == View.VISIBLE) {
            startupProgress.setVisibility(View.VISIBLE);
            main.removeCallbacks(guideRefresh);
        }
        playback.play(channel.sources.get(sourceIndex), PLAYLIST_URI);
    }

    private void tryNextSource(int message) {
        if (alternatives > 0) {
            alternatives--;
            moveSource(1);
            tune();
        } else {
            if (usingCachedPlaylist && startup.getVisibility() == View.VISIBLE && !loading) {
                usingCachedPlaylist = false;
                loadChannels(false);
                return;
            }
            showStatus(message);
            if (startup.getVisibility() == View.VISIBLE) main.postDelayed(guideRefresh, GUIDE_START_DELAY_MS);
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
        menu.open(channels.isEmpty() ? null : channels.get(channelIndex));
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
        startupProgress.setVisibility(View.INVISIBLE);
        status.setText(text);
        status.setVisibility(View.VISIBLE);
    }

    private View startupView() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        content.setBackgroundResource(R.color.startup_background);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.tv_icon);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        content.addView(icon, new LinearLayout.LayoutParams(dp(84), dp(84)));
        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextColor(Color.WHITE);
        title.setTextSize(27);
        title.setPadding(0, dp(10), 0, dp(12));
        content.addView(title);
        startupProgress = new ProgressBar(this);
        startupProgress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        content.addView(startupProgress, new LinearLayout.LayoutParams(dp(24), dp(24)));
        return content;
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
