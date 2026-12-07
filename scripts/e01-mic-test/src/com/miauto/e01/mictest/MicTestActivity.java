package com.miauto.e01.mictest;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;

public final class MicTestActivity extends Activity {
    private static final String TAG = "E01MicTest";
    private static final int MICROPHONE_PERMISSION = 1;
    private static final int MAX_SECONDS = 10;
    private static final int PCM = AudioFormat.ENCODING_PCM_16BIT;
    private static final int[] SOURCES = {
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
    };
    private static final int[] SAMPLE_RATES = {16_000, 48_000, 44_100};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable playbackTimeout = this::stopPlayback;
    private Spinner source;
    private TextView level;
    private TextView status;
    private ProgressBar meter;
    private Button captureButton;
    private Button playbackButton;
    private boolean visible;
    private Capture capture;
    private Clip clip;
    private AudioTrack playback;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        source = findViewById(R.id.source);
        level = findViewById(R.id.level_value);
        status = findViewById(R.id.status);
        meter = findViewById(R.id.meter);
        captureButton = findViewById(R.id.capture);
        playbackButton = findViewById(R.id.playback);

        ArrayAdapter<CharSequence> sources = ArrayAdapter.createFromResource(
                this, R.array.sources, android.R.layout.simple_spinner_item);
        sources.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        source.setAdapter(sources);

