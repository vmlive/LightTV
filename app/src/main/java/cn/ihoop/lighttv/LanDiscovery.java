package cn.ihoop.lighttv;

import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

final class LanDiscovery implements NsdManager.DiscoveryListener {
    private static final String SERVICE_TYPE = "_lighttv._tcp";
    private static final long SEARCH_TIMEOUT_MS = 4000;
    private static final long ADDITIONAL_RESULTS_MS = 500;

    interface Listener {
        void found(List<Server> servers);
    }

    static final class Server {
        final String name;
        final URI address;

        Server(String name, URI address) {
            this.name = name;
            this.address = address;
        }
    }

    private final NsdManager manager;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable finish = this::finish;
    private final Queue<NsdServiceInfo> pending = new ArrayDeque<>();
    private final Set<String> seen = new HashSet<>();
    private final Map<URI, Server> servers = new LinkedHashMap<>();
    private NsdManager.ResolveListener resolution;
    private boolean active;

    LanDiscovery(NsdManager manager, Listener listener) {
        this.manager = manager;
        this.listener = listener;
    }

    void start() {
        if (manager == null) {
            listener.found(Collections.emptyList());
            return;
        }
        active = true;
        main.postDelayed(finish, SEARCH_TIMEOUT_MS);
        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, this);
        } catch (IllegalArgumentException | IllegalStateException | SecurityException unavailable) {
            finish();
        }
    }

    void cancel() {
        if (!active) return;
        active = false;
        main.removeCallbacks(finish);
        try {
            manager.stopServiceDiscovery(this);
        } catch (IllegalArgumentException | IllegalStateException | SecurityException ignored) {
            // Discovery may have already stopped in the system service.
        }
        if (Build.VERSION.SDK_INT >= 34 && resolution != null) {
            try {
                manager.stopServiceResolution(resolution);
            } catch (IllegalArgumentException | IllegalStateException | SecurityException ignored) {
                // The system may already have completed resolution.
            }
        }
        resolution = null;
    }

    private void finish() {
        if (!active) return;
        cancel();
        listener.found(new ArrayList<>(servers.values()));
    }

    @Override
    public void onServiceFound(NsdServiceInfo service) {
        main.post(() -> {
            if (!active || seen.size() >= 16 || !seen.add(service.getServiceName())) return;
            pending.add(service);
            resolveNext();
        });
    }

    @SuppressWarnings("deprecation")
    private void resolveNext() {
        if (resolution != null || pending.isEmpty()) return;
        resolution = new NsdManager.ResolveListener() {
            @Override
            public void onResolveFailed(NsdServiceInfo service, int code) {
                main.post(() -> resolved(this, null));
            }

            @Override
            public void onServiceResolved(NsdServiceInfo service) {
                main.post(() -> resolved(this, service));
            }
        };
        try {
            manager.resolveService(pending.remove(), resolution);
        } catch (IllegalArgumentException | IllegalStateException | SecurityException unavailable) {
            finish();
        }
    }

    private void resolved(NsdManager.ResolveListener completed, NsdServiceInfo service) {
        if (!active || completed != resolution) return;
        resolution = null;
        if (service != null) addServer(service);
        resolveNext();
    }

    @SuppressWarnings("deprecation")
    private void addServer(NsdServiceInfo service) {
        List<InetAddress> addresses = Build.VERSION.SDK_INT >= 34
                ? new ArrayList<>(service.getHostAddresses()) : new ArrayList<>();
        if (addresses.isEmpty() && service.getHost() != null) addresses.add(service.getHost());
        // Many TVs have IPv4 LAN access even when the server also advertises IPv6.
        InetAddress best = null;
        for (InetAddress address : addresses) {
            if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isMulticastAddress()) continue;
            if (best == null) best = address;
            if (address instanceof Inet4Address) {
                best = address;
                break;
            }
        }
        if (best == null) return;
        try {
            URI url = ServerAddress.advertised(best.getHostAddress(), service.getPort(),
                    service.getAttributes().get("path"));
            if (servers.isEmpty()) main.postDelayed(finish, ADDITIONAL_RESULTS_MS);
            if (!servers.containsKey(url)) servers.put(url, new Server(service.getServiceName(), url));
        } catch (IllegalArgumentException ignored) {
            // Ignore invalid advertisements and finish within the same discovery window.
        }
    }

    @Override public void onDiscoveryStarted(String type) {}
    @Override public void onDiscoveryStopped(String type) { main.post(finish); }
    @Override public void onStartDiscoveryFailed(String type, int code) { main.post(finish); }
    @Override public void onStopDiscoveryFailed(String type, int code) {}
    @Override public void onServiceLost(NsdServiceInfo service) {}
}
