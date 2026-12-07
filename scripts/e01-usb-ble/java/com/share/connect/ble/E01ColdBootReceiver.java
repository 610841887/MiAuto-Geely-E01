package com.share.connect.ble;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Receives full Android boots while the vendor wake receiver is suspended. */
public final class E01ColdBootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) E01ProjectionBoot.handleBoot(context, intent);
    }
}
