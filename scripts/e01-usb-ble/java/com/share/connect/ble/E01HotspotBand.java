package com.share.connect.ble;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Keeps the car's saved hotspot configuration while applying the E01 channel preference. */
final class E01HotspotBand {
    private static final String TAG = "MiAuto/E01HotspotBand";
    private static final String ORIGINAL = "originalChannel";
    private static final String PENDING_WRITE = "pendingChannelWrite";
    private static final String PENDING_STOP = "pendingHotspotStop";
    private static final String PENDING_ROLLBACK = "pendingRadioRollback";
    private static final int STOP_CANCELLED_AP = 1;
    private static final int RESTORE_WIFI = 2;
    private static final int WAIT_FOR_AP_OFF = 4;
    private static final int AP_STOPPING = 10;
    private static final int AP_OFF = 11;
    private static final int AP_STARTING = 12;
    private static final int AP_ON = 13;
    private static final int CHANNEL_5_GHZ = 149;
    private static final int FREQUENCY_5_GHZ = 5745;

    interface Check { boolean ready(); }

    private final Context context;
    private final WifiManager wifi;
    private final SharedPreferences journal;

    E01HotspotBand(Context context) {
        this.context = context;
        wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        journal = context.getSharedPreferences("e01-hotspot-band", Context.MODE_PRIVATE);
    }

    boolean prepare(boolean prefer5Ghz, Check current, Check accept) {
        if (!current.ready()) return false;
        if (Build.VERSION.SDK_INT > 22) return accept.ready();
        if (wifi == null) return false;
        int pending = journal.getInt(PENDING_ROLLBACK, 0);
        if (pending != 0) {
            int remaining = restoreRadios(pending, current);
            if (remaining != pending) journal.edit().putInt(PENDING_ROLLBACK, remaining).apply();
            if (remaining != 0 || !current.ready()) return false;
        }
        if (journal.getBoolean(PENDING_STOP, false)) recoverStoppedHotspot();
        if (journal.getBoolean(PENDING_STOP, false) || !current.ready()) return false;
        if (prepareChannel(prefer5Ghz, current, accept)) return true;
        return !journal.getBoolean(PENDING_STOP, false) && journal.getInt(PENDING_ROLLBACK, 0) == 0
                && enable(4_000L, true, current, accept);
    }

    private boolean prepareChannel(boolean prefer5Ghz, Check current, Check accept) {
        int saved = journal.getInt(ORIGINAL, -1);
        boolean pendingWrite = journal.getBoolean(PENDING_WRITE, false);
        if (!prefer5Ghz && saved < 0) return false;
        if (!waitUntil(2_000L, current, () -> apOn() || apOff())) return false;
        boolean wasOn = apOn();
        int frequency = wasOn ? E01WifiCompat.legacyApFrequency(context) : 0;
        if (prefer5Ghz && !pendingWrite && frequency >= 5_000) return current.ready() && accept.ready();
        if (prefer5Ghz && !E01WifiCompat.tetherChannelOverride().isEmpty()) {
            Log.i(TAG, "Following the existing system hotspot channel override");
            return false;
        }
        WifiConfiguration config = configuration();
        Field channel = channelField(config);
        if (channel == null || !canPreserveCredentials(config)) {
            Log.w(TAG, "Hotspot channel configuration unavailable");
            return false;
        }
        int before = readChannel(channel, config);
        if (before < 0) return false;
        if (!prefer5Ghz && before != CHANNEL_5_GHZ && before != saved) {
            if (!pendingWrite) journal.edit().remove(ORIGINAL).apply();
            return false;
        }
        int wanted = prefer5Ghz ? CHANNEL_5_GHZ : saved;
        boolean needsWrite = wanted != before || pendingWrite;
        boolean wrongBand = frequency != 0 && (prefer5Ghz ? frequency < 5_000
                : frequency == FREQUENCY_5_GHZ && before != CHANNEL_5_GHZ);
        if (!needsWrite && !wrongBand && (wasOn || !prefer5Ghz)) {
            if (!prefer5Ghz) journal.edit().remove(ORIGINAL).remove(PENDING_WRITE).apply();
            return wasOn && current.ready() && accept.ready();
        }
        if (!current.ready()) return false;
        int original = saved >= 0 && (!prefer5Ghz || before == CHANNEL_5_GHZ) ? saved : before;
        if (original != CHANNEL_5_GHZ
                && !journal.edit().putInt(ORIGINAL, original).putBoolean(PENDING_WRITE, true).commit()) {
            return false;
        }

        boolean queued = false;
        boolean confirmed = false;
        boolean stopAccepted = false;
        boolean requestedStart = false;
        boolean ready = false;
        try {
            if (needsWrite) {
                queued = writeChannel(config, channel, wanted);
                confirmed = queued && awaitChannel(channel, wanted, before != wanted, current);
                if (!confirmed) {
                    Log.w(TAG, "System did not confirm hotspot channel " + wanted);
                    return false;
                }
            }
            if (!current.ready()) return false;
            if (wasOn) {
                if (!journal.edit().putBoolean(PENDING_STOP, true).commit()) return false;
                stopAccepted = switchAp(false);
                if (!stopAccepted) journal.edit().remove(PENDING_STOP).commit();
                if (!waitUntil(2_500L, current, this::apOff)) return false;
            }
            if (!current.ready()) return false;
            requestedStart = true;
            if (!enable(3_500L, true, current, () -> {
                int observed = E01WifiCompat.legacyApFrequency(context);
                Log.i(TAG, "Hotspot channel requested=" + wanted + ", operating frequency MHz=" + observed);
                return (!prefer5Ghz || observed == 0 || observed >= 5_000) && current.ready() && accept.ready();
            })) return false;
            ready = true;
            SharedPreferences.Editor checkpoint = journal.edit().remove(PENDING_WRITE).remove(PENDING_STOP);
            if (!prefer5Ghz) checkpoint.remove(ORIGINAL);
            checkpoint.apply();
            return true;
        } finally {
            if (!ready) {
                long deadline = SystemClock.elapsedRealtime() + 5_000L;
                Check cleanup = () -> SystemClock.elapsedRealtime() < deadline;
                boolean restored = restoreChannel(channel, original, (queued || pendingWrite) && !confirmed, cleanup);
                if (requestedStart && !apOff()) {
                    switchAp(false);
                    waitUntil(1_500L, cleanup, this::apOff);
                }
                boolean powerRestored = wasOn && (stopAccepted || requestedStart)
                        ? restored && waitUntil(5_000L, cleanup, this::apOff) && restorePower(cleanup)
                        : !requestedStart || apOff();
                if (restored) {
                    SharedPreferences.Editor checkpoint = journal.edit().remove(PENDING_WRITE);
                    if (powerRestored) checkpoint.remove(ORIGINAL);
                    checkpoint.apply();
                }
                if (!powerRestored && journal.getBoolean(PENDING_STOP, false)) recoverStoppedHotspot();
                if (!restored) Log.w(TAG, "Could not verify the original hotspot channel after the request");
            }
        }
    }

