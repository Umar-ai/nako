package com.umar.nako.voice;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Process;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.umar.nako.util.LiveDebugLogger;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Android {@link AudioRecord} implementation capturing 16 kHz, 16-bit PCM, mono, little-endian audio.
 *
 * <p>Uses {@link MediaRecorder.AudioSource#VOICE_COMMUNICATION} and attaches platform
 * {@link AcousticEchoCanceler} and {@link NoiseSuppressor} when available so the AI's own voice
 * from the device speaker does not feed back into the microphone and trigger false interruptions.
 */
public class AndroidAudioCaptureEngine implements AudioCaptureEngine {

    private static final String TAG = "AndroidAudioCapture";

    /** 40 ms per chunk at 16 kHz mono 16-bit PCM (640 samples * 2 bytes = 1,280 bytes). */
    private static final int CHUNK_SIZE_BYTES = 1280;

    private final AtomicBoolean capturing = new AtomicBoolean(false);

    @Nullable
    private AudioRecord audioRecord;
    @Nullable
    private AcousticEchoCanceler echoCanceler;
    @Nullable
    private NoiseSuppressor noiseSuppressor;
    @Nullable
    private Thread captureThread;

    @Override
    @SuppressLint("MissingPermission")
    public synchronized void start(@NonNull Listener listener) {
        if (capturing.get()) {
            return;
        }

        int minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
        );
        if (minBuffer <= 0) {
            LiveDebugLogger.e("AudioRecord.getMinBufferSize invalid: " + minBuffer, null);
            listener.onCaptureError("Microphone does not support 16 kHz PCM capture on this device.");
            return;
        }

        int bufferSizeBytes = Math.max(minBuffer * 2, CHUNK_SIZE_BYTES * 2);
        int chosenSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION;
        AudioRecord record = createAudioRecord(chosenSource, bufferSizeBytes);
        if (record == null) {
            // Fallback to standard MIC source if VOICE_COMMUNICATION is unsupported on an emulator/device.
            chosenSource = MediaRecorder.AudioSource.MIC;
            record = createAudioRecord(chosenSource, bufferSizeBytes);
        }
        if (record == null) {
            LiveDebugLogger.e("AudioRecord failed to initialize for both VOICE_COMMUNICATION and MIC", null);
            listener.onCaptureError("Unable to initialize the microphone. Another app may be using it.");
            return;
        }

        this.audioRecord = record;
        attachAudioEffects(record.getAudioSessionId());

        try {
            record.startRecording();
        } catch (IllegalStateException e) {
            Log.e(TAG, "Failed to start AudioRecord", e);
            LiveDebugLogger.e("AudioRecord.startRecording() threw IllegalStateException", e);
            releaseResourcesLocked();
            listener.onCaptureError("Could not start microphone recording.");
            return;
        }

        if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            LiveDebugLogger.e("AudioRecord not in RECORDSTATE_RECORDING: state="
                    + record.getRecordingState(), null);
            releaseResourcesLocked();
            listener.onCaptureError("Microphone is currently unavailable.");
            return;
        }

        LiveDebugLogger.d("Mic capture started: sampleRate=" + SAMPLE_RATE_HZ
                + "Hz, encoding=PCM_16BIT_LE, channels=MONO(1), chunkBytes=" + CHUNK_SIZE_BYTES
                + ", bufferBytes=" + bufferSizeBytes
                + ", source=" + (chosenSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION
                ? "VOICE_COMMUNICATION" : "MIC")
                + ", aecEnabled=" + (echoCanceler != null && echoCanceler.getEnabled())
                + ", nsEnabled=" + (noiseSuppressor != null && noiseSuppressor.getEnabled()));

        capturing.set(true);
        final AudioRecord activeRecord = record;
        captureThread = new Thread(() -> runCaptureLoop(activeRecord, listener), "nako-mic-capture");
        captureThread.start();
    }

    @Nullable
    @SuppressLint("MissingPermission")
    private AudioRecord createAudioRecord(int audioSource, int bufferSizeBytes) {
        try {
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build();
            AudioRecord record = new AudioRecord.Builder()
                    .setAudioSource(audioSource)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSizeBytes)
                    .build();
            if (record.getState() == AudioRecord.STATE_INITIALIZED) {
                return record;
            }
            record.release();
        } catch (Exception e) {
            Log.w(TAG, "AudioRecord init failed for source=" + audioSource, e);
        }
        return null;
    }

    private void attachAudioEffects(int audioSessionId) {
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(audioSessionId);
                if (echoCanceler != null) {
                    echoCanceler.setEnabled(true);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "AcousticEchoCanceler unavailable", e);
        }

        try {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId);
                if (noiseSuppressor != null) {
                    noiseSuppressor.setEnabled(true);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "NoiseSuppressor unavailable", e);
        }
    }

    private void runCaptureLoop(@NonNull AudioRecord record, @NonNull Listener listener) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        byte[] buffer = new byte[CHUNK_SIZE_BYTES];

        while (capturing.get()) {
            int bytesRead = record.read(buffer, 0, buffer.length);
            if (bytesRead > 0) {
                // Ensure even byte count (2 bytes per 16-bit little-endian sample).
                int validBytes = bytesRead & ~1;
                if (validBytes <= 0) {
                    continue;
                }
                byte[] chunkCopy = Arrays.copyOf(buffer, validBytes);
                listener.onAudioChunk(chunkCopy, validBytes);
                listener.onAudioLevel(computeNormalizedRms(chunkCopy, validBytes));
            } else if (bytesRead == AudioRecord.ERROR_INVALID_OPERATION
                    || bytesRead == AudioRecord.ERROR_BAD_VALUE
                    || bytesRead == AudioRecord.ERROR_DEAD_OBJECT
                    || bytesRead == AudioRecord.ERROR) {
                LiveDebugLogger.e("AudioRecord.read returned error code=" + bytesRead, null);
                if (capturing.compareAndSet(true, false)) {
                    listener.onCaptureError("Microphone stream stopped unexpectedly.");
                }
                break;
            }
        }
    }

    private static float computeNormalizedRms(@NonNull byte[] pcm16Le, int length) {
        int sampleCount = length / 2;
        if (sampleCount == 0) {
            return 0f;
        }
        double sumSquares = 0.0;
        for (int i = 0; i < length - 1; i += 2) {
            short sample = (short) ((pcm16Le[i] & 0xFF) | (pcm16Le[i + 1] << 8));
            double normalized = sample / 32768.0;
            sumSquares += normalized * normalized;
        }
        double rms = Math.sqrt(sumSquares / sampleCount);
        // Typical conversational speech RMS is ~0.03..0.25; scale smoothly into [0..1].
        return (float) Math.min(1.0, rms * 5.0);
    }

    @Override
    public void stop() {
        boolean wasCapturing = capturing.getAndSet(false);
        Thread threadToJoin;
        synchronized (this) {
            threadToJoin = captureThread;
            captureThread = null;
        }
        if (threadToJoin != null && threadToJoin != Thread.currentThread()) {
            try {
                threadToJoin.join(300L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (this) {
            releaseResourcesLocked();
        }
        if (wasCapturing) {
            LiveDebugLogger.d("Mic capture stopped and AudioRecord released");
        }
    }

    private void releaseResourcesLocked() {
        if (echoCanceler != null) {
            try {
                echoCanceler.release();
            } catch (Exception ignored) {
            }
            echoCanceler = null;
        }
        if (noiseSuppressor != null) {
            try {
                noiseSuppressor.release();
            } catch (Exception ignored) {
            }
            noiseSuppressor = null;
        }
        if (audioRecord != null) {
            try {
                if (audioRecord.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop();
                }
            } catch (Exception ignored) {
            }
            try {
                audioRecord.release();
            } catch (Exception ignored) {
            }
            audioRecord = null;
        }
    }

    @Override
    public boolean isCapturing() {
        return capturing.get();
    }
}
