package com.share.connect.ble;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** The E01 boot receiver and CarLink foreground trigger. */
public final class E01ProjectionBoot {
    static final String START_RADIO = "com.miauto.e01.BOOT_PROJECTION";
    static final long NETWORK_PREPARATION_TIMEOUT_MS = 12_000L;
    static final int NETWORK_READY = 0;
    static final int NETWORK_UNAVAILABLE = 3;
    static final int NETWORK_NEEDS_FREQUENCY = 4;
    private static final String REQUEST_5_GHZ_FILE = "e01-request-5ghz";
    private static final String BACKUP_KEY = "auto-start-on-boot";
    private static final String CLOSED_BY_USER = "closed-by-user";
    private static final String RECEIVER_STATE = "exit-receiver-state:";
    private static final String[] WAKE_RECEIVERS = {
            "com.andrerinas.openheadunit.app.BootCompleteReceiver",
            "com.andrerinas.openheadunit.app.AutoStartReceiver",
            "com.andrerinas.openheadunit.app.WifiAutoStartReceiver",
            "com.andrerinas.openheadunit.app.RemoteControlReceiver",
            "com.andrerinas.openheadunit.connection.CarKeyReceiver"
    };
    private static final String TAG = "MiAuto/E01Boot";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean bootDelivered;
    private static volatile long lastStandbyRequest = -5_000L;
    private static volatile boolean carLinkConnected;
    private static volatile int carLinkEpoch;
    private static volatile boolean exiting;

    private E01ProjectionBoot() {}

    public interface CarLinkHost {
        void startCarLinkAtBoot();
        void stopCarLink();
        void showCarLinkProjection();
        boolean forwardCarLinkMediaKey(int keyCode, boolean down, long downTime);
    }

    public static boolean supported() {
        return Build.VERSION.SDK_INT < 29;
    }

