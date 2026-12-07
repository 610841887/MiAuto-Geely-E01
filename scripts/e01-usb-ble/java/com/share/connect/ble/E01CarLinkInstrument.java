package com.share.connect.ble;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/** Publishes CarLink media through the E01 instrument's existing media service. */
final class E01CarLinkInstrument {
    private static final String TAG = "MiAuto/E01Instrument";
    private static final String SERVICE = "com.ecarx.xui.adaptapi.diminteraction.MediaService";
    private static final String INTERFACE = "com.ecarx.xui.adaptapi.diminteraction.IDimTransListener";
    private static final String ACTION_REQUEST = "com.neusoft.optimus.mmi.AudioRequireAction";
    private static final String PREF = "cluster_media_metadata_enabled";
    private static final int SOURCE = 2;
    private static final int UPDATE_MEDIA = 2, ON_ACTION = 3, ON_SOURCE_CHANGED = 5;
    private static final long MIN_INTERVAL_MS = 2_000L;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Executor SEND = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "MiAuto E01 instrument");
        thread.setDaemon(true);
        return thread;
    });

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Endpoint[] endpoints = {
            new Endpoint("com.neusoft.shockwave.instrumentserver"),
            new Endpoint("com.neusoft.extraservice"),
    };
    private volatile Media latest;
    private volatile long lastSent = -MIN_INTERVAL_MS;
    private boolean registered;
    private final Runnable send = () -> publish(false);
    private final BroadcastReceiver requests = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent.getIntExtra("broadcastAction", -1) == 3 && latest != null) publish(true);
        }
    };

    static boolean enabled(Context context) {
        return context.getSharedPreferences("e01-carlink-instrument", Context.MODE_PRIVATE).getBoolean(PREF,
                context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).getBoolean(PREF, true));
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences("e01-carlink-instrument", Context.MODE_PRIVATE).edit().putBoolean(PREF, enabled).apply();
        E01CarLinkMedia.refreshInstrument();
    }

    E01CarLinkInstrument(Context context) {
        this.context = context;
        for (Endpoint endpoint : endpoints) endpoint.bind();
        IntentFilter filter = new IntentFilter(ACTION_REQUEST);
        try {
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(requests, filter, Context.RECEIVER_EXPORTED);
            else context.registerReceiver(requests, filter);
            registered = true;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Instrument media requests unavailable", unavailable);
        }
    }

    void update(String title, String artist, String album, boolean playing) {
        latest = new Media(formatText(title), formatText(artist), formatText(album), playing);
        for (Endpoint endpoint : endpoints) endpoint.bind();
        schedule();
    }

    private void schedule() {
        main.removeCallbacks(send);
        main.postDelayed(send, Math.max(400L, lastSent + MIN_INTERVAL_MS - SystemClock.uptimeMillis()));
    }

    private void publish(boolean replay) {
        Media frame = latest;
        if (frame == null) return;
        SEND.execute(() -> {
            if (latest != frame) return;
            if (!replay && SystemClock.uptimeMillis() - lastSent < MIN_INTERVAL_MS) {
                main.post(() -> { if (latest == frame) schedule(); });
                return;
            }
            boolean sent = false;
            for (Endpoint endpoint : endpoints) sent |= endpoint.update(frame, replay);
            if (sent) lastSent = SystemClock.uptimeMillis();
        });
    }

    void clear() {
        latest = null;
        main.removeCallbacks(send);
        SEND.execute(this::clearEndpoints);
    }

    void close() {
        latest = null;
        main.removeCallbacks(send);
        if (registered) {
            context.unregisterReceiver(requests);
            registered = false;
        }
        SEND.execute(() -> {
            clearEndpoints();
            main.post(() -> { for (Endpoint endpoint : endpoints) endpoint.unbind(); });
        });
    }

    private void clearEndpoints() {
        for (Endpoint endpoint : endpoints) endpoint.clear();
        lastSent = -MIN_INTERVAL_MS;
    }

    static String formatText(String value) {
        if (value == null) return " ";
        String text = WHITESPACE.matcher(value.replace('　', ' ').replace('～', '~')
                .replace('〜', '~').replace('／', '/').replace("・", " · ")).replaceAll(" ").trim();
        if (text.isEmpty()) return " ";
        if (text.length() <= 31) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(30)) ? 30 : 31);
    }

    private static final class Media {
        static final Media BLANK = new Media(" ", " ", " ", false);
        final String title;
        final String artist;
        final String album;
        final boolean playing;

        Media(String title, String artist, String album, boolean playing) {
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.playing = playing;
        }

        boolean sameTrack(Media other) {
            return other != null && title.equals(other.title) && artist.equals(other.artist) && album.equals(other.album);
        }
    }

    private final class Endpoint implements ServiceConnection {
        private final ComponentName component;
        private volatile IBinder binder;
        private boolean bound;
        private Media published;
        private IBinder publishedTo;

        Endpoint(String packageName) { component = new ComponentName(packageName, SERVICE); }

        void bind() {
            if (bound) return;
            Intent intent = new Intent(SERVICE).setComponent(component);
            try {
                if (context.getPackageManager().resolveService(intent, 0) != null) {
                    bound = context.bindService(intent, this, Context.BIND_AUTO_CREATE);
                }
            } catch (RuntimeException unavailable) {
                Log.w(TAG, "Could not bind instrument media service", unavailable);
            }
        }

        void unbind() {
            try {
                if (bound) context.unbindService(this);
            } catch (IllegalArgumentException alreadyUnbound) {
                Log.w(TAG, "Instrument media service already unbound", alreadyUnbound);
            }
            bound = false;
            binder = null;
        }

        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            binder = service;
            publish(true);
        }

        @Override public void onServiceDisconnected(ComponentName name) { binder = null; }

        boolean update(Media frame, boolean replay) {
            IBinder service = binder;
            if (service == null) return false;
            boolean newTrack = publishedTo != service || !frame.sameTrack(published);
            if (!replay && frame != Media.BLANK && !newTrack && published.playing == frame.playing) return false;
            try {
                if (replay || newTrack || frame == Media.BLANK) {
                    transact(service, ON_SOURCE_CHANGED, data -> data.writeInt(SOURCE));
                    transact(service, UPDATE_MEDIA, data -> {
                        data.writeInt(0);
                        data.writeString(frame.title);
                        data.writeString(frame.album);
                        data.writeString(frame.artist);
                        data.writeString(frame == Media.BLANK ? "" : "http://miauto");
                        data.writeInt(SOURCE);
                    });
                }
                transact(service, ON_ACTION, data -> {
                    data.writeInt(frame.playing ? 1 : 2);
                    data.writeInt(SOURCE);
                });
                published = frame == Media.BLANK ? null : frame;
                publishedTo = service;
                return true;
            } catch (RemoteException | RuntimeException unavailable) {
                Log.w(TAG, "Instrument media update failed", unavailable);
                return false;
            }
        }

        void clear() {
            if (published != null) update(Media.BLANK, false);
            published = null;
            publishedTo = null;
        }
    }

    private interface Arguments { void write(Parcel data); }

    private static void transact(IBinder service, int code, Arguments arguments) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(INTERFACE);
            arguments.write(data);
            if (!service.transact(code, data, reply, 0)) throw new RemoteException("Instrument rejected transaction " + code);
            reply.readException();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }
}
