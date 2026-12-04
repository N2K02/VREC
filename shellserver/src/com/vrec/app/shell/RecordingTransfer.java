package com.vrec.app.shell;

import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Authenticated commands f/l add a length and completion digest around their payload. */
final class RecordingTransfer {
    static final int AUDIO = 0x56524131; // VRA1
    static final int LIST = 0x56524c31; // VRL1

    static void write(OutputStream stream, int magic, long length, InputStream input) throws IOException {
        DataOutputStream out = new DataOutputStream(stream);
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException(impossible);
        }
        out.writeInt(magic);
        out.writeLong(length);
        byte[] buffer = new byte[64 * 1024];
        long left = length;
        while (left > 0) {
            int count = input.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (count <= 0) throw new EOFException("Recording changed during transfer");
            out.write(buffer, 0, count);
            digest.update(buffer, 0, count);
            left -= count;
        }
        if (input.read() != -1) throw new IOException("Recording grew during transfer");
        out.write(digest.digest());
        out.flush();
    }

    private RecordingTransfer() {}
}
