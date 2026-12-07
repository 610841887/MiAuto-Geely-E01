package com.share.connect.ble;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseIntArray;
import android.util.SparseLongArray;
import android.view.KeyEvent;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Publishes music and owns the media keys for the current CarLink session. */
public final class E01CarLinkMedia {
    private static final String TAG = "MiAuto/E01CarLinkMedia";
    private static final int MAX_COVER_BYTES = 8 * 1024 * 1024;
    private static final int COVER_SIZE = 256;
    private static final long TRACK_ACTIONS = PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ArrayDeque<String> RETURNED_KEYS = new ArrayDeque<>();
    private static final Executor ARTWORK = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "CarLink-Artwork");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile Session active;

    private E01CarLinkMedia() {}

    static void onConnectionChanged(Context context, boolean connected) {
        Session old = active;
        Session next = connected ? new Session(context.getApplicationContext()) : null;
        active = next;
        onMain(() -> {
            if (old != null) old.close();
            if (next != null && active == next) next.openMediaSession();
        });
    }

    public static void onProjectionResumed() {
        Session session = active;
        if (session != null) {
            session.acceptKeys = true;
            onMain(session::openMediaSession);
        }
    }

    public static void onProjectionExited() {
        Session session = active;
        if (session != null) {
            session.acceptKeys = false;
            onMain(() -> {
                session.claimedPresses.clear();
                session.dropMediaSession();
            });
        }
    }

    public static boolean blocksTrackKey(int keyCode) {
        Session session = active;
        return (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND)
                && (session == null || !session.ownsKeys());
    }

    static void refreshInstrument() {
        onMain(() -> {
            Session session = active;
            if (session != null) session.publishInstrument();
        });
    }

    static void reloadWheelKeys() {
        Session session = active;
        if (session != null) session.keyBindings = E01CarLinkKeys.load(session.context);
    }

    public static boolean onWheelKey(KeyEvent event) {
        Session session = active;
        return session != null && event != null && !RETURNED_KEYS.contains(keyToken(event))
                && session.handleWheelKey(event.getKeyCode(), event.getAction(), event.getRepeatCount(), event.getDownTime());
    }

    public static void onWheelBroadcast(BroadcastReceiver receiver, Context context, Intent intent, KeyEvent event) {
        if (onWheelKey(event)) {
            if (receiver.isOrderedBroadcast()) receiver.abortBroadcast();
        } else if (!receiver.isOrderedBroadcast() && Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())
                && (intent.getComponent() != null || intent.getPackage() != null)) {
            returnWheelKey(context, event);
        }
    }

    public static void onLegacyWheelKey(BroadcastReceiver receiver, int code, boolean down) {
        Session session = active;
        int action = down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP;
        if (session != null && session.handleWheelKey(code, action, 0, 0L) && receiver.isOrderedBroadcast()) {
            receiver.abortBroadcast();
        }
    }

    private static String keyToken(KeyEvent event) {
        return event.getDeviceId() + ":" + event.getDownTime() + ":" + event.getEventTime() + ":" + event.getKeyCode()
                + ":" + event.getAction() + ":" + event.getRepeatCount();
    }

    private static boolean returnWheelKey(Context context, KeyEvent event) {
        // AudioManager accepts media keys. The system handles assist keys outside this path.
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_RECORD:
            case KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK:
                break;
            default:
                return false;
        }
        if (event.getEventTime() == 0L) {
            event = KeyEvent.changeTimeRepeat(event, SystemClock.uptimeMillis(), event.getRepeatCount());
        }
        String token = keyToken(event);
        if (RETURNED_KEYS.contains(token)) return true;
        if (RETURNED_KEYS.size() == 32) RETURNED_KEYS.removeFirst();
        RETURNED_KEYS.addLast(token);

        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) return false;
        Session session = active;
        MediaSession target = session == null ? null : session.mediaSession;
        try {
            // Let Android pick the next recipient while our session is out of the media-button slot.
            if (target != null) target.setActive(false);
            audio.dispatchMediaKeyEvent(event);
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                Log.d(TAG, "Returned steering key to head unit: " + event.getKeyCode());
            }
            return true;
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not return steering key to head unit", failure);
            return false;
        } finally {
            if (target != null && session.ownsKeys()) onMain(() -> target.setActive(true));
        }
    }

    public static void onMusic(String title, String artist, String album, boolean playing, int appId, byte[] cover) {
        Session session = active;
        if (session == null) return;
        Track track = new Track(text(title), text(artist), text(album), appId);
        onMain(() -> {
            if (active == session) session.update(track, playing, cover);
        });
    }

    public static void clearMusic(int appId) {
        Session session = active;
        if (session == null) return;
        onMain(() -> {
            if (active == session && session.track != null && session.track.appId == appId) {
                session.clearTrack();
            }
        });
    }

    private static String text(String value) {
        if (value == null) return "";
        value = value.trim();
        return value.length() <= 512 ? value : value.substring(0, 512);
    }

    private static void onMain(Runnable action) {
        Runnable guarded = () -> {
            try {
                action.run();
            } catch (RuntimeException failure) {
                Log.w(TAG, "CarLink media update failed", failure);
            }
        };
        if (Looper.myLooper() == MAIN.getLooper()) guarded.run();
        else MAIN.post(guarded);
    }

    private static Bitmap decodeCover(byte[] bytes) {
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            int edge = Math.max(options.outWidth, options.outHeight);
            if (options.outWidth <= 0 || options.outHeight <= 0 || edge > 16384) return null;
            options.inSampleSize = 1;
            while (edge > COVER_SIZE * options.inSampleSize) options.inSampleSize *= 2;
            options.inJustDecodeBounds = false;
            options.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } catch (RuntimeException | OutOfMemoryError unreadable) {
            Log.w(TAG, "Could not decode CarLink artwork", unreadable);
            return null;
        }
    }

    private static final class Track {
        final String title;
        final String artist;
        final String album;
        final int appId;

        Track(String title, String artist, String album, int appId) {
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.appId = appId;
        }

        boolean sameSong(Track old) {
            return old != null && appId == old.appId && Objects.equals(title, old.title)
                    && Objects.equals(artist, old.artist) && Objects.equals(album, old.album);
        }
    }

    private static final class Session {
        final Context context;
        final SparseLongArray claimedPresses = new SparseLongArray();
        SparseIntArray keyBindings;
        volatile boolean acceptKeys = true;
        MediaSession mediaSession;
        E01CarLinkInstrument instrument;
        Track track;
        boolean playing;
        byte[] coverSource;
        byte[] lastCover;
        byte[] pendingCover;
        Bitmap artwork;
        boolean decoding;

        Session(Context context) {
            this.context = context;
            keyBindings = E01CarLinkKeys.load(context);
        }

        boolean ownsKeys() {
            return active == this && acceptKeys && !E01CarLinkHandoff.isStopping();
        }

        boolean handleWheelKey(int code, int action, int repeat, long downTime) {
            if (!ownsKeys() || (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP)) return false;
            if (claimedPresses.get(code, -1) == downTime) {
                // The same hardware press can arrive through both the window and media routes.
                if (action == KeyEvent.ACTION_UP && downTime == 0L) claimedPresses.delete(code);
                return true;
            }
            if (action != KeyEvent.ACTION_DOWN || repeat != 0) return false;
            int command = keyBindings.get(code);
            if (command == 0 || !tap(command, downTime == 0 ? SystemClock.uptimeMillis() : downTime)) return false;
            claimedPresses.put(code, downTime);
            return true;
        }

        void openMediaSession() {
            if (!ownsKeys() || mediaSession != null) return;
            try {
                mediaSession = new MediaSession(context, "MiAuto CarLink");
                mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                        | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
                // An active session can receive keys without leaving a fallback receiver in the system.
                mediaSession.setMediaButtonReceiver(null);
                MediaSession target = mediaSession;
                mediaSession.setCallback(new MediaSession.Callback() {
                    @Override public boolean onMediaButtonEvent(Intent intent) {
                        if (intent == null) return false;
                        KeyEvent event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                        if (event == null) return false;
                        if (mediaSession == target && active == Session.this && onWheelKey(event)) return true;
                        if (!ownsKeys()) dropMediaSession();
                        return returnWheelKey(context, event);
                    }

                    @Override public void onSkipToNext() {
                        if (mediaSession == target) tap(KeyEvent.KEYCODE_MEDIA_NEXT, SystemClock.uptimeMillis());
                    }

                    @Override public void onSkipToPrevious() {
                        if (mediaSession == target) tap(KeyEvent.KEYCODE_MEDIA_PREVIOUS, SystemClock.uptimeMillis());
                    }
                }, MAIN);
                publishAndroidMedia();
                mediaSession.setActive(true);
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not open CarLink media session", failure);
                dropMediaSession();
            }
        }

        private boolean tap(int keyCode, long time) {
            if (!ownsKeys() || !(context instanceof E01ProjectionBoot.CarLinkHost)) return false;
            E01ProjectionBoot.CarLinkHost host = (E01ProjectionBoot.CarLinkHost) context;
            if (!host.forwardCarLinkMediaKey(keyCode, true, time)) return false;
            host.forwardCarLinkMediaKey(keyCode, false, time);
            return true;
        }

        void update(Track update, boolean nowPlaying, byte[] cover) {
            // Some playback-only notices carry no text for the still-active player.
            if (track != null && track.appId == update.appId && update.title.isEmpty() && update.artist.isEmpty()) {
                update = track;
            }
            boolean changed = !update.sameSong(track);
            if (changed) {
                track = update;
                artwork = null;
                coverSource = null;
                lastCover = null;
                pendingCover = null;
            }
            if (changed || playing != nowPlaying) {
                playing = nowPlaying;
                publishAndroidMedia();
                publishInstrument();
            }
            if (cover == coverSource || cover == null || cover.length == 0 || cover.length > MAX_COVER_BYTES) return;
            coverSource = cover;
            if (Arrays.equals(cover, lastCover)) return;
            lastCover = cover.clone();
            pendingCover = lastCover;
            decodeNextCover();
        }

        private void decodeNextCover() {
            if (decoding || pendingCover == null) return;
            byte[] bytes = pendingCover;
            pendingCover = null;
            decoding = true;
            ARTWORK.execute(() -> {
                Bitmap decoded = decodeCover(bytes);
                onMain(() -> {
                    decoding = false;
                    if (active == this && bytes == lastCover) {
                        artwork = decoded;
                        publishAndroidMedia();
                    } else if (decoded != null) {
                        decoded.recycle();
                    }
                    if (active == this) decodeNextCover();
                });
            });
        }

        void clearTrack() {
            track = null;
            playing = false;
            artwork = null;
            coverSource = null;
            lastCover = null;
            pendingCover = null;
            publishAndroidMedia();
            publishInstrument();
        }

        private void publishAndroidMedia() {
            if (mediaSession == null) return;
            MediaMetadata metadata = null;
            if (track != null) {
                MediaMetadata.Builder content = new MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, track.title)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artist)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, track.artist)
                        .putString(MediaMetadata.METADATA_KEY_ALBUM, track.album)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, track.album);
                if (artwork != null) {
                    content.putBitmap(MediaMetadata.METADATA_KEY_ART, artwork)
                            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
                            .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, artwork);
                }
                metadata = content.build();
            }
            mediaSession.setMetadata(metadata);
            int state = track == null ? PlaybackState.STATE_NONE
                    : playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
            mediaSession.setPlaybackState(new PlaybackState.Builder().setActions(TRACK_ACTIONS)
                    .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, playing ? 1f : 0f).build());
        }

        private void publishInstrument() {
            if (!E01CarLinkInstrument.enabled(context)) {
                closeInstrument();
                return;
            }
            if (track == null || (track.title.isEmpty() && track.artist.isEmpty())) {
                if (instrument != null) instrument.clear();
                return;
            }
            if (instrument == null) instrument = new E01CarLinkInstrument(context);
            instrument.update(track.title, track.artist, track.album, playing);
        }

        private void closeInstrument() {
            if (instrument == null) return;
            instrument.close();
            instrument = null;
        }

        void dropMediaSession() {
            MediaSession previous = mediaSession;
            mediaSession = null;
            if (previous == null) return;
            try {
                previous.release();
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not release CarLink media session", failure);
            }
        }

        void close() {
            acceptKeys = false;
            dropMediaSession();
            closeInstrument();
            track = null;
            coverSource = null;
            lastCover = null;
            pendingCover = null;
            artwork = null;
        }
    }
}
