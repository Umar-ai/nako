package com.umar.nako.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Verifies that {@link WavFileWriter} produces a valid 16 kHz, 16-bit PCM, mono RIFF/WAVE file
 * and patches sizes accurately on close and reopen.
 */
public class WavFileWriterTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void writesValid16kMonoPcm16WavHeaderAndData() throws Exception {
        File dir = tempFolder.newFolder("cache");
        WavFileWriter writer = new WavFileWriter(dir, "test_session");
        writer.open();

        byte[] chunk1 = new byte[1280]; // 40 ms @ 16 kHz PCM16 mono
        byte[] chunk2 = new byte[640];  // 20 ms @ 16 kHz PCM16 mono
        for (int i = 0; i < chunk1.length; i++) {
            chunk1[i] = (byte) (i & 0x7F);
        }
        writer.writePcmChunk(chunk1, chunk1.length);
        writer.writePcmChunk(chunk2, chunk2.length);
        writer.close();

        File wav = writer.getOutputFile();
        assertTrue(wav.exists());
        int expectedPcmBytes = chunk1.length + chunk2.length;
        assertEquals(44 + expectedPcmBytes, wav.length());

        byte[] allBytes = Files.readAllBytes(wav.toPath());
        assertEquals("RIFF", new String(allBytes, 0, 4, StandardCharsets.US_ASCII));
        assertEquals("WAVE", new String(allBytes, 8, 4, StandardCharsets.US_ASCII));
        assertEquals("fmt ", new String(allBytes, 12, 4, StandardCharsets.US_ASCII));
        assertEquals("data", new String(allBytes, 36, 4, StandardCharsets.US_ASCII));

        ByteBuffer buf = ByteBuffer.wrap(allBytes).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(36 + expectedPcmBytes, buf.getInt(4));   // ChunkSize
        assertEquals(16, buf.getInt(16));                     // Subchunk1Size
        assertEquals(1, buf.getShort(20));                    // PCM format = 1
        assertEquals(1, buf.getShort(22));                    // Mono = 1
        assertEquals(16_000, buf.getInt(24));                 // 16 kHz
        assertEquals(32_000, buf.getInt(28));                 // ByteRate = 16000 * 1 * 2
        assertEquals(2, buf.getShort(32));                    // BlockAlign = 2
        assertEquals(16, buf.getShort(34));                   // 16-bit
        assertEquals(expectedPcmBytes, buf.getInt(40));       // Subchunk2Size

        // Reopen for append (simulating Retry after transient disconnect)
        WavFileWriter reopened = new WavFileWriter(dir, "test_session");
        reopened.open();
        reopened.writePcmChunk(chunk2, chunk2.length);
        reopened.close();

        int totalAfterReopen = expectedPcmBytes + chunk2.length;
        assertEquals(44 + totalAfterReopen, wav.length());
        ByteBuffer buf2 = ByteBuffer.wrap(Files.readAllBytes(wav.toPath())).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(totalAfterReopen, buf2.getInt(40));
    }
}
