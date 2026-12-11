package com.umar.nako.voice;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.umar.nako.util.LiveDebugLogger;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@link AudioTrack}-backed streaming player for Gemini Live's 24 kHz, 16-bit PCM, mono responses.
 *
 * <p>Features:
 * <ul>
 *     <li>Uses {@link AudioAttributes#USAGE_VOICE_COMMUNICATION} so Android's hardware
 *     {@code AcousticEchoCanceler} properly receives the far-end reference and prevents the AI's
 *     speaker output from feeding back into the microphone.</li>
 *     <li>Pre-buffers a short initial jitter cushion (up to 160 ms within a 100 ms deadline) and
 *     packs incoming chunks into continuous 20 ms slices (960 bytes) to prevent clicks/stutter.</li>
 *     <li>Writes outside {@code trackLock} so {@link #stopAndFlush()} can pause and flush the
 *     native AudioTrack immediately on barge-in interruption.</li>
 * </ul>
 */
public class AndroidAudioPlaybackEngine implements AudioPlaybackEngine {

    private static final String TAG = "AndroidAudioPlayback";

    /** 20 ms slice at 24 kHz mono 16-bit PCM (480 frames * 2 bytes = 960 bytes). */
    private static final int WRITE_SLICE_BYTES = 960;

    /** Minimum hardware track buffer (~800 ms at 24 kHz mono PCM16) to absorb network jitter. */
    private static final int MIN_TRACK_BUFFER_BYTES = 38_400;

    /** Pre-buffer target (160 ms) before starting playback from idle, bounded by 100 ms wait. */
    private static final int PREBUFFER_TARGET_BYTES = 7_680;
    private static final long PREBUFFER_MAX_WAIT_MS = 100L;

    /** Grace period to absorb gaps between chunks before declaring the turn finished. */
    private static final long CHUNK_GAP_GRACE_MS = 450L;

    /** Bounded wait for hardware AudioTrack buffer to finish draining at the end of a turn. */
    private static final long DRAIN_MAX_WAIT_MS = 1_200L;

    private final ConcurrentLinkedQueue<byte[]> chunkQueue = new ConcurrentLinkedQueue<>();
    private final Object queueSignalLock = new Object();
    private final Object trackLock = new Object();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean speaking = new AtomicBoolean(false);
    private final AtomicBoolean serverTurnCompleted = new AtomicBoolean(false);
    private final AtomicInteger flushEpoch = new AtomicInteger(0);

    private final AtomicLong queuedBytesInQueue = new AtomicLong(0L);
    private final AtomicLong turnQueuedBytes = new AtomicLong(0L);
    private final AtomicLong turnWrittenBytes = new AtomicLong(0L);
    private volatile long turnStartHeadFrames = 0L;

    @Nullable
    private AudioTrack audioTrack;
    @Nullable
    private Thread playbackThread;
    @Nullable
    private Listener listener;

    @Override
    public synchronized void start(@NonNull Listener listener) {
        if (running.get()) {
            return;
        }
        this.listener = listener;

        int minBuffer = AudioTrack.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
        );
        if (minBuffer <= 0) {
            listener.onPlaybackError("Audio output does not support 24 kHz PCM playback.");
            return;
        }

        int bufferBytes = Math.max(minBuffer * 4, MIN_TRACK_BUFFER_BYTES);
        try {
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE_HZ)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build())
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();

            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                track.release();
                listener.onPlaybackError("Failed to initialize audio speaker track.");
                return;
            }
            this.audioTrack = track;
            LiveDebugLogger.d("AudioTrack initialized: rate=" + SAMPLE_RATE_HZ
                    + "Hz, usage=VOICE_COMMUNICATION, bufferBytes=" + bufferBytes
                    + " (minBuffer=" + minBuffer + ")");
        } catch (Exception e) {
            Log.e(TAG, "AudioTrack init failed", e);
            listener.onPlaybackError("Unable to open audio output.");
            return;
        }

        clearQueue();
        serverTurnCompleted.set(false);
        resetTurnCounters();
        running.set(true);
        playbackThread = new Thread(this::runPlaybackLoop, "nako-ai-playback");
        playbackThread.start();
    }

    @Override
    public void enqueuePcmChunk(@NonNull byte[] pcm16Data) {
        if (!running.get() || pcm16Data.length == 0) {
            return;
        }
        serverTurnCompleted.set(false);
        turnQueuedBytes.addAndGet(pcm16Data.length);
        queuedBytesInQueue.addAndGet(pcm16Data.length);
        chunkQueue.offer(pcm16Data);
        synchronized (queueSignalLock) {
            queueSignalLock.notifyAll();
        }
    }

    @Override
    public void onServerTurnComplete() {
        serverTurnCompleted.set(true);
        synchronized (queueSignalLock) {
            queueSignalLock.notifyAll();
        }
    }

    @Override
    public void stopAndFlush() {
        // Bump epoch first so any slice loop / pre-buffer wait aborts immediately.
        flushEpoch.incrementAndGet();
        serverTurnCompleted.set(false);
        clearQueue();

        synchronized (trackLock) {
            if (audioTrack != null && audioTrack.getState() == AudioTrack.STATE_INITIALIZED) {
                try {
                    if (audioTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        audioTrack.pause();
                    }
                    audioTrack.flush();
                    turnStartHeadFrames = getUnsignedHeadFramesLocked(audioTrack);
                } catch (IllegalStateException e) {
                    Log.w(TAG, "AudioTrack pause/flush ignored", e);
                }
            }
        }
        synchronized (queueSignalLock) {
            queueSignalLock.notifyAll();
        }
        updateSpeakingState(false);
    }

    @Override
    public void resetTurnCounters() {
        turnQueuedBytes.set(0L);
        turnWrittenBytes.set(0L);
        synchronized (trackLock) {
            if (audioTrack != null && audioTrack.getState() == AudioTrack.STATE_INITIALIZED) {
                turnStartHeadFrames = getUnsignedHeadFramesLocked(audioTrack);
            } else {
                turnStartHeadFrames = 0L;
            }
        }
    }

    @Override
    public long getTurnQueuedBytes() {
        return turnQueuedBytes.get();
    }

    @Override
    public long getTurnPlayedBytes() {
        synchronized (trackLock) {
            if (audioTrack != null && audioTrack.getState() == AudioTrack.STATE_INITIALIZED) {
                long headDeltaFrames = Math.max(0L, getUnsignedHeadFramesLocked(audioTrack) - turnStartHeadFrames);
                long headBytes = headDeltaFrames * BYTES_PER_SAMPLE;
                long written = turnWrittenBytes.get();
                if (headBytes > 0L && headBytes <= written) {
                    return headBytes;
                }
            }
        }
        return turnWrittenBytes.get();
    }

    @Override
    public boolean isSpeaking() {
        return speaking.get();
    }

    private void runPlaybackLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);

        final byte[] sliceBuf = new byte[WRITE_SLICE_BYTES];
        byte[] currentChunk = null;
        int currentOffset = 0;
        boolean hasCarryByte = false;
        byte carryByte = 0;

        boolean trackPlaying = false;
        int activeEpoch = flushEpoch.get();
        long lastWriteElapsedMs = 0L;
        long burstWrittenFrames = 0L;
        long burstStartHeadFrames = 0L;

        while (running.get()) {
            // Reset local stream state whenever stopAndFlush() incremented flushEpoch.
            int currentEpoch = flushEpoch.get();
            if (currentEpoch != activeEpoch) {
                currentChunk = null;
                currentOffset = 0;
                hasCarryByte = false;
                trackPlaying = false;
                burstWrittenFrames = 0L;
                activeEpoch = currentEpoch;
            }

            // 1. Wait for next data if we currently have none.
            if (currentChunk == null || currentOffset >= currentChunk.length) {
                currentChunk = pollChunkFast();
                currentOffset = 0;

                if (currentChunk == null) {
                    if (!trackPlaying) {
                        waitForQueueSignal(100L);
                        continue;
                    }

                    // Track is playing, queue is empty: check if we should keep waiting for the next
                    // burst or drain cleanly and stop.
                    long gapMs = SystemClock.elapsedRealtime() - lastWriteElapsedMs;
                    if (!serverTurnCompleted.get() && gapMs < CHUNK_GAP_GRACE_MS) {
                        waitForQueueSignal(25L);
                        continue;
                    }

                    // Wait for buffered AudioTrack frames to finish playing out cleanly (unless interrupted).
                    waitForTrackDrain(activeEpoch, burstStartHeadFrames, burstWrittenFrames);

                    if (flushEpoch.get() == activeEpoch && chunkQueue.isEmpty()) {
                        pauseAndFlushTrackQuietly();
                        trackPlaying = false;
                        burstWrittenFrames = 0L;
                        hasCarryByte = false;
                        updateSpeakingState(false);
                    }
                    continue;
                }

                // First audio after silence: run a brief jitter pre-buffer before calling track.play().
                if (!trackPlaying) {
                    activeEpoch = flushEpoch.get();
                    updateSpeakingState(true);
                    int initialChunkRemaining = currentChunk.length - currentOffset;
                    waitForInitialPrebuffer(activeEpoch, initialChunkRemaining);
                    if (!running.get() || flushEpoch.get() != activeEpoch) {
                        currentChunk = null;
                        hasCarryByte = false;
                        continue;
                    }
                }
            }

            // 2. Pack up to WRITE_SLICE_BYTES from currentChunk + queued chunks for seamless writes.
            int sliceLen = 0;
            if (hasCarryByte) {
                sliceBuf[sliceLen++] = carryByte;
                hasCarryByte = false;
            }

            while (sliceLen < WRITE_SLICE_BYTES) {
                if (currentChunk == null || currentOffset >= currentChunk.length) {
                    currentChunk = pollChunkFast();
                    currentOffset = 0;
                    if (currentChunk == null) {
                        break;
                    }
                }
                int available = currentChunk.length - currentOffset;
                int toCopy = Math.min(WRITE_SLICE_BYTES - sliceLen, available);
                System.arraycopy(currentChunk, currentOffset, sliceBuf, sliceLen, toCopy);
                sliceLen += toCopy;
                currentOffset += toCopy;
                if (currentOffset >= currentChunk.length) {
                    currentChunk = null;
                    currentOffset = 0;
                }
            }

            // Keep PCM16 frame alignment (even byte count).
            if ((sliceLen & 1) != 0) {
                carryByte = sliceBuf[sliceLen - 1];
                hasCarryByte = true;
                sliceLen--;
            }

            if (sliceLen <= 0) {
                continue;
            }

            // 3. Ensure AudioTrack is started before writing outside trackLock.
            AudioTrack trackToWrite;
            synchronized (trackLock) {
                if (audioTrack == null || audioTrack.getState() != AudioTrack.STATE_INITIALIZED
                        || flushEpoch.get() != activeEpoch) {
                    currentChunk = null;
                    currentOffset = 0;
                    hasCarryByte = false;
                    trackPlaying = false;
                    continue;
                }
                if (!trackPlaying || audioTrack.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                    if (!trackPlaying) {
                        burstStartHeadFrames = getUnsignedHeadFramesLocked(audioTrack);
                        burstWrittenFrames = 0L;
                        turnStartHeadFrames = burstStartHeadFrames
                                - (turnWrittenBytes.get() / BYTES_PER_SAMPLE);
                    }
                    audioTrack.play();
                    trackPlaying = true;
                }
                trackToWrite = audioTrack;
            }

            // 4. Write outside trackLock so stopAndFlush() can interrupt immediately.
            int writtenOffset = 0;
            while (writtenOffset < sliceLen && running.get() && flushEpoch.get() == activeEpoch) {
                int written;
                try {
                    written = trackToWrite.write(
                            sliceBuf,
                            writtenOffset,
                            sliceLen - writtenOffset,
                            AudioTrack.WRITE_BLOCKING
                    );
                } catch (IllegalStateException ise) {
                    written = AudioTrack.ERROR_INVALID_OPERATION;
                }

                if (written > 0) {
                    writtenOffset += written;
                    turnWrittenBytes.addAndGet(written);
                    burstWrittenFrames += written / BYTES_PER_SAMPLE;
                    lastWriteElapsedMs = SystemClock.elapsedRealtime();
                } else if (written == 0) {
                    break;
                } else {
                    if (flushEpoch.get() != activeEpoch || !running.get()) {
                        // Interrupted / released mid-write: exit slice cleanly.
                        break;
                    }
                    Log.e(TAG, "AudioTrack write error: " + written);
                    Listener l = this.listener;
                    if (l != null && running.get()) {
                        l.onPlaybackError("Speaker playback error occurred.");
                    }
                    break;
                }
            }
        }

        updateSpeakingState(false);
    }

    private void waitForInitialPrebuffer(int epoch, int alreadyPulledBytes) {
        long deadlineMs = SystemClock.elapsedRealtime() + PREBUFFER_MAX_WAIT_MS;
        while (running.get() && flushEpoch.get() == epoch && !serverTurnCompleted.get()) {
            long totalBuffered = alreadyPulledBytes + queuedBytesInQueue.get();
            if (totalBuffered >= PREBUFFER_TARGET_BYTES) {
                break;
            }
            long remainingMs = deadlineMs - SystemClock.elapsedRealtime();
            if (remainingMs <= 0L) {
                break;
            }
            waitForQueueSignal(Math.min(remainingMs, 20L));
        }
    }

    private void waitForTrackDrain(int epoch, long burstStartHeadFrames, long burstWrittenFrames) {
        if (burstWrittenFrames <= 0L) {
            return;
        }
        long deadlineMs = SystemClock.elapsedRealtime() + DRAIN_MAX_WAIT_MS;
        long lastHead = -1L;
        long lastProgressMs = SystemClock.elapsedRealtime();

        while (running.get() && flushEpoch.get() == epoch && chunkQueue.isEmpty()) {
            long playedFrames;
            synchronized (trackLock) {
                if (audioTrack == null || audioTrack.getState() != AudioTrack.STATE_INITIALIZED) {
                    break;
                }
                playedFrames = Math.max(0L, getUnsignedHeadFramesLocked(audioTrack) - burstStartHeadFrames);
            }

            if (playedFrames >= burstWrittenFrames) {
                break;
            }

            long now = SystemClock.elapsedRealtime();
            if (playedFrames != lastHead) {
                lastHead = playedFrames;
                lastProgressMs = now;
            } else if (now - lastProgressMs >= 120L) {
                // Hardware playback head stalled after reaching end of writable buffer.
                break;
            }

            long remainingMs = deadlineMs - now;
            if (remainingMs <= 0L) {
                break;
            }
            waitForQueueSignal(Math.min(25L, remainingMs));
        }
    }

    private void pauseAndFlushTrackQuietly() {
        synchronized (trackLock) {
            if (audioTrack != null && audioTrack.getState() == AudioTrack.STATE_INITIALIZED) {
                try {
                    if (LiveDebugLogger.isEnabled()) {
                        LiveDebugLogger.d("AI audio turn drained: underruns="
                                + audioTrack.getUnderrunCount()
                                + ", writtenBytes=" + turnWrittenBytes.get());
                    }
                    if (audioTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        audioTrack.pause();
                    }
                    audioTrack.flush();
                    turnStartHeadFrames = getUnsignedHeadFramesLocked(audioTrack);
                } catch (IllegalStateException ignored) {
                }
            }
        }
    }

    @Nullable
    private byte[] pollChunkFast() {
        byte[] next = chunkQueue.poll();
        if (next != null) {
            queuedBytesInQueue.addAndGet(-next.length);
        }
        return next;
    }

    private void clearQueue() {
        chunkQueue.clear();
        queuedBytesInQueue.set(0L);
    }

    private void waitForQueueSignal(long timeoutMs) {
        if (timeoutMs <= 0L) {
            return;
        }
        synchronized (queueSignalLock) {
            if (!chunkQueue.isEmpty() || !running.get()) {
                return;
            }
            try {
                queueSignalLock.wait(timeoutMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static long getUnsignedHeadFramesLocked(@NonNull AudioTrack track) {
        return track.getPlaybackHeadPosition() & 0xFFFF_FFFFL;
    }

    private void updateSpeakingState(boolean nowSpeaking) {
        if (speaking.getAndSet(nowSpeaking) != nowSpeaking) {
            Listener l = this.listener;
            if (l != null) {
                l.onSpeakingStateChanged(nowSpeaking);
            }
        }
    }

    @Override
    public void release() {
        running.set(false);
        flushEpoch.incrementAndGet();
        clearQueue();
        synchronized (queueSignalLock) {
            queueSignalLock.notifyAll();
        }

        Thread threadToJoin;
        synchronized (this) {
            threadToJoin = playbackThread;
            playbackThread = null;
        }
        if (threadToJoin != null && threadToJoin != Thread.currentThread()) {
            threadToJoin.interrupt();
            try {
                threadToJoin.join(400L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        synchronized (trackLock) {
            if (audioTrack != null) {
                try {
                    if (audioTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        audioTrack.stop();
                    }
                } catch (Exception ignored) {
                }
                try {
                    audioTrack.release();
                } catch (Exception ignored) {
                }
                audioTrack = null;
            }
        }
        updateSpeakingState(false);
        this.listener = null;
    }
}
