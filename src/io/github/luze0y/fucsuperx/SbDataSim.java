package io.github.luze0y.fucsuperx;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.telephony.ServiceState;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.util.LinkedHashSet;
import java.util.Set;

/** 顶栏和锁屏共用一份默认数据卡监听。路由决定是否显示蜂窝网络，卡槽顺序不参与制式选择。 */
final class SbDataSim {
    private static final String TAG = "FucSuperX";
    private static final String ACTION_DDS = "android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED";
    private static SbDataSim current;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Runnable> clients = new LinkedHashSet<>();
    private final ConnectivityManager cm;
    private final TelephonyManager phone;
    private final Active active = new Active();
    private Radio radio;
    private int activeId = -1, routedId = -1, configuredId = -1, selected = -1;
    private String fallbackLabel = "";
    private boolean nativeFallback;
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
        try { app.unregisterReceiver(defaultChanged); } catch (RuntimeException ignored) {}
        try { phone.unregisterTelephonyCallback(active); } catch (RuntimeException ignored) {}
        try { cm.unregisterNetworkCallback(routes); } catch (RuntimeException ignored) {}
    }

    private SbDataSim(Context context) {
        app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        cm = context.getSystemService(ConnectivityManager.class);
        phone = context.getSystemService(TelephonyManager.class);
    }

    Network network() { return network; }
    NetworkCapabilities capabilities() { return caps; }
    boolean cellular() { return cellular; }
    int id() { return selected; }
    String label() { return radio == null ? fallbackLabel : radio.display.visibleLabel(); }
    boolean allowNativeFallback() { return nativeFallback; }

    static boolean valid(int id) { return id >= 0 && id != Integer.MAX_VALUE; }

    static int choose(int routed, int active, int configured) {
        // 与 OriginOS 的 SimpleNetworkTypeViewModel 一致。副卡临时路由和 VPN 不改变用户选定的数据卡。
        if (valid(configured)) return configured;
        if (valid(routed) && valid(active) && routed != active) return -1;
        if (valid(routed)) return routed;
        return valid(active) ? active : -1;
    }

    static int compareSlots(int slotA, int idA, int slotB, int idB) {
        int a = slotA < 0 ? Integer.MAX_VALUE : slotA;
        int b = slotB < 0 ? Integer.MAX_VALUE : slotB;
        return a == b ? Integer.compare(idA, idB) : Integer.compare(a, b);
    }

    static int level(int value) { return Math.max(0, Math.min(4, value)); }

    static int matchingView(int id, int first, int second) {
        if (!valid(id) || !dual(first, second)) return -1;
        return first == id ? 0 : second == id ? 1 : -1;
    }

    static boolean dual(int first, int second) {
        return valid(first) && valid(second) && first != second;
    }

    // 每次重新绑定都创建新状态，即使 A → B → A，上一轮 A 的迟到事件也无法写入新状态。
    static final class Display {
        String label = "";
        boolean inService, dataEnabled = true;

        String visibleLabel() {
            return inService && dataEnabled ? label : "";
        }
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

    // 只开原生堆叠时也需要监听切卡广播。始终重读系统值，不使用广播携带的订阅号。
    private final BroadcastReceiver defaultChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (current != SbDataSim.this || !ACTION_DDS.equals(intent.getAction())) return;
            readRoute();
            main.removeCallbacks(recheck);
            main.postDelayed(recheck, 250);
        }
    };

    private void start() {
        try {
            IntentFilter filter = new IntentFilter(ACTION_DDS);
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(defaultChanged, filter, null, main, Context.RECEIVER_EXPORTED);
            } else {
                app.registerReceiver(defaultChanged, filter, null, main);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "default SIM broadcast unavailable", e);
        }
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
        if (cellular && !nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            try {
                Set<Integer> ids = nc.getSubscriptionIds();
                if (ids.size() == 1) routedId = ids.iterator().next();
            } catch (RuntimeException ignored) {}
        }
        select();
        if (different) changed();
    }

    private void select() {
        try { configuredId = SubscriptionManager.getDefaultDataSubscriptionId(); }
        catch (RuntimeException ignored) {}
        int next = choose(routedId, activeId, configuredId);
        if (next == selected && (radio != null || !valid(next))) return;
        stopRadio();
        selected = next;
        fallbackLabel = "";
        nativeFallback = false;
        if (valid(next) && phone != null) {
            try {
                radio = new Radio(phone.createForSubscriptionId(next));
                radio.manager.registerTelephonyCallback(main::post, radio);
            } catch (RuntimeException e) {
                stopRadio();
                Log.w(TAG, "data SIM display callback unavailable", e);
                try {
                    TelephonyManager tm = phone.createForSubscriptionId(next);
                    if (tm.isDataEnabled()) {
                        ServiceState state = tm.getServiceState();
                        nativeFallback = state == null || state.getState() == ServiceState.STATE_IN_SERVICE;
                        if (nativeFallback) fallbackLabel = SbCapsule.networkName(tm.getDataNetworkType());
                    }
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

    private final class Radio extends TelephonyCallback implements TelephonyCallback.DisplayInfoListener,
            TelephonyCallback.ServiceStateListener, TelephonyCallback.UserMobileDataStateListener {
        final TelephonyManager manager;
        final Display display = new Display();
        Radio(TelephonyManager manager) {
            this.manager = manager;
            try { display.dataEnabled = manager.isDataEnabled(); } catch (RuntimeException ignored) {}
        }

        @Override public void onUserMobileDataStateChanged(boolean enabled) {
            if (radio != this || current != SbDataSim.this || display.dataEnabled == enabled) return;
            display.dataEnabled = enabled;
            changed();
        }

        @Override public void onServiceStateChanged(ServiceState state) {
            if (radio != this || current != SbDataSim.this) return;
            boolean available = state.getState() == ServiceState.STATE_IN_SERVICE;
            if (available == display.inService) return;
            display.inService = available;
            changed();
        }

        @Override public void onDisplayInfoChanged(TelephonyDisplayInfo info) {
            // Reject late callbacks even after A -> B -> A.
            if (radio != this || current != SbDataSim.this) return;
            String next = SbCapsule.typeName(info);
            if (next.equals(display.label)) return;
            display.label = next;
            int slot = -1;
            try { slot = SubscriptionManager.getSlotIndex(selected); } catch (RuntimeException ignored) {}
            Log.i(TAG, "data SIM slot=" + slot
                    + " source=" + (valid(configuredId) ? "default" : valid(routedId) ? "route" : "active")
                    + " RAT=" + next);
            changed();
        }
    }
}
