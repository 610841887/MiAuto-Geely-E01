package com.share.connect.ble;

import android.content.Context;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pManager;
import android.net.wifi.p2p.WifiP2pManager.ActionListener;
import android.net.wifi.p2p.WifiP2pManager.Channel;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import com.andrerinas.openheadunit.connection.LegacyHotspotNative;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Objects;
import java.util.WeakHashMap;

public final class E01WifiCompat {
    private static final int AP_ENABLED = 13;
    private static final WeakHashMap<Channel, GroupClaim> P2P_CLAIMS = new WeakHashMap<>();

    private E01WifiCompat() {}

    private static final class GroupClaim {
        boolean accepted;
        String name;
        String owner;
    }

    public static void createP2pGroup(WifiP2pManager manager, Channel channel, ActionListener reply) {
        createP2pGroup(manager, channel, null, reply);
    }

    public static void createP2pGroup(WifiP2pManager manager, Channel channel, WifiP2pConfig config,
                                      ActionListener reply) {
        E01CarLinkHandoff.P2pStart permission = E01CarLinkHandoff.p2pStartPermission();
        E01CarLinkHandoff.noteP2pChannel(manager, channel);
        manager.requestGroupInfo(channel, current -> {
            if (!permission.allowed()) return;
            GroupClaim claim = new GroupClaim();
            boolean busy;
            synchronized (P2P_CLAIMS) {
                GroupClaim previous = P2P_CLAIMS.get(channel);
                busy = current != null || (previous != null && previous.name == null);
                if (!busy) P2P_CLAIMS.put(channel, claim);
            }
            if (busy) {
                reply.onFailure(WifiP2pManager.BUSY);
                return;
            }
            ActionListener created = new ActionListener() {
                @Override public void onSuccess() {
                    synchronized (P2P_CLAIMS) { claim.accepted = true; }
                    reply.onSuccess();
                }

                @Override public void onFailure(int reason) {
                    synchronized (P2P_CLAIMS) {
                        if (P2P_CLAIMS.get(channel) == claim) P2P_CLAIMS.remove(channel);
                    }
                    reply.onFailure(reason);
                }
            };
            try {
                if (config == null) manager.createGroup(channel, created);
                else manager.createGroup(channel, config, created);
            } catch (RuntimeException failure) {
                created.onFailure(WifiP2pManager.ERROR);
            }
        });
    }

    public static void rememberP2pGroup(Channel channel, WifiP2pGroup group) {
        if (group == null || !group.isGroupOwner()) return;
        synchronized (P2P_CLAIMS) {
            GroupClaim claim = P2P_CLAIMS.get(channel);
            if (claim == null || !claim.accepted || claim.name != null) return;
            claim.name = group.getNetworkName();
            claim.owner = group.getOwner() == null ? null : group.getOwner().deviceAddress;
        }
    }

    public static void removeP2pGroup(WifiP2pManager manager, Channel channel, ActionListener reply) {
        manager.requestGroupInfo(channel, current -> {
            rememberP2pGroup(channel, current);
            GroupClaim claim;
            boolean owned;
            synchronized (P2P_CLAIMS) {
                claim = P2P_CLAIMS.get(channel);
                owned = claim != null && claim.name != null && current != null && current.isGroupOwner()
                        && claim.name.equals(current.getNetworkName()) && Objects.equals(claim.owner,
                                current.getOwner() == null ? null : current.getOwner().deviceAddress);
                if (claim != null && claim.name != null && !owned) P2P_CLAIMS.remove(channel);
            }
            if (!owned) {
                reply.onSuccess();
                return;
            }
            manager.removeGroup(channel, reply);
        });
    }

    public static void cancelP2pCreation(WifiP2pManager manager, Channel channel, ActionListener reply) {
        manager.requestGroupInfo(channel, current -> {
            GroupClaim claim;
            synchronized (P2P_CLAIMS) { claim = P2P_CLAIMS.get(channel); }
            if (current == null && claim != null && claim.name == null) {
                manager.cancelConnect(channel, forgetClaim(channel, claim, reply));
            } else if (reply != null) {
                reply.onSuccess();
            }
        });
    }

    static boolean hasP2pClaim(Channel channel) {
        synchronized (P2P_CLAIMS) { return P2P_CLAIMS.containsKey(channel); }
    }

    private static ActionListener forgetClaim(Channel channel, GroupClaim claim, ActionListener reply) {
        return new ActionListener() {
            @Override public void onSuccess() {
                synchronized (P2P_CLAIMS) {
                    if (P2P_CLAIMS.get(channel) == claim) P2P_CLAIMS.remove(channel);
                }
                if (reply != null) reply.onSuccess();
            }

            @Override public void onFailure(int reason) {
                if (reply != null) reply.onFailure(reason);
            }
        };
    }

    public static void close(WifiP2pManager.Channel channel) throws ReflectiveOperationException {
        if (channel == null) return;
        Method close;
        try {
            close = WifiP2pManager.Channel.class.getMethod("close");
        } catch (NoSuchMethodException legacy) {
            // Android 5.1 has no public Channel.close(); disconnect its legacy message channel.
            Field field = WifiP2pManager.Channel.class.getDeclaredField("mAsyncChannel");
            field.setAccessible(true);
            Object async = field.get(channel);
            async.getClass().getMethod("disconnect").invoke(async);
            return;
        }
        close.invoke(channel);
    }

