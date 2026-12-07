package com.miauto.e01.mictest;

public final class MicLevelSelfTest {
    public static void main(String[] args) {
        assert MicTestActivity.levelDbFs(new short[]{0, 0}, 0, 2) == Double.NEGATIVE_INFINITY;
        assert MicTestActivity.levelDbFs(new short[]{Short.MIN_VALUE}, 0, 1) == 0;

        double halfScale = MicTestActivity.levelDbFs(new short[]{0, 16384, -16384, 0}, 1, 2);
        assert Math.abs(halfScale - 20 * Math.log10(0.5)) < 0.0001 : halfScale;
    }
}
