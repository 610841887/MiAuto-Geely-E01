package com.share.connect.ble;

import java.util.Arrays;

public final class CarLinkDisplaySelfTest {
    public static void main(String[] args) {
        checkFit(1920, 720, 1920, 720, 1920, 720);
        checkFit(1920, 720, 720, 1280, 405, 720);
        checkFit(1920, 720, 1920, 1080, 1280, 720);
        checkFit(1280, 720, 1920, 720, 1280, 480);
        checkFit(1920, 719, 720, 1280, 404, 719);
        checkFit(0, 0, 720, 1280, 0, 0);
        System.out.println("PASS CarLink video viewport geometry");
    }

    private static void checkFit(int width, int height, int videoWidth, int videoHeight,
                                 int expectedWidth, int expectedHeight) {
        int[] fitted = E01CarLinkDisplay.fit(width, height, videoWidth, videoHeight);
        if (fitted[0] != expectedWidth || fitted[1] != expectedHeight) {
            throw new AssertionError("unexpected fitted viewport " + Arrays.toString(fitted));
        }
    }
}
