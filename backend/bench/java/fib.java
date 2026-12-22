// fib (tests/bench/suite/programs/fib.ml) in Java, for the M15 comparison.
public class fib {
    static long fib(long n) { return n < 2 ? 1 : fib(n - 1) + fib(n - 2); }

    public static void main(String[] a) {
        int iters = Integer.parseInt(System.getenv().getOrDefault("BENCH_ITERS", "10"));
        String r = "";
        for (int i = 1; i <= iters; i++) {
            long t0 = System.nanoTime();
            r = fib(30) + "\n";
            System.err.printf("iter %d %.3f%n", i, (System.nanoTime() - t0) / 1e6);
        }
        System.out.print(r);
    }
}
