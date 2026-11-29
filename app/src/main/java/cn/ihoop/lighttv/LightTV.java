package cn.ihoop.lighttv;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.nsd.NsdManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LightTV extends Activity {
    // Keep the preferences file created by the previous launcher activity.
    private static final String PREFERENCES = "PlayerActivity";
    private static final String SERVER_KEY = "playlist_url";
    private static final long GUIDE_FALLBACK_AGE_MS = 24 * 60 * 60 * 1000;
    private static final long DISCOVERY_VERIFICATION_MS = 2000;

    private enum LoadMode { RESTORE, RELOAD, DISCOVERED, MANUAL }

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final GuideStore.Listener guideListener = guide -> main.post(() -> onGuideSaved(guide));
    private final SourceRecovery sourceRecovery = new SourceRecovery();
    private SharedPreferences preferences;
    private URI serverAddress;
    private Playlist playlist;
    private List<Playlist.Channel> channels = Collections.emptyList();
    private Playlist.Channel playingChannel;
    private PlaylistStore playlistStore;
    private GuideStore guideStore;
    private GuideStore.Cached pendingGuide;
    private boolean initialPlayback;
    private FrameLayout video;
    private ChannelMenu menu;
    private TextView status;
    private LivePlayback playback;
    private boolean loading;
    private LanDiscovery discovery;
    private PlaylistStore.Request loadRequest;
    private Runnable verifyTimeout;
    private AlertDialog serverDialog;
    private boolean needsServer;
    private long startupAt;
    private int channelIndex;
    private int sourceIndex;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE);
        String stored = preferences.getString(SERVER_KEY, BuildConfig.PLAYLIST_URL);
        if (!stored.isEmpty()) {
            try {
                serverAddress = ServerAddress.entered(stored, "");
            } catch (IllegalArgumentException ignored) {
                // A usable address can be rediscovered when starting.
            }
        }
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

        video.setOnClickListener(view -> openMenuOrServerInput());

        status = overlayText();
        status.setOnClickListener(view -> openMenuOrServerInput());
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
        GuideStore.observe(guideListener);
        PlaylistStore.cancelStandbyRefresh();
        startupAt = SystemClock.elapsedRealtime();
        if (serverAddress != null) loadChannels(serverAddress, LoadMode.RESTORE);
        playback = new LivePlayback(video, new LivePlayback.Events() {
            @Override
            public void visible() {
                if (initialPlayback) logStartup("first playing frame");
                initialPlayback = false;
                playingChannel = channels.get(channelIndex);
                sourceRecovery.playing();
                needsServer = false;
                status.setVisibility(View.GONE);
            }

            @Override
            public void failed(int message) {
                tryNextSource(message);
            }
        });
        if (serverAddress == null) discoverServer();
    }

    @Override
    protected void onStop() {
        GuideStore.stopObserving(guideListener);
        pendingGuide = null;
        cancelServerWork();
        if (serverDialog != null) serverDialog.dismiss();
        closeMenu();
        if (playingChannel != null) {
            preferences.edit().putString("channel", playingChannel.key).apply();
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

    private void cancelServerWork() {
        if (discovery != null) {
            discovery.cancel();
            discovery = null;
        }
        if (loadRequest != null) {
            loadRequest.cancel();
            loadRequest = null;
        }
        if (verifyTimeout != null) {
            main.removeCallbacks(verifyTimeout);
            verifyTimeout = null;
        }
        loading = false;
    }

    private void discoverServer() {
        cancelServerWork();
        loading = true;
        needsServer = false;
        status.setVisibility(View.GONE);
        discovery = new LanDiscovery((NsdManager) getSystemService(NSD_SERVICE), servers -> {
            discovery = null;
            loading = false;
            Log.d("LightTV", "LAN discovery resolved " + servers.size() + " server(s)");
            if (servers.isEmpty()) showServerInput(serverAddress, R.string.server_discovery_failed);
            else if (servers.size() == 1) loadChannels(servers.get(0).address, LoadMode.DISCOVERED);
            else showDiscoveredServers(servers);
        });
        discovery.start();
    }

    private void loadChannels(URI address, LoadMode mode) {
        String channelToRestore = mode == LoadMode.RELOAD ? channels.get(channelIndex).key
                : preferences.getString("channel", "");
        cancelServerWork();
        loading = true;
        needsServer = false;
        status.setVisibility(View.GONE);
        PlaylistStore store = new PlaylistStore(getCacheDir(), address);
        PlaylistStore.Request request = new PlaylistStore.Request();
        loadRequest = request;
        if (mode == LoadMode.DISCOVERED) {
            verifyTimeout = () -> {
                cancelServerWork();
                showServerInput(address, R.string.server_unavailable);
            };
            main.postDelayed(verifyTimeout, DISCOVERY_VERIFICATION_MS);
        }
        loader.execute(() -> {
            if (!request.isActive()) return;
            Playlist cached = mode == LoadMode.RESTORE ? store.cached() : null;
            try {
                Playlist loaded = cached != null ? cached : store.fetch(request, mode == LoadMode.DISCOVERED);
                if (loaded.channels.isEmpty()) throw new IOException("Empty playlist");
                if (!request.isActive()) return;
                if (cached == null) store.save(loaded);
                else store.migrateIfNeeded(loaded);
                GuideStore.Cached guide = guideStore.cached(loaded, System.currentTimeMillis(), GUIDE_FALLBACK_AGE_MS);
                main.post(() -> {
                    if (loadRequest != request) return;
                    cancelServerWork();
                    serverAddress = address;
                    playlistStore = store;
                    if (mode == LoadMode.MANUAL || mode == LoadMode.DISCOVERED) {
                        preferences.edit().putString(SERVER_KEY, address.toASCIIString()).apply();
                    }
                    applyChannels(loaded, cached != null, guide, channelToRestore, mode);
                });
            } catch (PlaylistStore.AuthenticationRequired missingToken) {
                main.post(() -> onServerLoadFailure(request, address, mode, R.string.server_token_required));
            } catch (IOException | IllegalArgumentException failure) {
                main.post(() -> onServerLoadFailure(request, address, mode, R.string.server_unavailable));
            }
        });
    }

    private void onServerLoadFailure(PlaylistStore.Request request, URI address, LoadMode mode, int message) {
        if (loadRequest != request) return;
        cancelServerWork();
        if (message != R.string.server_token_required && mode == LoadMode.RESTORE) {
            discoverServer();
        } else {
            showServerInput(address, message);
        }
    }

    private void showDiscoveredServers(List<LanDiscovery.Server> servers) {
        if (isFinishing() || playback == null) return;
        needsServer = true;
        String[] labels = new String[servers.size()];
        for (int i = 0; i < servers.size(); i++) {
            LanDiscovery.Server server = servers.get(i);
            labels[i] = server.name + " · " + server.address.getRawAuthority();
        }
        showServerDialog(new AlertDialog.Builder(this)
                .setTitle(R.string.server_choose)
                .setItems(labels, (dialog, index) -> loadChannels(servers.get(index).address, LoadMode.DISCOVERED))
                .setNegativeButton(R.string.server_input_title, (dialog, button) -> showServerInput(serverAddress, 0))
                .create());
    }

    private void showServerInput(URI suggested, int message) {
        if (isFinishing() || playback == null) return;
        closeMenu();
        needsServer = true;
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(24), dp(12), dp(24), dp(8));
        EditText address = serverField(R.string.server_address_hint, InputType.TYPE_TEXT_VARIATION_URI);
        EditText token = serverField(R.string.server_token_hint, InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (suggested != null) {
            address.setText(ServerAddress.withoutToken(suggested));
            address.setSelection(address.length());
        }
        fields.addView(address);
        fields.addView(token);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(R.string.server_input_title)
                .setView(fields)
                .setPositiveButton(R.string.server_connect, null)
                .setNegativeButton(R.string.server_search_again, (dialog, button) -> discoverServer());
        if (message != 0) builder.setMessage(message);
        AlertDialog dialog = builder.create();
        showServerDialog(dialog);
        if (message == R.string.server_token_required) token.requestFocus();
        else address.requestFocus();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            URI entered;
            try {
                entered = ServerAddress.entered(address.getText().toString(), token.getText().toString());
            } catch (IllegalArgumentException invalid) {
                address.setError(getString(R.string.server_invalid_address));
                address.requestFocus();
                return;
            }
            dialog.dismiss();
            loadChannels(entered, LoadMode.MANUAL);
        });
    }

    private EditText serverField(int hint, int variation) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        field.setHint(hint);
        return field;
    }

    private void showServerDialog(AlertDialog dialog) {
        if (serverDialog != null) serverDialog.dismiss();
        serverDialog = dialog;
        status.setVisibility(View.GONE);
        dialog.setOnDismissListener(ignored -> {
            if (serverDialog != dialog) return;
            serverDialog = null;
            if (needsServer && !loading && playback != null) showStatus(R.string.server_input_hint);
        });
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }

    private void applyChannels(Playlist loaded, boolean cached, GuideStore.Cached guide,
            String channelToRestore, LoadMode mode) {
        if (playback != null) logStartup(cached ? "playlist cached" : "playlist downloaded");
        playlist = loaded;
        if (pendingGuide != null && loaded.guideUrls.contains(pendingGuide.source)) guide = pendingGuide;
        pendingGuide = null;
        updateGuide(loaded, guide);
        channels = loaded.channels;
        menu.setChannels(channels);
        playingChannel = null;
        int index = Math.max(0, loaded.indexOf(channelToRestore));
        sourceRecovery.playlistLoaded(cached, mode == LoadMode.RELOAD ? channels.get(index).key : null);
        selectChannel(index);
        if (menu.getVisibility() == View.VISIBLE) openGuide();
    }

    private void onGuideSaved(GuideStore.Cached guide) {
        if (playback == null || isFinishing()) return;
        if (loading) {
            pendingGuide = guide;
        } else if (playlist != null && playlist.guideUrls.contains(guide.source)) {
            updateGuide(playlist, guide);
        }
    }

    private void updateGuide(Playlist selected, GuideStore.Cached guide) {
        if (guide == null) {
            menu.setEpg(Epg.EMPTY, 0, selected.guideUrls.isEmpty()
                    ? R.string.no_guide_source : R.string.guide_after_playback);
        } else {
            long now = System.currentTimeMillis();
            long anchor = guide.epg.timelineAnchor(selected.channels, now);
            menu.setEpg(guide.epg, anchor == now ? 0 : anchor,
                    anchor == now ? 0 : R.string.guide_other_date);
        }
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
        needsServer = false;
        sourceRecovery.tune(channels.get(channelIndex).sources.size());
        tune();
    }

    private void tune() {
        if (playback == null || loading) return;
        Playlist.Channel channel = channels.get(channelIndex);
        status.setVisibility(View.GONE);
        playback.play(channel.sources.get(sourceIndex), serverAddress);
    }

    private void tryNextSource(int message) {
        if (loading || channels.isEmpty()) return;
        switch (sourceRecovery.failed(channels.get(channelIndex).key, message == R.string.decoder_error)) {
            case NEXT_SOURCE:
                moveSource(1);
                tune();
                break;
            case RELOAD_PLAYLIST:
                loadChannels(serverAddress, LoadMode.RELOAD);
                break;
            case OPEN_SERVER_INPUT:
                showServerInput(serverAddress, R.string.server_streams_unavailable);
                break;
            case SHOW_DECODER_ERROR:
                showStatus(R.string.decoder_error);
                break;
            case SHOW_STREAM_ERROR:
                needsServer = true;
                showStatus(message);
                break;
        }
    }

    private void moveSource(int direction) {
        sourceIndex = wrap(sourceIndex + direction, channels.get(channelIndex).sources.size());
    }

    private static int wrap(int index, int size) {
        return (index + size) % size;
    }

    private void openMenuOrServerInput() {
        if (loading) return;
        if (needsServer || channels.isEmpty()) showServerInput(serverAddress, 0);
        else openGuide();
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
            if (!channels.isEmpty() && event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                openGuide();
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) openMenuOrServerInput();
            return true;
        }
        if (!loading && !channels.isEmpty()) {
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
