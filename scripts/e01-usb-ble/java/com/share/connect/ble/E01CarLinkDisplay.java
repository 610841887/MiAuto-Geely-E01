package com.share.connect.ble;

import android.content.Context;
import android.os.Build;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;

public final class E01CarLinkDisplay extends FrameLayout {
    private static final String TAG = "MiAuto/E01CarLinkScreen";
    private static volatile int[] sourceSize;
    private static volatile WeakReference<E01CarLinkDisplay> attached = new WeakReference<>(null);

    public E01CarLinkDisplay(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public static boolean isLegacyE01() {
        return Build.VERSION.SDK_INT <= 22 && "E01".equalsIgnoreCase(Build.MODEL);
    }

    public static int[] physicalSize(int[] measured) {
        if (measured[0] > 0 && measured[1] > 0 || !isLegacyE01()) return measured;
        return new int[]{1920, 720};
    }

    public static void logRequest(int width, int height) {
        E01CarLinkDiagnostics.wfdRequested(width, height);
        Log.i(TAG, "WFD request=" + width + "x" + height);
    }

    public static int[] sourceSize() {
        return sourceSize;
    }

    public static void clearSourceSize() {
        sourceSize = null;
    }

    public static void setSourceSize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        sourceSize = new int[]{width, height};
        E01CarLinkDiagnostics.wfdSource(width, height);
        Log.i(TAG, "WFD source=" + width + "x" + height);
        E01CarLinkDisplay display = attached.get();
        if (display != null) display.post(display::requestLayout);
    }

    public static boolean surfaceFitsSource(int width, int height) {
        int[] source = sourceSize;
        if (source == null) return true;
        // A fitted SurfaceView rounds down to whole pixels.
        long difference = Math.abs((long) width * source[1] - (long) height * source[0]);
        return difference <= Math.max(source[0], source[1]);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = new WeakReference<>(this);
        requestLayout();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (attached.get() == this) attached.clear();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        // The projection SurfaceView is the first child in activity_icoca_projection.
        View video = getChildAt(0);
        LayoutParams frame = (LayoutParams) video.getLayoutParams();
        int[] source = sourceSize;
        if (source != null) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = MeasureSpec.getSize(heightSpec);
            int[] fitted = fit(width, height, source[0], source[1]);
            frame.width = fitted[0] == width ? LayoutParams.MATCH_PARENT : fitted[0];
            frame.height = fitted[1] == height ? LayoutParams.MATCH_PARENT : fitted[1];
            frame.gravity = Gravity.CENTER;
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    static int[] fit(int width, int height, int sourceWidth, int sourceHeight) {
        if (width <= 0 || height <= 0 || sourceWidth <= 0 || sourceHeight <= 0) {
            return new int[]{width, height};
        }
        if ((long) width * sourceHeight > (long) height * sourceWidth) {
            width = (int) Math.max(1, (long) height * sourceWidth / sourceHeight);
        } else {
            height = (int) Math.max(1, (long) width * sourceHeight / sourceWidth);
        }
        return new int[]{width, height};
    }
}