        captureButton.setOnClickListener(view -> {
            if (capture == null) {
                startCapture();
            } else {
                status.setText(R.string.stopping);
                capture.requestStop();
                updateControls();
            }
        });
        playbackButton.setOnClickListener(view -> {
            if (playback == null) startPlayback();
            else stopPlayback();
        });
        updateControls();
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
    }

    @Override protected void onStop() {
        visible = false;
        if (capture != null) capture.requestStop();
        stopPlayback();
        super.onStop();
    }

    private void startCapture() {
        if (!visible || capture != null || playback != null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MICROPHONE_PERMISSION);
            return;
        }
        clip = null;
        meter.setProgress(0);
        level.setText(R.string.level_unavailable);
        status.setText(R.string.opening);
        capture = new Capture(SOURCES[source.getSelectedItemPosition()]);
        updateControls();
        new Thread(capture, "e01-mic-capture").start();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != MICROPHONE_PERMISSION) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startCapture();
        else status.setText(R.string.permission_denied);
    }

    private void updateControls() {
        source.setEnabled(capture == null && playback == null);
        captureButton.setEnabled(playback == null && (capture == null || !capture.stopping));
        captureButton.setText(capture == null ? R.string.start : R.string.stop);
        playbackButton.setEnabled(capture == null && clip != null);
        playbackButton.setText(playback == null ? R.string.play : R.string.stop_playback);
    }

    static double levelDbFs(short[] samples, int offset, int count) {
        double energy = 0;
        for (int i = offset; i < offset + count; i++) {
            int sample = samples[i];
            energy += sample * sample;
        }
        return energy == 0 ? Double.NEGATIVE_INFINITY : 20 * Math.log10(Math.sqrt(energy / count) / 32768.0);
    }

    private void showCapture(double dbFs, int rate, int frames) {
        double fraction = Math.max(0, Math.min(1, (dbFs + 60) / 60));
        meter.setProgress((int) Math.round(fraction * meter.getMax()));
        if (dbFs == Double.NEGATIVE_INFINITY) level.setText(R.string.level_silence);
        else level.setText(getString(R.string.level_value, dbFs));
        status.setText(getString(R.string.recording, rate, frames / (double) rate));
    }

    private void captureFinished(Capture completed, Clip result, String error) {
        if (capture != completed || isDestroyed()) return;
        capture = null;
        clip = result;
        if (error != null) status.setText(getString(R.string.capture_failed, error));
        else if (clip == null) status.setText(R.string.no_samples);
        else showClipStatus();
        updateControls();
    }

    private void showClipStatus() {
        status.setText(getString(R.string.recorded, clip.seconds(), clip.rate));
    }

    private void startPlayback() {
        if (clip == null || capture != null) return;
        AudioTrack track = null;
        try {
            int channel = AudioFormat.CHANNEL_OUT_MONO;
            int min = AudioTrack.getMinBufferSize(clip.rate, channel, PCM);
            track = new AudioTrack(AudioManager.STREAM_MUSIC, clip.rate, channel, PCM,
                    Math.max(min, clip.count * Short.BYTES), AudioTrack.MODE_STATIC);
            if (track.getState() == AudioTrack.STATE_UNINITIALIZED
                    || track.write(clip.samples, 0, clip.count) != clip.count) {
                throw new IllegalStateException("AudioTrack could not load the recording");
            }
            track.setPlaybackPositionUpdateListener(new AudioTrack.OnPlaybackPositionUpdateListener() {
                @Override public void onMarkerReached(AudioTrack finished) {
                    if (finished == playback) stopPlayback();
                }

                @Override public void onPeriodicNotification(AudioTrack ignored) { }
            }, main);
            track.setNotificationMarkerPosition(clip.count);
            playback = track;
            track.play();
            main.postDelayed(playbackTimeout, Math.round(clip.seconds() * 1000) + 1000);
            status.setText(getString(R.string.playing, clip.seconds()));
        } catch (RuntimeException failure) {
            if (track != null) track.release();
            playback = null;
            status.setText(R.string.playback_failed);
            Log.w(TAG, "Playback failed", failure);
        }
        updateControls();
    }

    private void stopPlayback() {
        if (playback == null) return;
        AudioTrack track = playback;
        playback = null;
        main.removeCallbacks(playbackTimeout);
        try {
            track.stop();
        } catch (IllegalStateException failure) {
            Log.w(TAG, "Could not stop playback", failure);
        } finally {
            track.release();
        }
        showClipStatus();
        updateControls();
    }

    private static AudioRecord openInput(int source) {
        for (int rate : SAMPLE_RATES) {
            int channel = AudioFormat.CHANNEL_IN_MONO;
            int minimum = AudioRecord.getMinBufferSize(rate, channel, PCM);
            if (minimum <= 0) continue;
            try {
                AudioRecord input = new AudioRecord(source, rate, channel, PCM, Math.max(minimum * 2, rate / 2));
                if (input.getState() == AudioRecord.STATE_INITIALIZED) return input;
                input.release();
            } catch (IllegalArgumentException unsupportedRate) {
                Log.w(TAG, "Microphone rejected sample rate " + rate, unsupportedRate);
            }
        }
        throw new IllegalStateException("无法初始化录音设备");
    }

    private static void stopInput(AudioRecord input) {
        if (input == null || input.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) return;
        try {
            input.stop();
        } catch (IllegalStateException failure) {
            Log.w(TAG, "Could not stop capture", failure);
        }
    }

    private final class Capture implements Runnable {
        private final int audioSource;
        private volatile boolean stopping;
        private AudioRecord input;

        Capture(int audioSource) {
            this.audioSource = audioSource;
        }

        synchronized void requestStop() {
            stopping = true;
            stopInput(input);
        }

        @Override public void run() {
            AudioRecord recorder = null;
            short[] samples = null;
            int rate = 0;
            int frames = 0;
            String error = null;
            try {
                if (stopping) return;
                recorder = openInput(audioSource);
                rate = recorder.getSampleRate();
                samples = new short[rate * MAX_SECONDS];
                synchronized (this) {
                    if (stopping) return;
                    input = recorder;
                }
                recorder.startRecording();
                if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING && !stopping) {
                    throw new IllegalStateException("车机未进入录音状态");
                }
                Log.i(TAG, "Capture started source=" + audioSource + " rate=" + rate);
                int sampleRate = rate;
                long deadline = SystemClock.elapsedRealtime() + (MAX_SECONDS + 2) * 1000L;
                while (!stopping && frames < samples.length && SystemClock.elapsedRealtime() < deadline) {
                    int read = recorder.read(samples, frames, Math.min(rate / 12, samples.length - frames));
                    if (stopping) break;
                    if (read < 0) throw new IllegalStateException("读取录音失败（" + read + "）");
                    if (read == 0) {
                        SystemClock.sleep(10);
                        continue;
                    }
                    double dbFs = levelDbFs(samples, frames, read);
                    frames += read;
                    int total = frames;
                    main.post(() -> {
                        if (capture == this && !stopping && visible) showCapture(dbFs, sampleRate, total);
                    });
                }
            } catch (RuntimeException failure) {
                if (!stopping) {
                    error = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                    Log.w(TAG, "Capture failed", failure);
                }
            } finally {
                synchronized (this) {
                    input = null;
                }
                if (recorder != null) {
                    stopInput(recorder);
                    recorder.release();
                }
                Clip result = frames == 0 ? null : new Clip(samples, frames, rate);
                String message = error;
                Log.i(TAG, "Capture finished frames=" + frames);
                main.post(() -> captureFinished(this, result, message));
            }
        }
    }

    private static final class Clip {
        final short[] samples;
        final int count;
        final int rate;

        Clip(short[] samples, int count, int rate) {
            this.samples = samples;
            this.count = count;
            this.rate = rate;
        }

        double seconds() {
            return count / (double) rate;
        }
    }
}
