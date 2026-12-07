package com.share.connect.ble;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

/** Exercises the SDK playback loop with PCM already waiting in the queue. */
public final class CarLinkAudioPlaybackSelfTest {
    private static final int SAMPLE_RATE = 48_000;

    public static void main(String[] args) throws Exception {
        Context context = new E01BootHotspotSelfTest.TestContext(new File(args[0]));
        verify(context, "STREAM_CAST_MUSIC", SAMPLE_RATE);
        verify(context, "STREAM_TTS", 57_600);
        System.out.println("PASS CarLink background music stays at normal speed on Android 5.1");
        System.exit(0);
    }

    private static void verify(Context context, String stream, int expectedRate) throws Exception {
        Class<?> player = Class.forName("com.ucar.vehiclesdk.player.AudioPlayerV2$PlayThread");
        Class<?> listener = Class.forName("com.ucar.vehiclesdk.player.AudioPlayerV2$IAudioBuffingChangedListener");
        Class<?> type = Class.forName("com.ucar.vehiclesdk.UCarCommon$AudioType");
        Object audioType = type.getField(stream).get(null);
        Constructor<?> constructor = player.getDeclaredConstructor(Context.class, int.class, int.class,
                int.class, AudioAttributes.class, int.class, type, listener);
        constructor.setAccessible(true);
        Thread playback = (Thread) constructor.newInstance(context, AudioFormat.ENCODING_PCM_16BIT, SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(),
                AudioManager.AUDIO_SESSION_ID_GENERATE, audioType, null);
        Field trackField = field(player, "mTrack");
        ((AudioTrack) trackField.get(playback)).release();
        TestTrack track = new TestTrack(playback);
        trackField.set(playback, track);
        field(player, "mBuffingBytes").setInt(playback, 0);
        field(player, "mFastBufferingBytes").setInt(playback, 4096);
        Object pcm = field(player, "mPcmQueue").get(playback);
        Method put = pcm.getClass().getMethod("putData", ByteBuffer.class);
        try {
            for (int i = 0; i < 3; i++) put.invoke(pcm, ByteBuffer.allocate(4096));
            playback.run();
            if (track.writes != 2 || track.fastestRate != expectedRate) {
                throw new AssertionError(stream + " writes=" + track.writes + ", rate=" + track.fastestRate);
            }
        } finally {
            track.release();
        }
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static final class TestTrack extends AudioTrack {
        private final Thread playback;
        private final Field running;
        int writes;
        int fastestRate = SAMPLE_RATE;

        TestTrack(Thread playback) throws Exception {
            super(AudioManager.STREAM_MUSIC, SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT, getMinBufferSize(SAMPLE_RATE,
                            AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT), MODE_STREAM);
            this.playback = playback;
            running = field(playback.getClass(), "mRunning");
        }

        @Override public int setPlaybackRate(int rate) {
            fastestRate = Math.max(fastestRate, rate);
            return AudioTrack.SUCCESS;
        }

        @Override public int write(byte[] data, int offset, int size) {
            if (++writes == 2) {
                try {
                    running.setBoolean(playback, false);
                } catch (IllegalAccessException impossible) {
                    throw new AssertionError(impossible);
                }
            }
            return size;
        }
    }
}
