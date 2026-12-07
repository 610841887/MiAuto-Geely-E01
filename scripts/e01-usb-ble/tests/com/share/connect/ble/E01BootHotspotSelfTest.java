package com.share.connect.ble;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public final class E01BootHotspotSelfTest {
    private static final String KEY = "auto-start-on-boot";

    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();
        File dir = new File(args[0]);
        TestContext context = new TestContext(dir);
        E01ProjectionBoot.setEnabled(context, true);
        check(context.monitors == 1, "arming standby only starts the wake listener");
        E01ProjectionBoot.handleBoot(context, new Intent("com.example.UNRELATED"));
        check(context.starts == 0, "unrelated action ignored");
        E01ProjectionBoot.handleBoot(context, new Intent(Intent.ACTION_BOOT_COMPLETED));
        E01ProjectionBoot.handleBoot(context, new Intent("com.mediatek.intent.action.BOOT_IPO"));
        check(context.starts == 1, "cold boot and duplicate wake share the standby request");
        Field last = E01ProjectionBoot.class.getDeclaredField("lastStandbyRequest");
        last.setAccessible(true);
        last.setLong(null, -5_000L);
        E01ProjectionBoot.handleBoot(context, new Intent("com.mediatek.intent.action.BOOT_IPO"));
        check(context.starts == 2, "separate quick wake resumes standby");
        check(E01UsbBle.radio(context).readyForStandby(), "missing USB device allows system Bluetooth standby");
        check(Boolean.TRUE.equals(E01ProjectionBoot.backupSettings(context, Collections.emptyMap()).get(KEY)),
                "backup reads the E01 setting");
        E01ProjectionBoot.importBootSetting(context, Collections.singletonMap("other", true));
        check(E01ProjectionBoot.enabled(context), "partial backup preserves standby");
        check(E01ProjectionBoot.withoutBootSetting(Collections.singletonMap(KEY, false)).isEmpty(),
                "an E01 import does not enable the older projection startup");
        E01ProjectionBoot.importBootSetting(context, Collections.singletonMap(KEY, false));
        check(!E01ProjectionBoot.enabled(context) && !E01ProjectionBoot.canStartWaitingCarLink(context),
                "imported off stops future standby requests");
        check(E01ProjectionBoot.bootResetKeys(Collections.emptySet(), true).contains(KEY), "reset reports the E01 item");

        MockWifi wifi = new MockWifi(context);
        E01HotspotBand band = new E01HotspotBand(context);
        wifi.cancelOnStationStop = true;
        check(!band.prepare(false, () -> !wifi.cancelled, () -> true), "hotspot cancelled during station shutdown");
        check(wifi.station == WifiManager.WIFI_STATE_ENABLED && !wifi.stationDisablePending && wifi.starts == 0,
                "cancelling compensates a queued Wi-Fi disable without starting the hotspot");
        wifi.cancelOnStationStop = false;
        wifi.cancelOnHotspotStart = true;
        wifi.cancelled = false;
        check(!band.prepare(false, () -> !wifi.cancelled, () -> true), "hotspot start was cancelled");
        check(wifi.station == WifiManager.WIFI_STATE_ENABLED && wifi.ap == 11 && wifi.stops == 1,
                "cancelled AP start is compensated before restoring the station");
        wifi.cancelOnHotspotStart = false;
        wifi.cancelled = false;
        check(band.prepare(false, () -> true, () -> true), "successful hotspot setup");
        check(wifi.ap == 13 && wifi.station == WifiManager.WIFI_STATE_DISABLED && wifi.stops == 1,
                "successful setup retains the active hotspot");
        check(E01UsbBle.selectHotspotFrequency(5180, 2462, 0) == 5180, "measured frequency wins");
        check(E01UsbBle.selectHotspotFrequency(0, 2412, 0) == 2412, "use the SDK's positive frequency");
        check(E01UsbBle.selectHotspotFrequency(0, 0, 0) == -1, "the reply cannot advertise zero");
        verifyQueuedHotspotCancellation(context);
        verifyLateHotspotCancellation(context);
        verifyFrequencyRetry(context);
        verifyExplicitExit(context);
        System.out.println("PASS E01 boot, hotspot recovery, and automatic startup after an explicit exit");
        System.exit(0);
    }

    private static void verifyQueuedHotspotCancellation(TestContext context) throws Exception {
        MockWifi wifi = new MockWifi(context);
        wifi.deferApStart = true;
        wifi.cancelOnHotspotStart = true;
        wifi.rejectNextApStop = true;
        check(!new E01HotspotBand(context).prepare(false, () -> !wifi.cancelled, () -> true),
                "the hotspot start was cancelled before the reported state changed");
        check(wifi.stops == 2 && !wifi.apStartQueued && wifi.station == WifiManager.WIFI_STATE_ENABLED,
                "a rejected stop is retried even while the hotspot still reports off");
    }

    private static void verifyLateHotspotCancellation(TestContext context) throws Exception {
        MockWifi wifi = new MockWifi(context);
        wifi.apStopDelayMs = 2_200L;
        wifi.rejectNextWifiEnable = true;
        AtomicInteger result = new AtomicInteger(-1);
        E01CarLinkNetwork request = new E01CarLinkNetwork(context, false, (offered, status) -> result.set(status));
        wifi.onFirstFrequencyRead = request::cancel;
        request.start();
        await(() -> result.get() != -1);
        check(result.get() == E01ProjectionBoot.NETWORK_UNAVAILABLE && wifi.frequencyReads > 0,
                "frequency read cancellation reaches the connection owner");
        check(wifi.ap == 11 && wifi.station == WifiManager.WIFI_STATE_ENABLED,
                "cancelling during frequency confirmation restores both radios");
        check(wifi.prematureWifiEnables == 0 && wifi.wifiEnables == 2,
                "Wi-Fi restoration waits for the hotspot and retries a rejected request");

        MockWifi offeredWifi = new MockWifi(context);
        result.set(-1);
        new E01CarLinkNetwork(context, false, (offered, status) -> {
            if (status == E01ProjectionBoot.NETWORK_UNAVAILABLE) result.set(status);
            else offered.cancel();
        }).start();
        await(() -> result.get() == E01ProjectionBoot.NETWORK_UNAVAILABLE);
        check(offeredWifi.ap == 11 && offeredWifi.station == WifiManager.WIFI_STATE_ENABLED,
                "the owner can still cancel a prepared result before accepting it");
    }

    private static void verifyFrequencyRetry(TestContext context) throws Exception {
        MockWifi wifi = new MockWifi(context);
        wifi.ap = 13;
        wifi.station = WifiManager.WIFI_STATE_DISABLED;
        context.getSharedPreferences("mi_auto_lowend", 0).edit().putString("transport", "ap").apply();
        AtomicInteger starts = new AtomicInteger();
        E01CarLinkHandoff.Start sdk = new E01CarLinkHandoff.Start() {
            @Override public void start() {
                if (E01CarLinkHandoff.beginStart(context, this)) starts.incrementAndGet();
            }
        };
        sdk.start();
        await(() -> starts.get() == 1);
        check(E01CarLinkDiagnostics.summary().contains("热点就绪 等待确认"), "AP power alone leaves frequency pending");
        check(E01UsbBle.apReplyFrequency(context, 1002, 0, 0) == -1, "missing frequency refuses the reply");
        check(!E01CarLinkHandoff.acceptsCarLinkWork(), "missing reply frequency schedules another preparation");
        await(() -> starts.get() == 2);
        check(E01UsbBle.apReplyFrequency(context, 1002, 2412, 0) == 2412, "SDK frequency can complete the reply");
        check(E01CarLinkDiagnostics.summary().contains("热点就绪 +"), "successful reply marks frequency ready");
        check(E01UsbBle.apReplyFrequency(context, 1002, 0, 0) == -1, "lost frequency schedules a retry");
        check(E01UsbBle.apReplyFrequency(context, 1002, 0, 2412) == 2412, "valid configured fallback can resume the reply");
        check(E01CarLinkHandoff.acceptsCarLinkWork(), "a valid reply cancels the outstanding retry");

        Field owner = field(E01CarLinkHandoff.class, "owner");
        Object lease = owner.get(null);
        int limit = field(E01CarLinkHandoff.class, "MAX_HOTSPOT_RETRIES").getInt(null);
        field(lease.getClass(), "hotspotRetries").setInt(lease, limit - 2);
        check(E01UsbBle.apReplyFrequency(context, 1002, 0, 0) == -1, "missing frequency starts recovery");
        await(() -> starts.get() == 3);
        await(() -> starts.get() == 4);
        await(() -> E01CarLinkDiagnostics.summary().contains("自动重试已用完"));
        check(!E01CarLinkHandoff.acceptsCarLinkWork(), "without another SDK reply the retry budget is exhausted");
    }

    private static void verifyExplicitExit(TestContext context) throws Exception {
        Map<ComponentName, Integer> states = new HashMap<>();
        states.put(new ComponentName(context, "com.andrerinas.openheadunit.app.AutoStartReceiver"),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
        states.put(new ComponentName(context, "com.andrerinas.openheadunit.connection.CarKeyReceiver"),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED);
        Map<ComponentName, Integer> original = new HashMap<>(states);
        context.packages = mockPackages(states);

        E01ProjectionBoot.setEnabled(context, true);
        check(E01ProjectionBoot.requestStandby(context) && E01ProjectionBoot.canStartWaitingCarLink(context),
                "standby is pending before exit");
        int stopped = context.stops;
        check(E01ProjectionBoot.suspendForExit(context) && context.stops == stopped + 1,
                "closing stops the wake service");
        ComponentName wake = new ComponentName(context, "com.andrerinas.openheadunit.app.BootCompleteReceiver");
        check(states.size() == 5 && Integer.valueOf(PackageManager.COMPONENT_ENABLED_STATE_DISABLED).equals(states.get(wake))
                && !states.containsKey(new ComponentName(context, E01ColdBootReceiver.class))
                && !states.containsValue(PackageManager.COMPONENT_ENABLED_STATE_ENABLED),
                "the package manager blocks wake broadcasts and keeps the cold-boot receiver");
        check(!E01ProjectionBoot.canStartWaitingCarLink(context) && !E01ProjectionBoot.prepareForeground(context),
                "closing cancels pending standby and blocks launch until the process exits");
        check(!E01CarLinkHandoff.beginStart(context, () -> { }), "closing rejects queued CarLink work");

        Field exiting = field(E01ProjectionBoot.class, "exiting");
        exiting.setBoolean(null, false);
        TestContext reopened = new TestContext(context.dir);
        reopened.packages = context.packages;
        check(E01ProjectionBoot.enabled(reopened) && !E01ProjectionBoot.allowsBackgroundStart(reopened),
                "exit survives process restart and preserves the boot preference");
        E01ProjectionBoot.handleBoot(reopened, new Intent("com.mediatek.intent.action.QUICKBOOT_POWERON"));
        check(reopened.starts == 0, "quick wake does not restart an explicitly closed app");
        check(E01ProjectionBoot.prepareForeground(reopened) && E01ProjectionBoot.allowsBackgroundStart(reopened)
                && reopened.monitors == 1 && states.equals(original),
                "a launcher open restores the receiver states and re-arms standby");

        check(E01ProjectionBoot.suspendForExit(reopened), "the app can be closed again");
        exiting.setBoolean(null, false);
        field(E01ProjectionBoot.class, "bootDelivered").setBoolean(null, false);
        field(E01ProjectionBoot.class, "lastStandbyRequest").setLong(null, -5_000L);
        TestContext coldBoot = new TestContext(context.dir);
        coldBoot.packages = context.packages;
        E01ColdBootReceiver coldReceiver = new E01ColdBootReceiver();
        coldReceiver.onReceive(coldBoot, new Intent("com.mediatek.intent.action.QUICKBOOT_POWERON"));
        check(coldBoot.starts == 0 && !E01ProjectionBoot.allowsBackgroundStart(coldBoot),
                "the cold-boot component ignores a vendor wake broadcast");
        coldReceiver.onReceive(coldBoot, new Intent(Intent.ACTION_BOOT_COMPLETED));
        check(coldBoot.starts == 1 && E01ProjectionBoot.canStartWaitingCarLink(coldBoot) && states.equals(original),
                "a full reboot restores the receiver states and honors the saved boot preference");
    }

    static PackageManager mockPackages(Map<ComponentName, Integer> states) throws Exception {
        Class<?> threadType = Class.forName("android.app.ActivityThread");
        Object thread = threadType.getMethod("systemMain").invoke(null);
        Object system = threadType.getMethod("getSystemContext").invoke(thread);
        Class<?> serviceType = Class.forName("android.content.pm.IPackageManager");
        Object service = Proxy.newProxyInstance(serviceType.getClassLoader(), new Class<?>[] {serviceType},
                (proxy, method, args) -> {
                    ComponentName component = (ComponentName) args[0];
                    switch (method.getName()) {
                        case "getComponentEnabledSetting":
                            Integer state = states.get(component);
                            return state == null ? PackageManager.COMPONENT_ENABLED_STATE_DEFAULT : state;
                        case "setComponentEnabledSetting":
                            check((Integer) args[2] == PackageManager.DONT_KILL_APP, "keep teardown alive");
                            int next = (Integer) args[1];
                            if (next == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) states.remove(component);
                            else states.put(component, next);
                            return null;
                        default: throw new AssertionError(method.getName());
                    }
                });
        Constructor<?> constructor = Class.forName("android.app.ApplicationPackageManager")
                .getDeclaredConstructor(system.getClass(), serviceType);
        constructor.setAccessible(true);
        return (PackageManager) constructor.newInstance(system, service);
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void await(E01HotspotBand.Check condition) {
        Handler main = new Handler(Looper.getMainLooper());
        long deadline = SystemClock.elapsedRealtime() + 8_000L;
        main.post(new Runnable() {
            @Override public void run() {
                if (condition.ready() || SystemClock.elapsedRealtime() >= deadline) throw new Done();
                main.postDelayed(this, 25L);
            }
        });
        try { Looper.loop(); } catch (Done finished) { }
        check(condition.ready(), "timed out waiting for the CarLink connection state");
    }

    private static final class Done extends RuntimeException {}

    static final class TestContext extends ContextWrapper {
        final File dir;
        final Constructor<?> preferences;
        WifiManager wifi;
        PackageManager packages;
        int starts;
        int monitors;
        int stops;

        TestContext(File dir) throws Exception {
            super(null);
            this.dir = dir;
            preferences = Class.forName("android.app.SharedPreferencesImpl").getDeclaredConstructor(File.class, int.class);
            preferences.setAccessible(true);
        }

        @Override public Context getApplicationContext() { return this; }
        @Override public PackageManager getPackageManager() { return packages; }
        @Override public File getFilesDir() { return dir; }
        @Override public Looper getMainLooper() { return Looper.getMainLooper(); }
        @Override public String getPackageName() { return "com.miauto.e01.test"; }
        @Override public Object getSystemService(String name) { return WIFI_SERVICE.equals(name) ? wifi : null; }
        @Override public Intent registerReceiver(android.content.BroadcastReceiver receiver, android.content.IntentFilter filter) {
            return null;
        }
        @Override public ComponentName startService(Intent intent) {
            if (E01ProjectionBoot.START_RADIO.equals(intent.getAction())) starts++;
            else monitors++;
            return intent.getComponent();
        }
        @Override public boolean stopService(Intent intent) {
            stops++;
            return true;
        }
        private final java.util.Map<String, SharedPreferences> cached = new java.util.HashMap<>();
        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            SharedPreferences existing = cached.get(name);
            if (existing != null) return existing;
            try {
                SharedPreferences made = (SharedPreferences) preferences.newInstance(new File(dir, name + ".xml"), mode);
                cached.put(name, made);
                return made;
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }
    }

    private static final class MockWifi {
        int station = WifiManager.WIFI_STATE_ENABLED;
        int ap = 11;
        int starts;
        int stops;
        long apStopDelayMs;
        long apOffAt;
        int wifiEnables;
        int prematureWifiEnables;
        boolean rejectNextWifiEnable;
        boolean cancelled;
        boolean cancelOnStationStop;
        boolean stationDisablePending;
        boolean cancelOnHotspotStart;
        boolean deferApStart;
        boolean apStartQueued;
        boolean rejectNextApStop;
        int frequencyReads;
        Runnable onFirstFrequencyRead;

        MockWifi(TestContext context) throws Exception {
            Class<?> iwifi = Class.forName("android.net.wifi.IWifiManager");
            Object service = Proxy.newProxyInstance(iwifi.getClassLoader(), new Class<?>[]{iwifi},
                    (proxy, method, params) -> {
                        switch (method.getName()) {
                            case "getWifiServiceMessenger": return null;
                            case "getWifiEnabledState": return station;
                            case "getWifiApEnabledState":
                                if (ap == 10 && SystemClock.elapsedRealtime() >= apOffAt) ap = 11;
                                if (ap == 13 && ++frequencyReads == 2 && onFirstFrequencyRead != null) {
                                    onFirstFrequencyRead.run();
                                }
                                return ap;
                            case "setWifiEnabled":
                                boolean enabled = (Boolean) params[0];
                                if (enabled) {
                                    if (ap != 11) {
                                        prematureWifiEnables++;
                                        return false;
                                    }
                                    wifiEnables++;
                                    if (rejectNextWifiEnable) {
                                        rejectNextWifiEnable = false;
                                        return false;
                                    }
                                    stationDisablePending = false;
                                } else if (cancelOnStationStop) {
                                    cancelled = true;
                                    stationDisablePending = true;
                                    return true;
                                }
                                station = enabled ? WifiManager.WIFI_STATE_ENABLED : WifiManager.WIFI_STATE_DISABLED;
                                return true;
                            case "setWifiApEnabled":
                                if ((Boolean) params[1]) {
                                    starts++;
                                    if (deferApStart) apStartQueued = true;
                                    else ap = 13;
                                    if (cancelOnHotspotStart) cancelled = true;
                                } else {
                                    stops++;
                                    if (rejectNextApStop) {
                                        rejectNextApStop = false;
                                        throw new IllegalStateException("hotspot stop rejected once");
                                    }
                                    apStartQueued = false;
                                    ap = apStopDelayMs == 0 ? 11 : 10;
                                    apOffAt = SystemClock.elapsedRealtime() + apStopDelayMs;
                                }
                                return null;
                            default: throw new AssertionError(method.getName());
                        }
                    });
            Constructor<WifiManager> constructor = WifiManager.class.getDeclaredConstructor(Context.class, iwifi);
            constructor.setAccessible(true);
            context.wifi = constructor.newInstance(context, service);
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
