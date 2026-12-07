package com.share.connect.ble;

import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Looper;
import android.view.Surface;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.Socket;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.Security;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Runs the packaged SDK's authentication and media paths on the API 22 framework. */
public final class AuthReaderSelfTest {
    public static void main(String[] args) {
        try {
            if (Build.VERSION.SDK_INT != 22) throw new AssertionError("Expected API 22");
            if (args.length == 1 && "keystore".equals(args[0])) {
                checkKeystoreSigning();
                System.out.println("PASS API 22 SDK keystore signing");
                return;
            }
            if (args.length == 1 && "media".equals(args[0])) {
                checkAudioFocus();
                checkNavigationFocusStream();
                checkAudioTrack();
                checkVideoSurface();
                System.out.println("PASS API 22 SDK audio focus, playback and video surface lifecycle");
                return;
            }
            checkFirstRead();
            Class<?> header = Class.forName("com.ucar.protocol.MessageHeader");
            Object emptyHeader = header.getMethod("newEmptyHeader").invoke(null);
            header.getMethod("getCmdDescription").invoke(emptyHeader).hashCode();
            Method tempHeader = header.getMethod("threadLocalTempHeaderBytes");
            byte[] current = (byte[]) tempHeader.invoke(null);
            FutureTask<Object> other = new FutureTask<>(() -> tempHeader.invoke(null));
            new Thread(other).start();
            if (current.length != 20 || tempHeader.invoke(null) != current ||
                    other.get(2, TimeUnit.SECONDS) == current) {
                throw new AssertionError("Header buffers must be cached separately for each thread");
            }
            Class<?> memory = Class.forName("com.ucar.protocol.MemUtil");
            memory.getMethod("tempArray", int.class).invoke(null, 32);
            memory.getMethod("tempBuffer", int.class).invoke(null, 32);
            Class.forName("com.ucar.vehiclesdk.player.AudioPlayerV2");
            checkPeerKeyDecode();
            System.out.println("PASS API 22 SDK auth reader and P-256 peer public key decoding");
        } catch (Throwable error) {
            error.printStackTrace(System.out);
            System.exit(2);
        }
    }

