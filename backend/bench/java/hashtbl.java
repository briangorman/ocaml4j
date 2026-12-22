// hashtbl.ml in Java: HashMap<Long, Long>.
import java.util.HashMap;

public class hashtbl {
    static String work() {
        HashMap<Long, Long> h = new HashMap<>(16);
        int n = 200_000;
        for (long i = 0; i < n; i++) h.put(i * 7919, i);
        long s = 0;
        for (int r = 1; r <= 5; r++) for (long i = 0; i < n; i++) s += h.get(i * 7919) * r;
        for (long i = 0; i <= n / 2; i++) h.remove(i * 7919);
        return s + " " + h.size() + "\n";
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
