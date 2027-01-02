package com.vrec.app.recording;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Random;

/** Actual primitive JNI shapes, independent arbitrary-precision summary oracle. */
public final class NativeRecordingInventory {
    private native int summarizeNative(long[] keys, long[] output);
    private native int retentionNative(long[] keys, int days, long now, int[] output);
    private static final long DAY = 86_400_000L;
    private static final BigInteger MAX = BigInteger.valueOf(Long.MAX_VALUE);

    private static long[] summary(long[] keys) {
        BigInteger duration = BigInteger.ZERO, bytes = BigInteger.ZERO;
        long unknown = 0;
        for (int i = 0; i < keys.length; i += 2) {
            if (keys[i] <= 0) unknown = 1;
            duration = duration.add(BigInteger.valueOf(Math.max(0L, keys[i])));
            bytes = bytes.add(BigInteger.valueOf(Math.max(0L, keys[i + 1])));
        }
        return new long[] {duration.min(MAX).longValueExact(), bytes.min(MAX).longValueExact(), unknown};
    }

    private static int[] candidates(long[] keys, int days, long now) {
        int[] result = new int[keys.length / 2];
        int used = 0;
        for(int i = 0; i < keys.length; i += 2) {
            if (days != 0 && keys[i + 1] == 0 && keys[i] > 0 && keys[i] < now - days * DAY)
                result[used++] = i / 2;
        }
        return Arrays.copyOf(result, used);
    }

    private void check(long[] summaryKeys, long[] retentionKeys, long now) {
        long[] totals = new long[3];
        if (summarizeNative(summaryKeys, totals) != 3 || !Arrays.equals(summary(summaryKeys), totals))
            throw new AssertionError("summary parity");
        for (int days : new int[] {0, 30, 90, 180, 365}) {
            int[] output = new int[retentionKeys.length / 2];
            int n = retentionNative(retentionKeys, days, now, output);
            int[] expected = candidates(retentionKeys, days, now);
            if (n != expected.length || !Arrays.equals(expected, Arrays.copyOf(output, n)))
                throw new AssertionError("retention parity");
        }
    }

    public static void main(String[] args) {
        System.loadLibrary("vrec_ogg_integrity");
        var nativeInventory = new NativeRecordingInventory();
        var random = new Random(2077);
        for (int iteration = 0; iteration < 500; iteration++) {
            int n = random.nextInt(500);
            long[] summaryKeys = new long[n * 2];
            long[] retentionKeys = new long[n * 2];
            long now = switch (iteration % 5) {
                case 0 -> Long.MIN_VALUE;
                case 1 -> Long.MAX_VALUE;
                case 2 -> 0L;
                default -> 500 * DAY;
            };
            for (int i = 0; i < summaryKeys.length; i++)
                summaryKeys[i] = switch (random.nextInt(7)) {
                    case 0 -> Long.MAX_VALUE;
                    case 1 -> Long.MIN_VALUE;
                    case 2 -> -1L;
                    case 3 -> 0L;
                    default -> random.nextLong();
                };
            for (int i = 0; i < n; i++) {
                retentionKeys[i * 2] = switch (i % 5) {
                    case 0 -> 0L;
                    case 1 -> -1L;
                    case 2 -> now - 30 * DAY;
                    case 3 -> now - 30 * DAY - 1;
                    default -> random.nextLong();
                };
                retentionKeys[i * 2 + 1] = random.nextBoolean() ? 1 : 0;
            }
            nativeInventory.check(summaryKeys, retentionKeys, now);
        }
        nativeInventory.check(new long[32768], new long[32768], 500 * DAY);
        if (nativeInventory.summarizeNative(null, new long[3]) != -1
            || nativeInventory.summarizeNative(new long[1], new long[3]) != -1
            || nativeInventory.summarizeNative(new long[2], new long[2]) != -1
            || nativeInventory.summarizeNative(new long[32770], new long[3]) != -1
            || nativeInventory.retentionNative(new long[] {1, 2}, 30, 500 * DAY, new int[1]) != -1
            || nativeInventory.retentionNative(new long[] {1, 0}, 3, 500 * DAY, new int[1]) != -1
            || nativeInventory.retentionNative(new long[2], 30, 500 * DAY, new int[0]) != -1
            || nativeInventory.retentionNative(new long[32770], 30, 500 * DAY, new int[16385]) != -1
            || nativeInventory.retentionNative(new long[2], 30, 500 * DAY, null) != -1)
            throw new AssertionError("malformed JNI input accepted");
        System.out.println("Inventory 500 randomized summary/retention JNI cases, max rows, malformed shapes/flags, saturating extrema");
    }
}