    private static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("e01-projection-boot", Context.MODE_PRIVATE);
    }

    public static boolean allowsBackgroundStart(Context context) {
        return !exiting && !settings(context).getBoolean(CLOSED_BY_USER, false);
    }

    static boolean exiting() {
        return exiting;
    }

    static boolean suspendForExit(Context context) {
        SharedPreferences preferences = settings(context);
        try {
            PackageManager packages = context.getPackageManager();
            SharedPreferences.Editor snapshot = preferences.edit().putBoolean(CLOSED_BY_USER, true);
            for (String receiver : WAKE_RECEIVERS) {
                String key = RECEIVER_STATE + receiver;
                if (!preferences.contains(key)) {
                    snapshot.putInt(key, packages.getComponentEnabledSetting(new ComponentName(context, receiver)));
                }
            }
            if (!snapshot.commit()) {
                resumeBackgroundStarts(context);
                return false;
            }
            for (String receiver : WAKE_RECEIVERS) {
                packages.setComponentEnabledSetting(new ComponentName(context, receiver),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
            }
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not suspend the wake receivers", failure);
            resumeBackgroundStarts(context);
            return false;
        }
        exiting = true;
        clearPending(context);
        monitorWake(context, false);
        return true;
    }

    private static boolean resumeBackgroundStarts(Context context) {
        SharedPreferences preferences = settings(context);
        if (!preferences.contains(CLOSED_BY_USER)) return true;
        SharedPreferences.Editor restored = preferences.edit().remove(CLOSED_BY_USER);
        try {
            PackageManager packages = context.getPackageManager();
            for (String receiver : WAKE_RECEIVERS) {
                String key = RECEIVER_STATE + receiver;
                if (preferences.contains(key)) {
                    packages.setComponentEnabledSetting(new ComponentName(context, receiver),
                            preferences.getInt(key, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT),
                            PackageManager.DONT_KILL_APP);
                    restored.remove(key);
                }
            }
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not restore the wake receivers", failure);
            return false;
        }
        restored.apply();
        return true;
    }

    static boolean requests5Ghz(Context context) {
        return new File(context.getFilesDir(), REQUEST_5_GHZ_FILE).isFile();
    }

    static boolean setRequest5Ghz(Context context, boolean enabled) {
        File preference = new File(context.getFilesDir(), REQUEST_5_GHZ_FILE);
        try {
            return enabled ? preference.isFile() || preference.createNewFile()
                    : !preference.exists() || preference.delete();
        } catch (IOException | SecurityException failure) {
            Log.w(TAG, "Could not save the hotspot band preference", failure);
            return false;
        }
    }

    private static File pending(Context context) {
        return new File(context.getFilesDir(), "e01-boot-pending");
    }

    public static boolean enabled(Context context) {
        if (!supported()) return false;
        SharedPreferences preferences = settings(context);
        if (preferences.contains("enabled")) return preferences.getBoolean("enabled", false);
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean(BACKUP_KEY, false);
    }

    public static void setEnabled(Context context, boolean enabled) {
        if (!supported()) return;
        settings(context).edit().putBoolean("enabled", enabled).apply();
        if (!enabled) {
            lastStandbyRequest = -5_000L;
            clearPending(context);
            E01CarLinkHandoff.cancelBootWait();
        }
        monitorWake(context, enabled && allowsBackgroundStart(context));
    }

    public static Map<String, ?> backupSettings(Context context, Map<String, ?> values) {
        if (!supported()) return values;
        Map<String, Object> withBoot = new LinkedHashMap<>(values);
        withBoot.put(BACKUP_KEY, enabled(context));
        return withBoot;
    }

    public static Map<String, ?> withoutBootSetting(Map<String, ?> values) {
        if (!supported() || !values.containsKey(BACKUP_KEY)) return values;
        Map<String, ?> rest = new LinkedHashMap<>(values);
        rest.remove(BACKUP_KEY);
        return rest;
    }

    public static void importBootSetting(Context context, Map<String, ?> values) {
        Object value = values.get(BACKUP_KEY);
        if (value instanceof Boolean) setEnabled(context, (Boolean) value);
    }

    public static Set<String> bootResetKeys(Set<String> resetKeys, boolean wasEnabled) {
        if (!wasEnabled || resetKeys.contains(BACKUP_KEY)) return resetKeys;
        Set<String> withBoot = new LinkedHashSet<>(resetKeys);
        withBoot.add(BACKUP_KEY);
        return withBoot;
    }

    public static boolean prepareForeground(Context context) {
        if (exiting || !resumeBackgroundStarts(context)) return false;
        migrateHotspotBandPreference(context);
        clearPending(context);
        E01CarLinkHandoff.selectCarLinkManually();
        if (enabled(context)) monitorWake(context, true);
        try {
            E01UsbBle.radio(context).prepare();
        } catch (RuntimeException | LinkageError failure) {
            Log.w(TAG, "Could not initialize USB Bluetooth", failure);
        }
        return true;
    }

    private static void clearPending(Context context) {
        File file = pending(context);
        if (file.exists() && !file.delete()) Log.w(TAG, "Could not clear pending boot startup");
    }

    private static void monitorWake(Context context, boolean enabled) {
        Intent service = new Intent(context, E01UsbBluetoothService.class);
        try {
            if (enabled) context.startService(service);
            else context.stopService(service);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not update the standby service", failure);
        }
    }

    /** The manifest receiver requires a system power permission from its sender. */
    public static void handleBoot(Context context, Intent intent) {
        if (exiting) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            if (!bootDelivered && resumeBackgroundStarts(context)) {
                bootDelivered = requestStandby(context);
            }
        } else if ("android.intent.action.QUICKBOOT_POWERON".equals(action)
                || "com.mediatek.intent.action.QUICKBOOT_POWERON".equals(action)
                || "com.mediatek.intent.action.BOOT_IPO".equals(action)
                || "android.intent.action.ACTION_MT_COMMAND_SLEEP_OUT".equals(action)) {
            requestStandby(context);
        }
    }

    static boolean requestStandby(Context context) {
        if (!allowsBackgroundStart(context) || !enabled(context) || carLinkConnected) return false;
        long now = SystemClock.elapsedRealtime();
        if (now - lastStandbyRequest < 5_000L) return true;
        migrateHotspotBandPreference(context);
        try {
            pending(context).createNewFile();
            context.startService(new Intent(context, E01UsbBluetoothService.class).setAction(START_RADIO));
            lastStandbyRequest = now;
            return true;
        } catch (IOException | RuntimeException failure) {
            Log.w(TAG, "Could not start projection after boot", failure);
            return false;
        }
    }

    static boolean carLinkUsesHotspot(Context context) {
        return "ap".equals(context.getSharedPreferences("mi_auto_lowend", Context.MODE_PRIVATE)
                .getString("transport", "p2p"));
    }

    static boolean carLinkConnected() {
        return carLinkConnected;
    }

    public static boolean requestsCarLinkDirect5Ghz(Context context) {
        migrateHotspotBandPreference(context);
        return !carLinkUsesHotspot(context) && requests5Ghz(context);
    }

    static synchronized void migrateHotspotBandPreference(Context context) {
        SharedPreferences preferences = settings(context);
        if (preferences.getBoolean("hotspot-band-migrated", false)) return;
        SharedPreferences legacy = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        boolean requested = legacy.getBoolean("ask-five-ghz", legacy.getBoolean("p2p-legacy-5ghz", false));
        if (!requested || requests5Ghz(context) || setRequest5Ghz(context, true)) {
            preferences.edit().putBoolean("hotspot-band-migrated", true).commit();
        }
    }

    static boolean canStartWaitingCarLink(Context context) {
        return allowsBackgroundStart(context) && enabled(context) && pending(context).isFile();
    }

    public static synchronized void onCarLinkPhase(Context context, boolean connected) {
        if (connected && !E01CarLinkHandoff.acceptsCarLinkWork()) return;
        if (carLinkConnected == connected) return;
        carLinkConnected = connected;
        int epoch = ++carLinkEpoch;
        E01CarLinkDiagnostics.phoneConnection(connected);
        E01CarLinkMedia.onConnectionChanged(context, connected);
        if (!connected) return;
        Context app = context.getApplicationContext();
        MAIN.post(() -> {
            if (epoch != carLinkEpoch || !enabled(app)
                    || !E01CarLinkHandoff.acceptsCarLinkWork()) return;
            try {
                if (app instanceof CarLinkHost) ((CarLinkHost) app).showCarLinkProjection();
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not show CarLink", failure);
            }
        });
    }
}
