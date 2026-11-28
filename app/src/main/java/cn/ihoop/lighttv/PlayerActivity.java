package cn.ihoop.lighttv;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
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
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class PlayerActivity extends Activity {
    private static final String PLAYLIST_PREFERENCE = "playlist_url";
    private static final long GUIDE_REFRESH_MS = 30 * 60 * 1000;

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final ExecutorService guideLoader = Executors.newSingleThreadExecutor(task ->
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                task.run();
            }, "LightTV-EPG"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private List<Playlist.Channel> channels = Collections.emptyList();
    private URI playlistUri;
    private Playlist playlist;
    private Future<?> playlistTask;
    private Future<?> guideTask;
    private int requestId;
    private int guideRun;
    private final Runnable guideRefresh = this::refreshGuide;
    private AlertDialog pairingDialog;
    private PairingServer pairingServer;
    private TextView pairingStatus;
    private int pairingGeneration;
    private final Runnable pairingTimeout = () -> {
        if (pairingDialog != null) pairingDialog.dismiss();
    };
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
        URI saved = PairingServer.playlistUri(getPreferences(MODE_PRIVATE)
                .getString(PLAYLIST_PREFERENCE, null));
        playlistUri = saved == null ? URI.create(BuildConfig.PLAYLIST_URL) : saved;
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
        }, this::openPairing);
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
            public void failed() {
                tryNextSource();
            }
        });
        if (!channels.isEmpty()) playSelectedSource();
        else if (!loading) loadChannels(playlistUri, false);
        refreshGuide();
    }

    @Override
    protected void onStop() {
        if (pairingDialog != null) pairingDialog.dismiss();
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

    private void loadChannels(URI requested, boolean fromPhone) {
        if (playlistTask != null) playlistTask.cancel(true);
        int request = ++requestId;
        loading = true;
        if (channels.isEmpty()) status.setVisibility(View.GONE);
        if (fromPhone && pairingStatus != null) pairingStatus.setText(R.string.pair_checking);
        playlistTask = loader.submit(() -> {
            Playlist result;
            HttpURLConnection connection = null;
            try {
                connection = connect(requested);
                try (InputStreamReader reader = new InputStreamReader(
                        new LimitedInput(connection.getInputStream(), 8 * 1024 * 1024),
                        StandardCharsets.UTF_8)) {
                    result = Playlist.parse(reader, URI.create(connection.getURL().toString()), requested);
                }
            } catch (IOException | IllegalArgumentException ignored) {
                result = null;
            } finally {
                if (connection != null) connection.disconnect();
            }
            Playlist loaded = result;
            runOnUiThread(() -> {
                if (request == requestId && !isFinishing() && !isDestroyed()) {
                    applyChannels(loaded, requested, fromPhone);
                }
            });
        });
    }

    private void applyChannels(Playlist loaded, URI requested, boolean fromPhone) {
        loading = false;
        if (loaded == null || loaded.channels.isEmpty()) {
            if (channels.isEmpty()) showStatus(R.string.playlist_error);
            if (fromPhone) showPairingResult(R.string.pair_failed);
            return;
        }
        playlistUri = requested;
        if (fromPhone) getPreferences(MODE_PRIVATE).edit()
                .putString(PLAYLIST_PREFERENCE, requested.toASCIIString()).apply();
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
        if (fromPhone) closeMenu();
        else if (menu.getVisibility() == View.VISIBLE) menu.open(channels.get(channelIndex));
        refreshGuide();
        if (fromPhone) showPairingResult(R.string.pair_applied);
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
                                reportGuide(run, guide, 0, 0);
                                return;
                            }
                            if (closest == null || Math.abs(now - anchor) < Math.abs(now - closestTime)) {
                                closest = guide;
                                closestTime = anchor;
                            }
                        }
                        if (guide.hasProgrammes()) result = R.string.guide_no_match;
                        else if (result != R.string.guide_no_match) result = R.string.guide_empty;
                    }
                } catch (IOException | IllegalArgumentException | XmlPullParserException ignored) {
                    // Try the next advertised or server-default XMLTV endpoint.
                } finally {
                    if (connection != null) connection.disconnect();
                }
            }
            reportGuide(run, closest, closestTime, closest == null ? result : R.string.guide_other_date);
        });
    }

    private void cancelGuide() {
        ++guideRun;
        main.removeCallbacks(guideRefresh);
        if (guideTask != null) guideTask.cancel(true);
        guideTask = null;
    }

    private void reportGuide(int run, Epg guide, long anchor, int result) {
        runOnUiThread(() -> {
            if (run != guideRun || playback == null || isFinishing() || isDestroyed()) return;
            guideTask = null;
            if (guide == null) {
                menu.setGuideStatus(result);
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
        playback.play(channel.sources.get(sourceIndex), playlistUri);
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
        if (!channels.isEmpty()) openGuide();
        else if (!loading) loadChannels(playlistUri, false);
    }

    private void openGuide() {
        menu.open(channels.isEmpty() ? null : channels.get(channelIndex));
    }

    private void closeMenu() {
        menu.close();
        video.requestFocus();
    }

    private void openPairing() {
        if (pairingDialog != null) return;
        String address = localAddress();
        if (address == null) {
            Toast.makeText(this, R.string.pair_no_network, Toast.LENGTH_LONG).show();
            return;
        }
        int generation = ++pairingGeneration;
        PairingServer server = new PairingServer(address, uri -> main.post(() -> {
            if (generation == pairingGeneration && pairingDialog != null) loadChannels(uri, true);
        }));

        Bitmap qr;
        try {
            server.start();
            qr = pairingCode(server.address());
        } catch (IOException | WriterException ignored) {
            server.stop();
            Toast.makeText(this, R.string.pair_no_network, Toast.LENGTH_LONG).show();
            return;
        }

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(dp(24), dp(8), dp(24), 0);
        ImageView image = new ImageView(this);
        image.setContentDescription(getString(R.string.pair_action));
        image.setImageBitmap(qr);
        content.addView(image, new LinearLayout.LayoutParams(dp(208), dp(208)));
        pairingStatus = new TextView(this);
        pairingStatus.setPadding(0, dp(12), 0, 0);
        pairingStatus.setText(R.string.pair_instruction);
        content.addView(pairingStatus);
        pairingServer = server;
        pairingDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.pair_action)
                .setView(content)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        pairingDialog.setOnDismissListener(dialog -> {
            main.removeCallbacks(pairingTimeout);
            pairingServer.stop();
            pairingServer = null;
            pairingStatus = null;
            pairingDialog = null;
        });
        pairingDialog.show();
        main.postDelayed(pairingTimeout, 300000);
    }

    private String localAddress() {
        ConnectivityManager connectivity = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (connectivity == null) return null;
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
            if (capabilities == null || (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            LinkProperties properties = connectivity.getLinkProperties(network);
            if (properties == null) continue;
            for (LinkAddress link : properties.getLinkAddresses()) {
                InetAddress address = link.getAddress();
                if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                    return address.getHostAddress();
                }
            }
        }
        return null;
    }

    private static Bitmap pairingCode(String address) throws WriterException {
        BitMatrix code = new QRCodeWriter().encode(address, BarcodeFormat.QR_CODE, 320, 320);
        int width = code.getWidth();
        int height = code.getHeight();
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                pixels[y * width + x] = code.get(x, y) ? Color.BLACK : Color.WHITE;
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
    }

    private void showPairingResult(int message) {
        if (pairingStatus != null) pairingStatus.setText(message);
        else if (playback != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        boolean firstPress = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
        if (key == KeyEvent.KEYCODE_MENU) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) openPairing();
            return true;
        }
        if (menu.getVisibility() == View.VISIBLE) {
            if (firstPress && menu.moveVertical(key)) return true;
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
