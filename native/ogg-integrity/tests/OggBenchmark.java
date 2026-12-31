import com.vrec.app.recording.OggIntegrity;
import java.io.BufferedInputStream;
import java.io.FileInputStream;

/** Host comparator. The production fallback is compiled as-is. */
public final class OggBenchmark {
    public static void main(String[] args) throws Exception {
        String path = args[0];
        long packets = Long.parseLong(args[1]);
        int repeats = Integer.parseInt(args[2]);
        boolean valid = check(path, packets);
        for (int i = 0; i < 3; i++) if (check(path, packets) != valid) throw new AssertionError("inconsistent");
        long start = System.nanoTime();
        for (int i = 0; i < repeats; i++) if (check(path, packets) != valid) throw new AssertionError("inconsistent");
        System.out.printf(java.util.Locale.ROOT, "%d %.3f%n", valid ? 1 : 0,
                (System.nanoTime() - start) / (1e6 * repeats));
    }
    private static boolean check(String path, long packets) throws Exception {
        try (var in = new BufferedInputStream(new FileInputStream(path), 64 * 1024)) {
            return OggIntegrity.validate(in, packets);
        }
    }
}
