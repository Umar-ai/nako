package com.umar.nako.voice;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Streams raw 16 kHz, 16-bit PCM, mono little-endian microphone chunks into a standard RIFF/WAVE
 * file in the app's cache directory (named by session id).
 *
 * <p>Writes a 44-byte WAV header up front and seeks back to patch the RIFF chunk size and data
 * subchunk size when {@link #close()} or {@link #flush()} is called. If reopened for the same
 * session (for example after a Retry reconnect), appends seamlessly to existing PCM data.
 */
public class WavFileWriter {

    private static final String TAG = "WavFileWriter";
    private static final int WAV_HEADER_BYTES = 44;
    private static final int WRITE_BUFFER_CAPACITY = 16 * 1024;

    @NonNull
    private final File outputFile;
    private final int sampleRateHz;
    private final int channels;
    private final int bitsPerSample;

    private final byte[] stagingBuffer = new byte[WRITE_BUFFER_CAPACITY];
    private int stagingCount = 0;

    @Nullable
    private RandomAccessFile raf;
    private long dataBytesWritten = 0L;
    private boolean open = false;

    public WavFileWriter(@NonNull File cacheDir, @NonNull String sessionId) {
        this(
                new File(cacheDir, sessionId + ".wav"),
                AudioCaptureEngine.SAMPLE_RATE_HZ,
                AudioCaptureEngine.CHANNELS,
                AudioCaptureEngine.BITS_PER_SAMPLE
        );
    }

    public WavFileWriter(@NonNull File outputFile, int sampleRateHz, int channels, int bitsPerSample) {
        this.outputFile = outputFile;
        this.sampleRateHz = sampleRateHz;
        this.channels = channels;
        this.bitsPerSample = bitsPerSample;
    }

    /**
     * Opens (or reopens to append) the WAV file for writing.
     */
    public synchronized void open() throws IOException {
        if (open) {
            return;
        }
        File parent = outputFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            Log.w(TAG, "Could not create parent dir: " + parent);
        }
        raf = new RandomAccessFile(outputFile, "rw");
        long existingLen = raf.length();
        if (existingLen >= WAV_HEADER_BYTES) {
            // Resume appending to an existing session WAV after a transient reconnect.
            dataBytesWritten = existingLen - WAV_HEADER_BYTES;
            raf.seek(existingLen);
        } else {
            raf.setLength(0L);
            dataBytesWritten = 0L;
            raf.write(buildWavHeader(0L));
        }
        stagingCount = 0;
        open = true;
    }

    /**
     * Appends raw PCM16 little-endian bytes to the WAV file.
     */
    public synchronized void writePcmChunk(@NonNull byte[] pcmData, int length) {
        if (!open || raf == null || length <= 0) {
            return;
        }
        try {
            int offset = 0;
            while (offset < length) {
                int space = WRITE_BUFFER_CAPACITY - stagingCount;
                int toCopy = Math.min(space, length - offset);
                System.arraycopy(pcmData, offset, stagingBuffer, stagingCount, toCopy);
                stagingCount += toCopy;
                offset += toCopy;
                if (stagingCount == WRITE_BUFFER_CAPACITY) {
                    flushStagingLocked();
                }
            }
        } catch (IOException e) {
            Log.e(TAG, "Failed writing PCM data to WAV", e);
        }
    }

    private void flushStagingLocked() throws IOException {
        if (raf != null && stagingCount > 0) {
            raf.write(stagingBuffer, 0, stagingCount);
            dataBytesWritten += stagingCount;
            stagingCount = 0;
        }
    }

    private void patchHeaderLocked() throws IOException {
        if (raf == null) {
            return;
        }
        long endPos = raf.getFilePointer();
        // Clamp to unsigned 32-bit max for standard RIFF header fields.
        int clampedDataSize = (int) Math.min(dataBytesWritten, 0x7FFF_FF00L);
        int riffChunkSize = 36 + clampedDataSize;

        ByteBuffer le = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);

        raf.seek(4L);
        le.putInt(0, riffChunkSize);
        raf.write(le.array(), 0, 4);

        raf.seek(40L);
        le.putInt(0, clampedDataSize);
        raf.write(le.array(), 0, 4);

        raf.seek(endPos);
    }

    /**
     * Flushes buffered PCM bytes and updates the WAV header without closing the file,
     * keeping the file valid on disk even during a temporary pause.
     */
    public synchronized void flush() {
        if (!open || raf == null) {
            return;
        }
        try {
            flushStagingLocked();
            patchHeaderLocked();
        } catch (IOException e) {
            Log.w(TAG, "Failed flushing WAV file", e);
        }
    }

    /**
     * Flushes any pending audio, patches the final 44-byte RIFF/WAVE header, and closes the file.
     */
    public synchronized void close() {
        if (!open) {
            return;
        }
        open = false;
        try {
            if (raf != null) {
                flushStagingLocked();
                patchHeaderLocked();
                raf.close();
            }
        } catch (IOException e) {
            Log.e(TAG, "Failed closing WAV file", e);
        } finally {
            raf = null;
        }
    }

    @NonNull
    public File getOutputFile() {
        return outputFile;
    }

    public synchronized long getDataBytesWritten() {
        return dataBytesWritten + stagingCount;
    }

    @NonNull
    private byte[] buildWavHeader(long pcmDataBytes) {
        int byteRate = sampleRateHz * channels * (bitsPerSample / 8);
        short blockAlign = (short) (channels * (bitsPerSample / 8));
        int dataSize = (int) Math.min(pcmDataBytes, 0x7FFF_FF00L);
        int chunkSize = 36 + dataSize;

        ByteBuffer header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        // "RIFF" chunk descriptor
        header.put((byte) 'R').put((byte) 'I').put((byte) 'F').put((byte) 'F');
        header.putInt(chunkSize);
        header.put((byte) 'W').put((byte) 'A').put((byte) 'V').put((byte) 'E');
        // "fmt " sub-chunk (16 bytes for PCM)
        header.put((byte) 'f').put((byte) 'm').put((byte) 't').put((byte) ' ');
        header.putInt(16);                      // Subchunk1Size for PCM
        header.putShort((short) 1);             // AudioFormat = 1 (Linear PCM)
        header.putShort((short) channels);      // NumChannels = 1 (mono)
        header.putInt(sampleRateHz);            // SampleRate = 16000
        header.putInt(byteRate);                // ByteRate = 32000
        header.putShort(blockAlign);            // BlockAlign = 2
        header.putShort((short) bitsPerSample); // BitsPerSample = 16
        // "data" sub-chunk
        header.put((byte) 'd').put((byte) 'a').put((byte) 't').put((byte) 'a');
        header.putInt(dataSize);
        return header.array();
    }
}
