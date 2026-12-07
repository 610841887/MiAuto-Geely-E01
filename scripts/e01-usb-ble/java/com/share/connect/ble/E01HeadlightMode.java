package com.share.connect.ble;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Reads the GKUI 19 day/night state backed by the car's position lamps. */
public final class E01HeadlightMode {
    private static final String TAG = "MiAuto/E01Headlight";
    static final int UNKNOWN = -1;
    static final int DAY = 0;
    static final int NIGHT = 1;
    private static final int CARLINK_CAR_SIGNAL = 6;
    private static final long MAX_READING_AGE_MS = 5_000L;
    private static final Method CREATE_DEVICE = deviceFactory();
    private static final Executor READER = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "e01-headlight"));
    private static final AtomicBoolean pending = new AtomicBoolean();
    private static volatile long nextReadAt;
    private static volatile long lastValidAt = -MAX_READING_AGE_MS;
    private static volatile int mode = UNKNOWN;
    private static Object dayNight;
    private static Method getDayNight;
    private static int lastLogged = Integer.MIN_VALUE;

    private E01HeadlightMode() {}

    public static boolean supported() {
        return CREATE_DEVICE != null;
    }

    public static long carLinkSampleInterval(int setting) {
        return supported() && setting == CARLINK_CAR_SIGNAL ? 1_000L : 5_000L;
    }

    /** The OEM call runs off the UI thread. A temporary failure can retain a recent reading. */
    public static int current(Context context) {
        if (!supported()) return UNKNOWN;
        long now = SystemClock.elapsedRealtime();
        if (now >= nextReadAt && pending.compareAndSet(false, true)) {
            Context app = context.getApplicationContext();
            READER.execute(() -> refresh(app != null ? app : context));
        }
        return now - lastValidAt < MAX_READING_AGE_MS ? mode : UNKNOWN;
    }

    private static Method deviceFactory() {
        if (Build.VERSION.SDK_INT < 21 || Build.VERSION.SDK_INT > 22) return null;
        try {
            Class<?> api = Class.forName("com.ecarx.xui.adaptapi.device.Device",
                    false, E01HeadlightMode.class.getClassLoader());
            return api.getMethod("create", Context.class);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private static void refresh(Context context) {
        int value = UNKNOWN;
        try {
            value = readOemMode(context);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            dayNight = null;
            if (lastLogged != UNKNOWN) Log.w(TAG, "GKUI day/night query failed", unavailable);
        } finally {
            long now = SystemClock.elapsedRealtime();
            if (value != UNKNOWN) {
                mode = value;
                lastValidAt = now;
            }
            if (value != lastLogged) {
                String name = value == NIGHT ? "night" : value == DAY ? "day" : "unavailable";
                Log.i(TAG, "GKUI position lamps: " + name);
                lastLogged = value;
            }
            nextReadAt = now + (value == UNKNOWN ? 2_000L : 750L);
            pending.set(false);
        }
    }

    private static int readOemMode(Context context) throws ReflectiveOperationException {
        if (dayNight == null) {
            Object device = CREATE_DEVICE.invoke(null, context);
            if (device == null) return UNKNOWN;
            Method getMode = CREATE_DEVICE.getReturnType().getMethod("getDayNightMode");
            Object instance = getMode.invoke(device);
            if (instance == null) return UNKNOWN;
            getDayNight = getMode.getReturnType().getMethod("getDayNight");
            dayNight = instance;
        }
        return fromDisplayMode((Integer) getDayNight.invoke(dayNight));
    }

    static int fromDisplayMode(int mode) {
        if (mode == 1) return DAY;
        if (mode == 2) return NIGHT;
        return UNKNOWN;
    }
}
