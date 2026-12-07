package com.share.connect.ble;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;

public final class E01ProjectionWidgetSelfTest {
    public static void main(String[] args) {
        Context context = new ContextWrapper(null) {
            @Override public String getPackageName() { return "com.miauto.app.e01test"; }
        };
        Intent carLink = E01ProjectionWidget.launchIntent(context);
        check(Intent.ACTION_MAIN.equals(carLink.getAction()), "widget launches MiAuto");
        check("com.miauto.e01.E01Bootstrap$Launcher".equals(carLink.getComponent().getClassName()),
                "open the same entry as the app icon");
        check(carLink.getExtras() == null, "no projection selection required");
        System.out.println("PASS the E01 widget opens CarLink");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