    private static Object fixture(Class<?> type) throws Exception {
        Class<?> storage = Class.forName("sun.misc.Unsafe");
        for (Field field : storage.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == storage) {
                field.setAccessible(true);
                return storage.getMethod("allocateInstance", Class.class).invoke(field.get(null), type);
            }
        }
        throw new AssertionError("Fixture allocation unavailable");
    }

    private static void checkAudioFocus() throws Exception {
        Class<?> manager = Class.forName("com.ucar.vehiclesdk.player.AudioPlayerMgr");
        Object player = fixture(manager);
        Field listenerField = manager.getDeclaredField("mUCarAudioListener");
        listenerField.setAccessible(true);
        Class<?> listener = listenerField.getType();
        List<List<Object>> callbacks = new ArrayList<>();
        listenerField.set(player, Proxy.newProxyInstance(listener.getClassLoader(), new Class<?>[]{listener},
                (proxy, method, args) -> {
                    callbacks.add(Arrays.asList(args));
                    return null;
                }));
        Method notify = manager.getDeclaredMethod("notifyAudioFocusChanged", List.class, int.class);
        notify.setAccessible(true);
        Class<?> audioType = Class.forName("com.ucar.vehiclesdk.UCarCommon$AudioType");
        Object music = audioType.getField("STREAM_CAST_MUSIC").get(null);
        Object tts = audioType.getField("STREAM_TTS").get(null);
        List<Object> types = Arrays.asList(music, tts);
        int gain = AudioManager.AUDIOFOCUS_GAIN;
        int loss = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT;
        notify.invoke(player, types, gain);
        notify.invoke(player, Collections.emptyList(), gain);
        notify.invoke(player, types, loss);
        if (!callbacks.equals(Arrays.asList(Arrays.asList(music, gain), Arrays.asList(tts, gain),
                Arrays.asList(music, loss), Arrays.asList(tts, loss)))) {
            throw new AssertionError("Audio focus callbacks changed: " + callbacks);
        }
    }

    private static void checkNavigationFocusStream() throws Exception {
        AudioAttributes guidance = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        Method toStream = AudioAttributes.class.getMethod("toLegacyStreamType", AudioAttributes.class);
        int playbackStream = (Integer) toStream.invoke(null, guidance);
        int focusStream = E01CarLinkAudioFocus.legacyNavigationStream(AudioManager.STREAM_MUSIC);
        if (focusStream != playbackStream) {
            throw new AssertionError("Navigation focus stream " + focusStream + " does not match playback " + playbackStream);
        }
    }

    private static void checkAudioTrack() throws Exception {
        Class<?> thread = Class.forName("com.ucar.vehiclesdk.player.AudioPlayerV2$PlayThread");
        Object playback = fixture(thread);
        Method create = thread.getDeclaredMethod("createTrack", int.class, int.class, int.class,
                int.class, AudioAttributes.class, int.class);
        create.setAccessible(true);
        int encoding = AudioFormat.ENCODING_PCM_16BIT;
        int channels = AudioFormat.CHANNEL_OUT_STEREO;
        int rate = 48000;
        int buffer = AudioTrack.getMinBufferSize(rate, channels, encoding);
        AudioAttributes attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build();
        AudioTrack track = (AudioTrack) create.invoke(playback, encoding, rate, channels, buffer, attributes, 0);
        try {
            if (track.getState() != AudioTrack.STATE_INITIALIZED) throw new AssertionError("Audio track not initialized");
            Field field = thread.getDeclaredField("mTrack");
            field.setAccessible(true);
            field.set(playback, track);
            Method speed = thread.getDeclaredMethod("setSpeed", float.class);
            speed.setAccessible(true);
            speed.invoke(playback, 1.02f);
            track.play();
            if (track.getPlaybackRate() != Math.round(rate * 1.02f) || track.write(new byte[256], 0, 256) != 256) {
                throw new AssertionError("Audio rate adjustment or PCM write failed");
            }
        } finally {
            track.release();
        }
    }

    private static void checkVideoSurface() throws Exception {
        Looper.prepareMainLooper();
        Class<?> manager = Class.forName("com.ucar.vehiclesdk.cast.CastManager");
        Class<?> audio = Class.forName("com.ucar.vehiclesdk.audio.UCarAudioManager");
        Class<?> cast = Class.forName("com.ucar.vehiclesdk.cast.CastListener");
        Class<?> surfaceListener = Class.forName("com.ucar.vehiclesdk.IAppSurfaceStateListener");
        Object casting = manager.getConstructor(audio, cast).newInstance(null, null);
        Field mime = manager.getDeclaredField("mMimeType");
        mime.setAccessible(true);
        mime.set(casting, "video/avc");
        Field fps = manager.getDeclaredField("mDisplayFps");
        fps.setAccessible(true);
        fps.setInt(casting, 30);
        Field player = manager.getDeclaredField("mVideoPlayer");
        player.setAccessible(true);
        Method start = manager.getMethod("startCast", Surface.class, int.class, int.class,
                boolean.class, long.class, surfaceListener);
        Method pause = manager.getMethod("pauseCast");
        SurfaceTexture texture = new SurfaceTexture(0);
        Surface surface = new Surface(texture);
        try {
            if (!Boolean.TRUE.equals(start.invoke(casting, surface, 320, 240, false, 0L, null))) {
                throw new AssertionError("First SDK decoder configuration failed");
            }
            Object first = player.get(casting);
            if (!Boolean.TRUE.equals(start.invoke(casting, surface, 320, 240, false, 0L, null)) ||
                    first == null || player.get(casting) == first) {
                throw new AssertionError("API 22 decoder was not recreated on surface reattachment");
            }
            pause.invoke(casting);
            if (player.get(casting) != null) throw new AssertionError("Pausing left a configured decoder");
        } finally {
            pause.invoke(casting);
            surface.release();
            texture.release();
        }
    }

    private static void checkPeerKeyDecode() throws Exception {
        Class<?> negotiator = Class.forName("com.share.connect.security.KeyNegotiator");
        // Exercise the SDK's wire-key decoder without opening the pairing database.
        Object fixture = fixture(negotiator);
        Method agreement = negotiator.getDeclaredMethod("generateAgreementPublicKey");
        Method encode = negotiator.getDeclaredMethod("encodePublicKey", ECPublicKey.class);
        Method decode = negotiator.getDeclaredMethod("decodePublicKey", String.class, byte[].class);
        agreement.setAccessible(true);
        encode.setAccessible(true);
        decode.setAccessible(true);
        ECPublicKey expected = (ECPublicKey) agreement.invoke(fixture);
        byte[] encoded = (byte[]) encode.invoke(fixture, expected);
        ECPublicKey result = (ECPublicKey) decode.invoke(fixture, "secp256r1", encoded);
        if (encoded.length != 64 || !expected.getW().equals(result.getW()) ||
                !expected.getParams().getOrder().equals(result.getParams().getOrder())) {
            throw new AssertionError("P-256 public key changed during decoding");
        }
        try {
            decode.invoke(fixture, "secp256r1", new byte[63]);
            throw new AssertionError("A truncated public key was accepted");
        } catch (InvocationTargetException expectedFailure) {
            if (!"encoded key with wrong size".equals(expectedFailure.getCause().getMessage())) throw expectedFailure;
        }
    }

    private static void checkKeystoreSigning() throws Exception {
        if (Security.getProvider("AndroidKeyStore") == null) {
            Class<?> provider = Class.forName("android.security.AndroidKeyStoreProvider");
            Security.addProvider((Provider) provider.getConstructor().newInstance());
        }
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        String alias = "miauto-api22-selftest-" + UUID.randomUUID();
        try {
            Class<?> compat = Class.forName("com.share.connect.security.E01AuthKeyCompat");
            PublicKey publicKey = (PublicKey) compat.getMethod("generate", Context.class, String.class)
                    .invoke(null, new ContextWrapper(null), alias);
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign((PrivateKey) store.getKey(alias, null));
            signature.update(new byte[]{42});
            byte[] signed = signature.sign();
            signature.initVerify(publicKey);
            signature.update(new byte[]{42});
            if (!signature.verify(signed)) throw new AssertionError("Keystore signing failed");
        } finally {
            store.deleteEntry(alias);
        }
    }

    private static void checkFirstRead() throws Exception {
        Class<?> type = Class.forName("com.ucar.protocol.channel.ChannelType");
        Class<?> channel = Class.forName("com.ucar.protocol.channel.socket.SocketChannel");
        Object auth = channel.getConstructor(type, boolean.class, boolean.class)
                .newInstance(type.getField("AUTH").get(null), true, false);
        final boolean[] read = {false};
        Field socket = channel.getDeclaredField("mChannelSocket");
        socket.setAccessible(true);
        socket.set(auth, new Socket() {
            @Override public boolean isConnected() { return true; }
            @Override public InputStream getInputStream() {
                return new ByteArrayInputStream(new byte[0]) {
                    @Override public synchronized int read(byte[] bytes, int offset, int length) {
                        read[0] = true;
                        return -1;
                    }
                };
            }
        });
        Method connected = channel.getDeclaredMethod("setConnected", boolean.class);
        connected.setAccessible(true);
        connected.invoke(auth, true);
        Class<?> reader = Class.forName("com.ucar.protocol.channel.socket.SocketChannelReadTask");
        ((Runnable) reader.getConstructor(channel).newInstance(auth)).run();
        if (!read[0]) throw new AssertionError("SDK reader did not reach InputStream.read()");
        Class<?> message = Class.forName("com.ucar.protocol.UCarMessage");
        Class<?> callback = Class.forName("com.ucar.protocol.channel.SendFutureCallback");
        Future<?> unsent = (Future<?>) channel.getMethod("send", message, callback, boolean.class, long.class)
                .invoke(auth, null, null, false, 0L);
        if (!Boolean.FALSE.equals(unsent.get(2, TimeUnit.SECONDS))) {
            throw new AssertionError("The unsent result must remain false");
        }
    }
}