    /**
     * The E01 hotspot is on ap0 while the station side is idle. A zero channel carries no
     * fixed channel hint when the head unit is using automatic selection.
     * A negative result leaves the newer Android SDK path in charge.
     */
    public static int legacyApChannel(Context context) {
        return legacyApConfigChannel(activeLegacyAp(context));
    }

    public static int legacyApConfigChannel(Object config) {
        if (Build.VERSION.SDK_INT > 22) return -1;
        return config == null ? 0 : tetherChannel(config, tetherChannelOverride());
    }

    public static String legacyApSsid(Context context) {
        WifiConfiguration config = activeLegacyAp(context);
        return hasApCredentials(config) ? config.SSID : null;
    }

    public static String legacyApPassphrase(Context context) {
        WifiConfiguration config = activeLegacyAp(context);
        return hasApCredentials(config) ? config.preSharedKey : null;
    }

    static int legacyApFrequency(Context context) {
        if (enabledLegacyAp(context) == null) return 0;
        try {
            int[] result = LegacyHotspotNative.query("ap0");
            if (result != null && result.length == 3 && result[0] == 0) {
                int frequency = driverFrequencyMhz(result[1], result[2]);
                if (frequency != 0) return frequency;
            }
        } catch (LinkageError unavailable) {
            // E01's hostapd startup record is also available when the driver query fails.
        }
        File logDirectory = new File(Environment.getExternalStorageDirectory(), "KC2Log");
        int frequency = E01HotspotLog.read(logDirectory, new File("/proc"),
                System.currentTimeMillis() - SystemClock.elapsedRealtime(), Os.sysconf(OsConstants._SC_CLK_TCK));
        return frequency != 0 && enabledLegacyAp(context) != null ? frequency : 0;
    }

    static int driverFrequencyMhz(int mantissa, int exponent) {
        if (mantissa <= 0 || exponent < 0 || exponent > 9) return 0;
        // E01 uses channels 1–14 for 2.4 GHz and 36–177 for 5 GHz.
        if (exponent == 0 && isChannel(mantissa)) {
            if (mantissa <= 13) return 2407 + 5 * mantissa;
            return mantissa == 14 ? 2484 : 5000 + 5 * mantissa;
        }
        long hz = mantissa;
        for (int i = 0; i < exponent; i++) hz *= 10;
        if (hz % 1_000_000 != 0) return 0;
        long mhz = hz / 1_000_000;
        boolean band24 = mhz == 2484 || (mhz >= 2412 && mhz <= 2472 && (mhz - 2412) % 5 == 0);
        boolean band5 = mhz >= 5180 && mhz <= 5885 && mhz % 5 == 0;
        return band24 || band5 ? (int) mhz : 0;
    }

    private static WifiConfiguration activeLegacyAp(Context context) {
        WifiManager wifi = enabledLegacyAp(context);
        if (wifi == null) return null;
        try {
            return (WifiConfiguration) WifiManager.class.getMethod("getWifiApConfiguration").invoke(wifi);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }

    private static WifiManager enabledLegacyAp(Context context) {
        WifiManager wifi = legacyWifi(context);
        return Boolean.TRUE.equals(readLegacyApEnabled(wifi)) ? wifi : null;
    }

    static boolean legacyApNeedsPreparation(Context context) {
        return Build.VERSION.SDK_INT <= 22 && !Boolean.TRUE.equals(readLegacyApEnabled(legacyWifi(context)));
    }

    private static WifiManager legacyWifi(Context context) {
        if (Build.VERSION.SDK_INT > 22) return null;
        return (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
    }

    private static Boolean readLegacyApEnabled(WifiManager wifi) {
        if (wifi == null) return null;
        try {
            Method getState = WifiManager.class.getMethod("getWifiApState");
            return (Integer) getState.invoke(wifi) == AP_ENABLED;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            try {
                return (Boolean) WifiManager.class.getMethod("isWifiApEnabled").invoke(wifi);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return null;
            }
        }
    }

    static boolean hasApCredentials(WifiConfiguration config) {
        if (config == null || config.SSID == null || config.SSID.isEmpty()) return false;
        String key = config.preSharedKey;
        return key != null && key.length() >= 8 && key.length() <= 63;
    }

    static int tetherChannel(Object config, String override) {
        // E01 netd uses this vendor override before the channel supplied in WifiConfiguration.
        if (override != null && !override.isEmpty()) {
            try {
                int channel = Integer.parseInt(override);
                if (channel == 0 || isChannel(channel)) return channel;
            } catch (NumberFormatException ignored) {}
        }
        if (config != null) {
            for (String field : new String[] {"channel", "apChannel"}) {
                try {
                    int channel = config.getClass().getField(field).getInt(config);
                    if (channel == 0 || isChannel(channel)) return channel;
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
        }
        return 0;
    }

    private static boolean isChannel(int channel) {
        return channel >= 1 && channel <= 14 || channel >= 36 && channel <= 177;
    }

    static String tetherChannelOverride() {
        try {
            return (String) Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class).invoke(null, "wifi.tethering.channel");
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return "";
        }
    }
}
