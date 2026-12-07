package com.andrerinas.openheadunit.connection;

/** Binds the existing local_hotspot_radio.c JNI entry point in the E01 APK. */
public final class LegacyHotspotNative {
    static {
        System.loadLibrary("local_hotspot_radio");
    }

    private LegacyHotspotNative() {}

    public static native int[] query(String interfaceName);
}
