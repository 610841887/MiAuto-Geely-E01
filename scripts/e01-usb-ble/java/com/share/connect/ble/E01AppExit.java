package com.share.connect.ble;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.Toast;

import static com.share.connect.ble.E01CarLinkSettings.resource;

public final class E01AppExit {
    private static final String TAG = "MiAuto/E01Exit";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private E01AppExit() {}

    public static void bindHomeButton(Activity activity, View home) {
        Button button = home.findViewById(resource(activity, "id", "e01_carlink_close_app"));
        if (E01ProjectionBoot.exiting()) {
            showClosing(button);
            return;
        }
        button.setOnClickListener(view -> new AlertDialog.Builder(activity)
                .setTitle(resource(activity, "string", "e01_carlink_close_app"))
                .setMessage(resource(activity, "string", "e01_carlink_close_confirm"))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(resource(activity, "string", "e01_carlink_close_app"), (dialog, which) -> {
                    if (close(activity)) showClosing(button);
                    else Toast.makeText(activity, resource(activity, "string", "e01_carlink_close_error"),
                            Toast.LENGTH_SHORT).show();
                }).show());
    }

    private static void showClosing(Button button) {
        button.setText(resource(button.getContext(), "string", "e01_carlink_closing_app"));
        button.setEnabled(false);
    }

    static boolean close(Activity activity) {
        if (E01ProjectionBoot.exiting()) return true;
        Context app = activity.getApplicationContext();
        if (!E01ProjectionBoot.suspendForExit(app)) return false;

        long releaseDeadline = SystemClock.uptimeMillis() + E01CarLinkHandoff.RELEASE_TIMEOUT_MS;
        try {
            ((E01ProjectionBoot.CarLinkHost) app).stopCarLink();
        } catch (RuntimeException | LinkageError failure) {
            Log.w(TAG, "Could not stop CarLink normally", failure);
        }
        MAIN.post(() -> finishWhenReleased(activity, releaseDeadline));
        return true;
    }

    private static void finishWhenReleased(Activity activity, long releaseDeadline) {
        long now = SystemClock.uptimeMillis();
        boolean releasing = E01CarLinkHandoff.isStopping();
        if (!releasing || now >= releaseDeadline) {
            boolean timedOut = now >= releaseDeadline + 2_000L;
            boolean usbClosed = false;
            try {
                usbClosed = E01UsbBle.closeForExit(timedOut);
            } catch (RuntimeException | LinkageError failure) {
                Log.w(TAG, "Could not close the USB adapter normally", failure);
            }
            if (usbClosed || timedOut) {
                if (releasing || !usbClosed) Log.w(TAG, "Exiting after the resource-release timeout");
                finishProcess(activity);
                return;
            }
        }
        MAIN.postDelayed(() -> finishWhenReleased(activity, releaseDeadline), 100L);
    }

    private static void finishProcess(Activity activity) {
        Context app = activity.getApplicationContext();
        for (String service : new String[] {
                "com.andrerinas.openheadunit.aap.AapService",
                "com.andrerinas.openheadunit.location.GpsLocationService",
                "com.share.connect.ShareLinkService",
                "com.share.connect.ble.BluetoothLeService",
                "com.share.connect.wifiap.WifiApService",
                "com.share.connect.wifip2p.WifiP2pService"
        }) {
            try {
                app.stopService(new Intent().setClassName(app, service));
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not stop " + service, failure);
            }
        }
        try {
            NotificationManager notices = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (notices != null) notices.cancelAll();
            ActivityManager tasks = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            if (tasks != null) {
                for (ActivityManager.AppTask task : tasks.getAppTasks()) task.finishAndRemoveTask();
            }
            if (!activity.isFinishing()) activity.finishAffinity();
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not remove the application tasks", failure);
        } finally {
            MAIN.post(() -> Process.killProcess(Process.myPid()));
        }
    }
}