    private void recoverStoppedHotspot() {
        long deadline = SystemClock.elapsedRealtime() + 15_000L;
        Check current = () -> SystemClock.elapsedRealtime() < deadline;
        while (current.ready()) {
            if (apOff()) {
                WifiConfiguration config = configuration();
                int original = journal.getInt(ORIGINAL, -1);
                if ((original < 0 || readChannel(channelField(config), config) == original) && restorePower(current)) {
                    if (!journal.getBoolean(PENDING_WRITE, false)) journal.edit().remove(ORIGINAL).apply();
                    return;
                }
            }
            SystemClock.sleep(200L);
        }
    }

    private boolean restorePower(Check current) {
        return wifi.getWifiState() == WifiManager.WIFI_STATE_DISABLED && enable(1_500L, false, current, () -> true)
                && journal.edit().remove(PENDING_STOP).commit();
    }

    private boolean enable(long timeout, boolean switchStation, Check current, Check verify) {
        if (!current.ready()) return false;
        int ap = apState();
        if (ap == AP_ON) return current.ready() && verify.ready();
        if (ap == AP_STARTING) return waitUntil(timeout, current, this::apOn) && current.ready() && verify.ready();
        boolean stationStopped = false;
        boolean apRequested = false;
        boolean ready = false;
        try {
            int station = wifi.getWifiState();
            if (switchStation && station != WifiManager.WIFI_STATE_DISABLED) {
                if (station == WifiManager.WIFI_STATE_ENABLED || station == WifiManager.WIFI_STATE_ENABLING) {
                    stationStopped = wifi.setWifiEnabled(false);
                    if (!stationStopped) return false;
                }
                if (!waitUntil(2_000L, current,
                        () -> wifi.getWifiState() == WifiManager.WIFI_STATE_DISABLED)) return false;
            }
            if (!current.ready()) return false;
            apRequested = switchAp(true);
            ready = (apRequested ? waitUntil(timeout, current, this::apOn) : apOn())
                    && current.ready() && verify.ready();
            return ready;
        } finally {
            if (!ready && (apRequested || stationStopped)) {
                int pending = (apRequested ? STOP_CANCELLED_AP : 0) | (stationStopped ? RESTORE_WIFI : 0);
                // A channel change with an originally active hotspot has its own power recovery.
                boolean recordRollback = !journal.getBoolean(PENDING_STOP, false);
                if (recordRollback) journal.edit().putInt(PENDING_ROLLBACK, pending).commit();
                long deadline = SystemClock.elapsedRealtime() + 6_000L;
                int remaining = restoreRadios(pending, () -> SystemClock.elapsedRealtime() < deadline);
                if (recordRollback && remaining != pending) journal.edit().putInt(PENDING_ROLLBACK, remaining).apply();
                if (remaining != 0) {
                    Log.w(TAG, "Radio restoration incomplete after cancelled hotspot preparation");
                }
            }
        }
    }

