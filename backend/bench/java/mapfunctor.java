// mapfunctor.ml in Java: TreeMap<Long, Long> (mutable; the OCaml map is persistent).
import java.util.TreeMap;

public class mapfunctor {
    static long key(long i) { return (i * 1_103_515_245L + 12345) & 0xFFFFFF; }

    static String work() {
        int n = 200_000;
        TreeMap<Long, Long> m = new TreeMap<>();
        for (long i = 0; i < n; i++) m.put(key(i), i);
        long s = 0;
        for (long i = 0; i < n; i++) { Long v = m.get(key(i)); if (v != null) s += v; }
        long acc = 0;
        for (Long k : m.descendingKeySet()) acc = (acc + k) & 0xFFFFFFF;
        return m.size() + " " + s + " " + acc + "\n";
    }

    public static void main(String[] a) {
        int iters = Integer.parseInt(System.getenv().getOrDefault("BENCH_ITERS", "10"));
        String r = "";
        for (int i = 1; i <= iters; i++) {
            long t0 = System.nanoTime();
            r = work();
            System.err.printf("iter %d %.3f%n", i, (System.nanoTime() - t0) / 1e6);
        }
        System.out.print(r);
    }
}
