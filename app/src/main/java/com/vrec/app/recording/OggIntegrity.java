package com.vrec.app.recording;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Dependency-free fallback for app-generated Opus Ogg files. Matches the
 * Rust streaming verifier, including Android muxers that omit the EOS bit.
 * The expected number of packets (two headers plus audio) detects clean
 * page-boundary truncation that CRC alone cannot detect.
 */
public final class OggIntegrity {
    private static final int HEADER = 27;
    private static final int MAX_PAGE = HEADER + 255 + 255 * 255;
    private static final int[] CRC = new int[256];
    private static final byte[] HEAD = "OpusHead".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] TAGS = "OpusTags".getBytes(StandardCharsets.US_ASCII);
    static {
        for (int i = 0; i < CRC.length; i++) {
            int remainder = i << 24;
            for (int bit = 0; bit < 8; bit++) {
                remainder = (remainder << 1) ^ (remainder < 0 ? 0x04c11db7 : 0);
            }
            CRC[i] = remainder;
        }
    }
    private OggIntegrity() {}

    public static boolean validate(InputStream stream, long expectedAudio) throws IOException {
        if (expectedAudio <= 0 || expectedAudio > Long.MAX_VALUE - 2) return false;
        long expected = expectedAudio + 2;
        DataInputStream in = new DataInputStream(stream);
        byte[] page = new byte[MAX_PAGE];
        boolean seen = false, continued = false, eos = false;
        int sequence = 0, serial = 0;
        long packets = 0;
        try {
            while (true) {
                int first = in.read();
                if (first == -1) return seen && !continued && packets == expected;
                if (eos) return false;
                page[0] = (byte) first;
                in.readFully(page, 1, HEADER - 1);
                int flags = page[5] & 255;
                if (page[0] != 'O' || page[1] != 'g' || page[2] != 'g' || page[3] != 'S'
                        || page[4] != 0 || (flags & ~7) != 0 || ((flags & 1) != 0) != continued
                        || little(page, 18) != sequence) return false;
                int currentSerial = little(page, 14);
                if (!seen) {
                    if ((flags & 2) == 0) return false;
                    seen = true;
                    serial = currentSerial;
                } else if (serial != currentSerial || (flags & 2) != 0) return false;
                int lacingEnd = HEADER + (page[26] & 255);
                in.readFully(page, HEADER, lacingEnd - HEADER);
                int end = lacingEnd;
                for (int i = HEADER; i < lacingEnd; i++) end += page[i] & 255;
                in.readFully(page, lacingEnd, end - lacingEnd);
                int check = 0;
                for (int i = 0; i < end; i++) {
                    int b = i >= 22 && i < 26 ? 0 : page[i] & 255;
                    check = (check << 8) ^ CRC[(check >>> 24) ^ b];
                }
                if (check != little(page, 22)) return false;
                int pos = lacingEnd;
                for (int i = HEADER; i < lacingEnd; i++) {
                    int len = page[i] & 255;
                    if (!continued && len == 0) return false;
                    if (!continued && packets < 2) {
                        byte[] expectedMagic = packets == 0 ? HEAD : TAGS;
                        if (len < expectedMagic.length) return false;
                        for (int j = 0; j < expectedMagic.length; j++) {
                            if (page[pos + j] != expectedMagic[j]) return false;
                        }
                    }
                    pos += len;
                    continued = len == 255;
                    if (!continued) {
                        if (packets == expected) return false;
                        packets++;
                    }
                }
                eos = (flags & 4) != 0;
                if (eos && (continued || packets != expected)) return false;
                sequence++;
            }
        } catch (EOFException truncated) {
            return false;
        }
    }

    private static int little(byte[] bytes, int i) {
        return (bytes[i] & 255) | ((bytes[i + 1] & 255) << 8)
                | ((bytes[i + 2] & 255) << 16) | ((bytes[i + 3] & 255) << 24);
    }
}
