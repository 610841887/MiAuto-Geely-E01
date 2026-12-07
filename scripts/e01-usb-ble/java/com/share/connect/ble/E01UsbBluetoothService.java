package com.share.connect.ble;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

/** Prepares the external BLE radio for CarLink standby at boot. */
public final class E01UsbBluetoothService extends Service implements E01UsbBle.RadioListener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BroadcastReceiver wake = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) E01ProjectionBoot.requestStandby(context);
        }
    };
    private E01UsbBle radio;
    private boolean waitingAtBoot;
    private boolean preparedRadio;

    @Override public void onCreate() {
        super.onCreate();
        radio = E01UsbBle.radio(this);
        radio.listen(this);
        registerReceiver(wake, new IntentFilter(Intent.ACTION_SCREEN_ON));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!E01ProjectionBoot.allowsBackgroundStart(this) || !E01ProjectionBoot.enabled(this)) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if ((intent == null || E01ProjectionBoot.START_RADIO.equals(intent.getAction()))
                && E01ProjectionBoot.canStartWaitingCarLink(this) && !E01ProjectionBoot.carLinkConnected()) {
            waitingAtBoot = true;
            preparedRadio = true;
            radio.prepare(false);
            changed();
        }
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public void onDestroy() {
        waitingAtBoot = false;
        unregisterReceiver(wake);
        radio.listen(null);
        if (preparedRadio) radio.unprepare();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override public void changed() {
        if (!waitingAtBoot || !radio.readyForStandby() || E01ProjectionBoot.carLinkConnected()
                || !E01ProjectionBoot.canStartWaitingCarLink(this) || E01CarLinkHandoff.isStopping()) return;
        waitingAtBoot = false;
        main.post(() -> {
            if (!E01ProjectionBoot.canStartWaitingCarLink(this) || E01ProjectionBoot.carLinkConnected()) return;
            if (E01CarLinkHandoff.isStopping()) {
                waitingAtBoot = true;
                return;
            }
            try {
                ((E01ProjectionBoot.CarLinkHost) getApplication()).startCarLinkAtBoot();
            } catch (RuntimeException | LinkageError failure) {
                Log.w("MiAuto/E01Boot", "Could not start CarLink", failure);
            }
        });
    }
}
