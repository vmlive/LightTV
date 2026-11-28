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
import android.widget.TextView;


import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class PlayerActivity extends Activity {
    private static final URI PLAYLIST_URI = URI.create(BuildConfig.PLAYLIST_URL);
    private static final long GUIDE_REFRESH_MS = 30 * 60 * 1000;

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
        setTaskDescription(new ActivityManager.TaskDescription(getString(R.string.app_name)));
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
        playback = new LivePlayback(video, new LivePlayback.Events() {
            @Override
            public void visible() {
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
        else if (!loading) loadChannels();
        refreshGuide();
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

    private void loadChannels() {
        loading = true;
        if (channels.isEmpty()) status.setVisibility(View.GONE);
        loader.execute(() -> {
            Playlist result;
            HttpURLConnection connection = null;
            try {
                connection = connect(PLAYLIST_URI);
                try (InputStreamReader reader = new InputStreamReader(
                        new LimitedInput(connection.getInputStream(), 8 * 1024 * 1024),
                        StandardCharsets.UTF_8)) {
                    result = Playlist.parse(reader, URI.create(connection.getURL().toString()), PLAYLIST_URI);
                }
            } catch (IOException | IllegalArgumentException ignored) {
                result = null;
            } finally {
                if (connection != null) connection.disconnect();
            }
            Playlist loaded = result;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    applyChannels(loaded);
                }
            });
        });
    }

    private void applyChannels(Playlist loaded) {
        loading = false;
        if (loaded == null || loaded.channels.isEmpty()) {
            if (channels.isEmpty()) showStatus(R.string.playlist_error);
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
        refreshGuide();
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
        playback.play(channel.sources.get(sourceIndex), PLAYLIST_URI);
    }

    private void tryNextSource(int message) {
        if (alternatives > 0) {
            alternatives--;
            moveSource(1);
            tune();
        } else {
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
        else if (!loading) loadChannels();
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
