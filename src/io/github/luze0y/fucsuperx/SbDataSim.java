package io.github.luze0y.fucsuperx;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.util.LinkedHashSet;
import java.util.Set;

/** One main-thread data route and one subscription-bound RAT listener for both bars and styles. */
final class SbDataSim {
    private static final String TAG = "FucSuperX";
    private static SbDataSim current;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Runnable> clients = new LinkedHashSet<>();
    private final ConnectivityManager cm;
    private final TelephonyManager phone;
    private final Active active = new Active();
    private Radio radio;
    private int activeId = -1, routedId = -1, selected = -1;
    private String label = "";
    private Network network;
    private NetworkCapabilities caps;
    private boolean cellular;

    static SbDataSim attach(Context context, Runnable listener) {
        if (current == null) {
            current = new SbDataSim(context);
            current.start();
        }
        current.clients.add(listener);
        return current;
    }

    void detach(Runnable listener) {
        clients.remove(listener);
        if (!clients.isEmpty() || current != this) return;
        current = null;
        main.removeCallbacks(notifyClients);
        main.removeCallbacks(recheck);
        stopRadio();
        try { phone.unregisterTelephonyCallback(active); } catch (RuntimeException ignored) {}
        try { cm.unregisterNetworkCallback(routes); } catch (RuntimeException ignored) {}
    }

    private SbDataSim(Context context) {
        cm = context.getSystemService(ConnectivityManager.class);
        phone = context.getSystemService(TelephonyManager.class);
    }

    Network network() { return network; }
    NetworkCapabilities capabilities() { return caps; }
    boolean cellular() { return cellular; }
    int id() { return selected; }
    String label() { return label; }

    static boolean valid(int id) { return id >= 0 && id != Integer.MAX_VALUE; }

    static int choose(int routed, int active, int configured) {
        if (valid(routed)) return routed;
        if (valid(active)) return active;
        return valid(configured) ? configured : -1;
    }

    static int matchingView(int id, int first, int second) {
        if (!valid(id) || first == second) return -1;
        return first == id ? 0 : second == id ? 1 : -1;
    }

    static String resolveLabel(String radioLabel, String nativeLabel) {
        if (radioLabel.isEmpty()) return nativeLabel;
        // Keep vendor enhancements only inside the verified generation.
        if (nativeLabel != null && (nativeLabel.startsWith(radioLabel)
                || ("4G".equals(radioLabel) && nativeLabel.startsWith("LTE")))) return nativeLabel;
        return radioLabel;
    }

    private final Runnable notifyClients = () -> {
        for (Runnable client : clients.toArray(new Runnable[0])) {
            try { client.run(); }
            catch (RuntimeException e) { Log.w(TAG, "data SIM refresh failed", e); }
        }
    };

    private void changed() {
        main.removeCallbacks(notifyClients);
        main.post(notifyClients);
    }

    private final Runnable recheck = this::readRoute;

    private void start() {
        try {
            phone.registerTelephonyCallback(main::post, active);
        } catch (RuntimeException e) {
            Log.w(TAG, "active SIM callback unavailable", e);
        }
        readRoute();
        try {
            cm.registerDefaultNetworkCallback(routes, main);
        } catch (RuntimeException e) {
            Log.w(TAG, "default network callback unavailable", e);
        }
    }

    void readRoute() {
        if (current != this) return;
        try { activeId = SubscriptionManager.getActiveDataSubscriptionId(); }
        catch (RuntimeException ignored) {}
        try {
            Network n = cm.getActiveNetwork();
            update(n, n == null ? null : cm.getNetworkCapabilities(n));
        } catch (RuntimeException e) {
            select();
        }
    }

    private final class Active extends TelephonyCallback implements TelephonyCallback.ActiveDataSubscriptionIdListener {
        @Override public void onActiveDataSubscriptionIdChanged(int id) {
            if (current != SbDataSim.this) return;
            activeId = id;
            select();
            // The radio and ConnectivityService can report a handoff in either order.
            main.removeCallbacks(recheck);
            main.postDelayed(recheck, 250);
        }
    }

    private final ConnectivityManager.NetworkCallback routes = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities nc) {
            if (current == SbDataSim.this) update(n, nc);
        }

        @Override public void onLost(Network n) {
            if (current == SbDataSim.this && n.equals(network)) update(null, null);
        }
    };

    private void update(Network n, NetworkCapabilities nc) {
        boolean different = !java.util.Objects.equals(n, network) || !java.util.Objects.equals(nc, caps);
        network = n;
        caps = nc;
        cellular = nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                && !nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        routedId = -1;
        if (cellular) {
            try {
                Set<Integer> ids = nc.getSubscriptionIds();
                if (ids.size() == 1) routedId = ids.iterator().next();
            } catch (RuntimeException ignored) {}
        }
        select();
        if (different) changed();
    }

    private void select() {
        int configured = -1;
        if (!valid(routedId) && !valid(activeId)) {
            try { configured = SubscriptionManager.getDefaultDataSubscriptionId(); }
            catch (RuntimeException ignored) {}
        }
        int next = choose(routedId, activeId, configured);
        if (next == selected && (radio != null || !valid(next))) return;
        stopRadio();
        selected = next;
        label = "";
        if (valid(next) && phone != null) {
            try {
                radio = new Radio(phone.createForSubscriptionId(next));
                radio.manager.registerTelephonyCallback(main::post, radio);
            } catch (RuntimeException e) {
                stopRadio();
                Log.w(TAG, "data SIM display callback unavailable", e);
                try {
                    int type = phone.createForSubscriptionId(next).getDataNetworkType();
                    label = SbCapsule.networkName(type);
                } catch (RuntimeException ignored) {}
            }
        }
        changed();
    }

    private void stopRadio() {
        Radio old = radio;
        radio = null;
        if (old != null) {
            try { old.manager.unregisterTelephonyCallback(old); } catch (RuntimeException ignored) {}
        }
    }

    private final class Radio extends TelephonyCallback implements TelephonyCallback.DisplayInfoListener {
        final TelephonyManager manager;
        Radio(TelephonyManager manager) { this.manager = manager; }

        @Override public void onDisplayInfoChanged(TelephonyDisplayInfo info) {
            // Reject late callbacks even after A -> B -> A.
            if (radio != this || current != SbDataSim.this) return;
            String next = SbCapsule.typeName(info);
            if (next.equals(label)) return;
            label = next;
            int slot = -1;
            try { slot = SubscriptionManager.getSlotIndex(selected); } catch (RuntimeException ignored) {}
            Log.i(TAG, "data SIM slot=" + slot
                    + " source=" + (valid(routedId) ? "route" : valid(activeId) ? "active" : "default")
                    + " RAT=" + label);
            changed();
        }
    }
}
