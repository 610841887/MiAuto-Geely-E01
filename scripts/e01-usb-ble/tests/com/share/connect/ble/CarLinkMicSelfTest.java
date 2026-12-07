package com.share.connect.ble;

import android.app.Activity;
import android.app.Instrumentation;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class CarLinkMicSelfTest extends Instrumentation {
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            check(Build.VERSION.SDK_INT == 22, "use an Android 5.1 emulator");
            record(MediaRecorder.AudioSource.MIC, AudioFormat.CHANNEL_IN_MONO, 16000);
            record(MediaRecorder.AudioSource.VOICE_COMMUNICATION, AudioFormat.CHANNEL_IN_STEREO, 48000);
            record(MediaRecorder.AudioSource.VOICE_COMMUNICATION, AudioFormat.CHANNEL_IN_STEREO, 16000);
            short[] samples = {9, Short.MIN_VALUE, 2, 3, 4, 5, 6, 7};
            E01CarLinkRecorder.duplicateMono(samples, 1, 3);
            check(Arrays.equals(samples, new short[]{9, Short.MIN_VALUE, Short.MIN_VALUE, 2, 2, 3, 3, 7}),
                    "stereo expansion overwrote samples or ignored the offset");
            result.putString("stream", "CarLink mic captured mono and stereo requests and released the recorder\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            result.putString("stream", android.util.Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static void record(int source, int requestedChannels, int rate) throws Exception {
        String sdk = "com.ucar.vehiclesdk.recorder.";
        Class<?> configClass = Class.forName(sdk + "AudioConfig");
        Class<?> recorderClass = Class.forName(sdk + "CarAudioRecorder");
        Class<?> callbackClass = Class.forName(sdk + "CarAudioRecorder$Callback");
        Object config = configClass.getConstructor(int.class, int.class, int.class, int.class)
                .newInstance(rate, AudioFormat.ENCODING_PCM_16BIT, source, requestedChannels);
        CountDownLatch frame = new CountDownLatch(1);
        Object callback = Proxy.newProxyInstance(callbackClass.getClassLoader(), new Class<?>[]{callbackClass},
                (proxy, method, args) -> {
                    if (method.getName().equals("onCarCallDataCallback") && (int) args[1] > 0) {
                        int count = (int) args[1];
                        if (requestedChannels == AudioFormat.CHANNEL_IN_MONO || isStereoFrame((short[]) args[0], count)) {
                            frame.countDown();
                        }
                    }
                    return null;
                });
        Thread recorder = (Thread) recorderClass.getConstructor(configClass, boolean.class, callbackClass)
                .newInstance(config, false, callback);
        Field audio = recorderClass.getDeclaredField("mAudioRecord");
        audio.setAccessible(true);
        try {
            recorderClass.getMethod("startRecording").invoke(recorder);
            AudioRecord input = (AudioRecord) audio.get(recorder);
            check(input != null, "could not open CarLink microphone source=" + source + " rate=" + rate);
            check(input.getAudioSource() == source, "unexpected input source");
            check(input.getSampleRate() == rate && input.getChannelCount() == 1, "unexpected capture format");
            check(frame.await(5, TimeUnit.SECONDS), "no CarLink samples for source " + source);
        } finally {
            recorderClass.getMethod("stopRecording").invoke(recorder);
            recorder.join(3000);
        }
        check(!recorder.isAlive() && audio.get(recorder) == null, "recorder still active after stop");
    }

    private static boolean isStereoFrame(short[] samples, int count) {
        if (count % 2 != 0) return false;
        for (int i = 0; i < count; i += 2) {
            if (samples[i] != samples[i + 1]) return false;
        }
        return true;
    }

    private static void check(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }
}
