package com.vrec.app.shell;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;

public final class RecordingTransferTest {
    public static void main(String[] args) throws Exception {
        byte[] payload = new byte[] {1, 2, 3};
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RecordingTransfer.write(out, RecordingTransfer.AUDIO, payload.length, new ByteArrayInputStream(payload));
        DataInputStream framed = new DataInputStream(new ByteArrayInputStream(out.toByteArray()));
        if (framed.readInt() != RecordingTransfer.AUDIO || framed.readLong() != payload.length) {
            throw new AssertionError("Wrong transfer preamble");
        }
        if (!Arrays.equals(framed.readNBytes(payload.length), payload)
                || !Arrays.equals(framed.readNBytes(32), MessageDigest.getInstance("SHA-256").digest(payload))
                || framed.read() != -1) {
            throw new AssertionError("Missing or incorrect completion digest");
        }
        for (long incorrect : new long[] {2, 4}) {
            out.reset();
            try {
                RecordingTransfer.write(out, RecordingTransfer.AUDIO, incorrect, new ByteArrayInputStream(payload));
                throw new AssertionError("Wrong length accepted");
            } catch (IOException expected) {
                if (out.size() >= 12 + incorrect + 32) throw new AssertionError("Invalid transfer marked complete");
            }
        }
        out.reset();
        RecordingTransfer.write(out, RecordingTransfer.LIST, 0, new ByteArrayInputStream(new byte[0]));
        if (out.size() != 12 + 32) throw new AssertionError("Empty verified list lacks completion");
        System.out.println("RecordingTransfer: good, empty, shrunk, and grown fixtures passed");
    }
}
