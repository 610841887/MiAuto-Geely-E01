package com.share.connect.ble;

import android.media.AudioManager;
import android.os.Build;

public final class E01CarLinkAudioFocus {
    private static final int NAVIGATION_STREAM = readNavigationStream();

    private E01CarLinkAudioFocus() {}

    public static int legacyNavigationStream(int fallback) {
        return NAVIGATION_STREAM >= 0 ? NAVIGATION_STREAM : fallback;
    }

    private static int readNavigationStream() {
        if (Build.VERSION.SDK_INT > 22) return -1;
        try {
            return AudioManager.class.getField("STREAM_NAVI_TTS").getInt(null);
        } catch (ReflectiveOperationException | SecurityException unavailable) {
            return -1;
        }
    }
}
