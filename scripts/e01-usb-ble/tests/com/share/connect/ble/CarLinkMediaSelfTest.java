package com.share.connect.ble;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseIntArray;
import android.view.KeyEvent;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

public final class CarLinkMediaSelfTest {
    private static final class Host extends ContextWrapper implements E01ProjectionBoot.CarLinkHost {
        final List<String> keys = new ArrayList<>();
        Host(Context base) { super(base); }
        @Override public Context getApplicationContext() { return this; }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            return super.getSharedPreferences("e01-carlink-media-self-test", mode);
        }
        @Override public Object getSystemService(String name) {
            if (!AUDIO_SERVICE.equals(name)) return super.getSystemService(name);
            try {
                // app_process has no Application attached to the underlying package context.
                return AudioManager.class.getConstructor(Context.class).newInstance(this);
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }
        @Override public boolean bindService(Intent intent, ServiceConnection connection, int flags) { return false; }
        @Override public void startCarLinkAtBoot() {}
        @Override public void stopCarLink() {}
        @Override public void showCarLinkProjection() {}
        @Override public boolean forwardCarLinkMediaKey(int code, boolean down, long time) {
            keys.add(code + ":" + down);
            return true;
        }
    }

    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();
        Class<?> activityThread = Class.forName("android.app.ActivityThread");
        Object thread = activityThread.getMethod("systemMain").invoke(null);
        Context system = (Context) activityThread.getMethod("getSystemContext").invoke(thread);
        Host host = new Host(system.createPackageContext("com.android.shell", 0));
        SharedPreferences prefs = host.getSharedPreferences("settings", Context.MODE_PRIVATE);
        prefs.edit().clear().apply();
        Handler handler = new Handler(Looper.getMainLooper());
        List<String> originalKeys = new ArrayList<>();
        MediaSession original = new MediaSession(host, "CarLink test original player");
        original.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS);
        original.setCallback(new MediaSession.Callback() {
            @Override public boolean onMediaButtonEvent(Intent intent) {
                KeyEvent key = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                originalKeys.add(key.getKeyCode() + ":" + key.getAction() + ":" + key.getRepeatCount());
                return true;
            }
        }, handler);
        original.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1).build());
        original.setActive(true);
        E01CarLinkMedia.onConnectionChanged(host, true);
        try {
            MediaSession first = session();
            check(first != null && first.isActive(), "online session must be active");
            check(!E01CarLinkMedia.blocksTrackKey(KeyEvent.KEYCODE_MEDIA_NEXT), "online forwards track keys");
            dispatch(first, KeyEvent.KEYCODE_MEDIA_NEXT);
            dispatch(first, KeyEvent.KEYCODE_MEDIA_REWIND);
            dispatch(first, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
            ByteArrayOutputStream cover = new ByteArrayOutputStream();
            Bitmap bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.RGB_565);
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, cover);
            bitmap.recycle();
            E01CarLinkMedia.onMusic("Track", "Artist", "Album", true, 1, cover.toByteArray());
            handler.postDelayed(() -> finish(host, first, original, originalKeys, prefs), 1000L);
        } catch (Throwable failure) {
            E01CarLinkMedia.onConnectionChanged(host, false);
            original.release();
            throw failure;
        }
        Looper.loop();
    }

    private static void dispatch(MediaSession session, int code) {
        long time = SystemClock.uptimeMillis();
        session.getController().dispatchMediaButtonEvent(new KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 0));
        session.getController().dispatchMediaButtonEvent(new KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 1));
        session.getController().dispatchMediaButtonEvent(new KeyEvent(time, time, KeyEvent.ACTION_UP, code, 0));
    }

    private static void finish(Host host, MediaSession first, MediaSession original, List<String> originalKeys,
                               SharedPreferences prefs) {
        int result = 0;
        try {
            check(host.keys.equals(Arrays.asList("87:true", "87:false", "88:true", "88:false")), host.keys.toString());
            check(originalKeys.equals(Arrays.asList("85:0:0", "85:0:1", "85:1:0")),
                    "declined exclusive delivery returned to the original player: " + originalKeys);
            check(first.isActive(), "CarLink resumes handling mapped keys after returning an unbound key");
            MediaMetadata metadata = first.getController().getMetadata();
            check("Track".equals(metadata.getString(MediaMetadata.METADATA_KEY_TITLE)), "song title");
            check("Artist".equals(metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)), "song artist");
            check(metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null, "cover");
            check("Track".equals(metadata.getDescription().getTitle()), "title on system media cards");
            check(metadata.getDescription().getIconBitmap() != null, "cover on system media cards");
            checkCustomMappings(host, prefs);
            checkOrderedKeys(host);
            E01CarLinkMedia.onProjectionExited();
            check(E01CarLinkMedia.blocksTrackKey(KeyEvent.KEYCODE_MEDIA_NEXT) && session() == null, "exit releases keys");
            check(!press(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD), "exited CarLink declines custom keys");
            E01CarLinkMedia.onProjectionResumed();
            check(session() != null && session() != first, "resume claims a new session");
            E01CarLinkMedia.onConnectionChanged(host, false);
            check(E01CarLinkMedia.blocksTrackKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) && session() == null,
                    "disconnect releases keys");
            check(!press(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD), "offline CarLink declines custom keys");
            check(!E01CarLinkMedia.blocksTrackKey(KeyEvent.KEYCODE_VOLUME_UP), "volume remains independent");
            System.out.println("PASS CarLink wheel bindings, original-player delivery, voice keys, and exit/disconnect.");
        } catch (Throwable failure) {
            failure.printStackTrace(System.out);
            result = 1;
        } finally {
            E01CarLinkMedia.onConnectionChanged(host, false);
            original.release();
            prefs.edit().clear().apply();
        }
        System.exit(result);
    }

    private static void checkOrderedKeys(Host host) throws ReflectiveOperationException {
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {}
        };
        Class<?> pending = Class.forName("android.content.BroadcastReceiver$PendingResult");
        // Android 5.1's result for an ordered delivery, without registering an app_process receiver.
        Object result = pending.getConstructor(int.class, String.class, Bundle.class, int.class,
                boolean.class, boolean.class, IBinder.class, int.class)
                .newInstance(0, null, null, 0, true, false, null, 0);
        BroadcastReceiver.class.getMethod("setPendingResult", pending).invoke(receiver, result);
        Intent intent = new Intent(Intent.ACTION_MEDIA_BUTTON);
        for (int code : new int[] {KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE}) {
            E01CarLinkMedia.onWheelBroadcast(receiver, host, intent, new KeyEvent(KeyEvent.ACTION_DOWN, code));
            check(!receiver.getAbortBroadcast(), "ordered unbound keys continue to the original receiver");
        }
        KeyEvent mapped = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);
        E01CarLinkMedia.onWheelBroadcast(receiver, host, intent, mapped);
        check(receiver.getAbortBroadcast(), "an online CarLink binding only aborts its own ordered key");
    }

    private static void checkCustomMappings(Host host, SharedPreferences prefs) {
        prefs.edit().putStringSet("key-codes", new HashSet<>(Arrays.asList("87-90", "88-231"))).apply();
        SparseIntArray legacy = E01CarLinkKeys.load(host);
        check(legacy.get(90) == 87 && legacy.get(231) == 0, "retain valid older bindings only");
        prefs.edit().putStringSet("e01-carlink-wheel-keys", new HashSet<>(Arrays.asList(
                "88-87", "87-90", "87-231", "88-219", "87-79", "88-200231"))).apply();
        E01CarLinkMedia.reloadWheelKeys();
        host.keys.clear();
        check(press(87) && press(90), "custom previous and next");
        for (int code : new int[] {88, 89, 79, 219, 231, 200231}) {
            check(!press(code), "CarLink must decline unbound and voice keys: " + code);
        }
        check(host.keys.equals(Arrays.asList("88:true", "88:false", "87:true", "87:false")), host.keys.toString());
    }

    private static boolean press(int code) {
        long time = SystemClock.uptimeMillis();
        boolean down = E01CarLinkMedia.onWheelKey(new KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 0));
        KeyEvent release = new KeyEvent(time, time, KeyEvent.ACTION_UP, code, 0);
        boolean up = E01CarLinkMedia.onWheelKey(release);
        check(down == up, "down and up use the same route for " + code);
        check(E01CarLinkMedia.onWheelKey(release) == up, "a repeated delivery keeps the same route for " + code);
        return down;
    }

    private static MediaSession session() throws Exception {
        Field active = E01CarLinkMedia.class.getDeclaredField("active");
        active.setAccessible(true);
        Object entry = active.get(null);
        if (entry == null) return null;
        Field media = entry.getClass().getDeclaredField("mediaSession");
        media.setAccessible(true);
        return (MediaSession) media.get(entry);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
