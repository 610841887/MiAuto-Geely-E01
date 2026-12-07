package com.share.connect.ble;

public final class HeadlightModeSelfTest {
    public static void main(String[] args) {
        check(1, 0);
        check(2, 1);
        check(0, -1);
        check(-1, -1);
        check(3, -1);
        System.out.println("GKUI position-lamp day, night and unavailable states passed.");
    }

    private static void check(int sdkValue, int expected) {
        int actual = E01HeadlightMode.fromDisplayMode(sdkValue);
        if (actual != expected) throw new AssertionError("Day/night value " + sdkValue + ": " + actual);
    }
}
