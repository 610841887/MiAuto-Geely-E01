package com.share.connect.ble;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;

public final class E01CarLinkDecoder {
    private static final String TAG = "MiAuto/E01CarLinkVideo";
    private static final String MTK_AVC = "OMX.MTK.VIDEO.DECODER.AVC";

    private E01CarLinkDecoder() {}

    static boolean requestLowLatency(MediaFormat format, String codecName, boolean requested) {
        if (!MTK_AVC.equals(codecName) || !"video/avc".equals(format.getString(MediaFormat.KEY_MIME))) return false;
        if (!requested) {
            Log.i(TAG, "mtkLowLatency=off");
            return false;
        }
        // On GKUI 19 even a zero value can enable this extension. A retry must use a fresh format.
        format.setInteger("vdec-lowlatency", 1);
        return true;
    }

    public static boolean configure(MediaCodec codec, MediaFormat format, Surface surface, boolean requested) {
        if (!E01CarLinkDisplay.isLegacyE01() || !requestLowLatency(format, codec.getName(), requested)) {
            codec.configure(format, surface, null, 0);
            return true;
        }
        try {
            codec.configure(format, surface, null, 0);
        } catch (IllegalArgumentException | IllegalStateException rejected) {
            Log.w(TAG, "mtkLowLatency=rejected; retrying ordinary AVC", rejected);
            return false;
        }
        Log.i(TAG, "mtkLowLatency=requested");
        return true;
    }

    public static MediaCodec recoverForRetry(MediaCodec codec) {
        try {
            codec.reset();
            return codec;
        } catch (IllegalStateException failedReset) {
            Log.w(TAG, "Reopening MTK AVC decoder after failed reset", failedReset);
        }
        codec.release();
        try {
            return MediaCodec.createByCodecName(MTK_AVC);
        } catch (IOException unavailable) {
            throw new IllegalStateException("Could not reopen MTK AVC decoder", unavailable);
        }
    }
}