    private int restoreRadios(int pending, Check current) {
        int hotspotRollback = STOP_CANCELLED_AP | WAIT_FOR_AP_OFF;
        while ((pending & hotspotRollback) != 0) {
            if (!current.ready()) return pending;
            if ((pending & STOP_CANCELLED_AP) != 0) {
                // The accepted start can still be queued while the state reports off.
                if (!switchAp(false)) {
                    SystemClock.sleep(250L);
                    continue;
                }
                pending = (pending & ~STOP_CANCELLED_AP) | WAIT_FOR_AP_OFF;
            }
            if (waitUntil(3_000L, current, this::apOff)) {
                pending &= ~WAIT_FOR_AP_OFF;
            } else if (current.ready() && apState() != AP_STOPPING) {
                pending = (pending & ~WAIT_FOR_AP_OFF) | STOP_CANCELLED_AP;
            }
        }
        if ((pending & RESTORE_WIFI) == 0) return pending;

        Check wifiEnabled = () -> wifi.getWifiState() == WifiManager.WIFI_STATE_ENABLED;
        // Queue the inverse request even if the earlier disable has not reached the reported state yet.
        while (current.ready() && apOff()) {
            try {
                if (wifi.setWifiEnabled(true) && waitUntil(1_000L, current, wifiEnabled)) return 0;
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not request Wi-Fi restoration", failure);
            }
            SystemClock.sleep(250L);
        }
        return pending;
    }

    private boolean switchAp(boolean enabled) {
        try {
            Method method = WifiManager.class.getMethod("setWifiApEnabled", WifiConfiguration.class, boolean.class);
            return Boolean.TRUE.equals(method.invoke(wifi, null, enabled));
        } catch (ReflectiveOperationException | RuntimeException rejected) {
            Log.w(TAG, "System rejected hotspot switch", rejected);
            return false;
        }
    }

    private int apState() {
        try {
            return (Integer) WifiManager.class.getMethod("getWifiApState").invoke(wifi);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            try {
                return Boolean.TRUE.equals(WifiManager.class.getMethod("isWifiApEnabled").invoke(wifi)) ? AP_ON : AP_OFF;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return -1;
            }
        }
    }

    private boolean apOn() { return apState() == AP_ON; }
    private boolean apOff() { return apState() == AP_OFF; }

    private WifiConfiguration configuration() {
        try {
            return (WifiConfiguration) WifiManager.class.getMethod("getWifiApConfiguration").invoke(wifi);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }

    private static Field channelField(WifiConfiguration config) {
        if (config == null) return null;
        for (String name : new String[] {"channel", "apChannel"}) {
            try {
                Field field = config.getClass().getField(name);
                if (field.getType() == int.class) return field;
            } catch (NoSuchFieldException | SecurityException ignored) {}
        }
        return null;
    }

    private static int readChannel(Field channel, WifiConfiguration config) {
        if (channel == null || config == null) return -1;
        try {
            return channel.getInt(config);
        } catch (IllegalAccessException | RuntimeException unavailable) {
            return -1;
        }
    }

    private static boolean canPreserveCredentials(WifiConfiguration config) {
        if (config == null || config.SSID == null || config.SSID.isEmpty()) return false;
        String key = config.preSharedKey;
        return config.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.NONE)
                ? key == null || key.isEmpty()
                : key != null && ((key.length() >= 8 && key.length() <= 63) || key.matches("[0-9a-fA-F]{64}"));
    }

    private boolean writeChannel(WifiConfiguration config, Field field, int wanted) {
        try {
            field.setInt(config, wanted);
            Method set = WifiManager.class.getMethod("setWifiApConfiguration", WifiConfiguration.class);
            return !Boolean.FALSE.equals(set.invoke(wifi, config));
        } catch (ReflectiveOperationException | RuntimeException rejected) {
            return false;
        }
    }

    private boolean restoreChannel(Field channel, int original, boolean compensate, Check current) {
        WifiConfiguration config = configuration();
        int observed = readChannel(channel, config);
        if (observed != original && observed != CHANNEL_5_GHZ) return false;
        if (observed == original && !compensate) return true;
        return canPreserveCredentials(config) && writeChannel(config, channel, original)
                && awaitChannel(channel, original, observed != original, current);
    }

    private boolean awaitChannel(Field channel, int wanted, boolean initiallyDifferent, Check current) {
        long deadline = SystemClock.elapsedRealtime() + 1_000L;
        boolean sawDifferent = initiallyDifferent;
        while (current.ready()) {
            int observed = readChannel(channel, configuration());
            if (observed >= 0 && observed != wanted) sawDifferent = true;
            if (sawDifferent && observed == wanted) return true;
            if (!pauseUntil(deadline)) return false;
        }
        return false;
    }

    private static boolean waitUntil(long timeout, Check current, Check expected) {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        while (current.ready()) {
            if (expected.ready()) return true;
            if (!pauseUntil(deadline)) return false;
        }
        return false;
    }

    private static boolean pauseUntil(long deadline) {
        long remaining = deadline - SystemClock.elapsedRealtime();
        if (remaining <= 0) return false;
        SystemClock.sleep(Math.min(remaining, 50L));
        return true;
    }
}
