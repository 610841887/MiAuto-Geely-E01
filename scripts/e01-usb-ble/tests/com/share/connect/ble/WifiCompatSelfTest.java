package com.share.connect.ble;

import android.content.Context;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Exercises legacy Channel cleanup on API22 without changing any Wi-Fi connection. */
public final class WifiCompatSelfTest {
    public static void main(String[] args) {
        try {
            checkLegacyChannel();
            System.out.println("PASS API22 legacy P2P channel releases its AsyncChannel without Channel.close().");
            checkHotspotParameters();
            System.out.println("PASS API22 hotspot reuse preserves automatic and configured channels.");
            checkHotspotFrequency();
            System.out.println("PASS hotspot driver frequency and channel decoding.");
        } catch (Throwable error) {
            System.out.println("FAIL WifiCompatSelfTest: " + error);
            error.printStackTrace(System.out);
            System.exit(1);
        }
    }

    public static final class E01ApConfig {
        public int channel;
    }

    private static void checkHotspotParameters() {
        E01ApConfig config = new E01ApConfig();
        if (E01WifiCompat.tetherChannel(config, "") != 0) {
            throw new AssertionError("The automatic AP channel must not become channel 36");
        }
        config.channel = 11;
        if (E01WifiCompat.tetherChannel(config, "") != 11 ||
                E01WifiCompat.tetherChannel(config, "6") != 6 ||
                E01WifiCompat.tetherChannel(config, "0") != 0 ||
                E01WifiCompat.tetherChannel(config, "unavailable") != 11) {
            throw new AssertionError("Configured hotspot channels or the vendor override were lost");
        }
        if (E01WifiCompat.tetherChannel(null, "") != 0) {
            throw new AssertionError("An unavailable hotspot configuration must not use a station channel");
        }
        WifiConfiguration credentials = new WifiConfiguration();
        credentials.SSID = "fixture-hotspot";
        credentials.preSharedKey = "*";
        if (E01WifiCompat.hasApCredentials(credentials)) {
            throw new AssertionError("A masked system password must fall back to the saved profile");
        }
        credentials.preSharedKey = "fixture-passphrase";
        if (!E01WifiCompat.hasApCredentials(credentials)) {
            throw new AssertionError("Available system hotspot credentials were rejected");
        }
    }

    static void checkHotspotFrequency() {
        if (E01WifiCompat.driverFrequencyMhz(243700000, 1) != 2437 ||
                E01WifiCompat.driverFrequencyMhz(518, 7) != 5180 ||
                E01WifiCompat.driverFrequencyMhz(6, 0) != 2437 ||
                E01WifiCompat.driverFrequencyMhz(14, 0) != 2484 ||
                E01WifiCompat.driverFrequencyMhz(149, 0) != 5745 ||
                E01WifiCompat.driverFrequencyMhz(0, 0) != 0 ||
                E01WifiCompat.driverFrequencyMhz(2463, 6) != 0 ||
                E01WifiCompat.driverFrequencyMhz(Integer.MAX_VALUE, 9) != 0) {
            throw new AssertionError("Unexpected E01 driver frequency conversion");
        }
    }

    private static void checkLegacyChannel() throws Exception {
        if (Build.VERSION.SDK_INT != 22) throw new AssertionError("This regression requires API22");
        try {
            WifiP2pManager.Channel.class.getMethod("close");
            throw new AssertionError("The unpatched Channel.close() must be absent on this framework");
        } catch (NoSuchMethodException expected) {}
        HandlerThread thread = new HandlerThread("E01 P2P cleanup test");
        thread.start();
        try {
            Constructor<WifiP2pManager.Channel> constructor = WifiP2pManager.Channel.class
                    .getDeclaredConstructor(Context.class, Looper.class, WifiP2pManager.ChannelListener.class);
            constructor.setAccessible(true);
            WifiP2pManager.Channel channel = constructor.newInstance(null, thread.getLooper(), null);
            Field field = WifiP2pManager.Channel.class.getDeclaredField("mAsyncChannel");
            field.setAccessible(true);
            Object async = field.get(channel);
            final int disconnected = async.getClass().getField("CMD_CHANNEL_DISCONNECTED").getInt(null);
            final CountDownLatch received = new CountDownLatch(1);
            Handler destination = new Handler(thread.getLooper()) {
                @Override public void handleMessage(Message message) {
                    if (message.what == disconnected) received.countDown();
                }
            };
            Field messenger = async.getClass().getDeclaredField("mDstMessenger");
            messenger.setAccessible(true);
            messenger.set(async, new Messenger(destination));
            E01WifiCompat.close(channel);
            if (!received.await(2, TimeUnit.SECONDS)) {
                throw new AssertionError("The old channel was left connected");
            }
            E01WifiCompat.close(null);
        } finally {
            thread.quitSafely();
            thread.join(2000);
        }
    }
}
