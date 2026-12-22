// fannkuch (tests/bench/suite/programs/fannkuch.ml) in Java.
public class fannkuch {
    static long[] fannkuch(int n) {
        int[] perm = new int[n], perm1 = new int[n], count = new int[n];
        for (int i = 0; i < n; i++) perm1[i] = i;
        int maxflips = 0, checksum = 0, permcount = 0, r = n;
        while (true) {
            while (r != 1) { count[r - 1] = r; r--; }
            System.arraycopy(perm1, 0, perm, 0, n);
            int flips = 0;
            for (int k = perm[0]; k != 0; k = perm[0]) {
                for (int i = 0, j = k; i < j; i++, j--) { int t = perm[i]; perm[i] = perm[j]; perm[j] = t; }
                flips++;
            }
            if (flips > maxflips) maxflips = flips;
            checksum += (permcount & 1) == 0 ? flips : -flips;
            while (true) {
                if (r == n) return new long[] {checksum, maxflips};
                int perm0 = perm1[0];
                for (int i = 0; i < r; i++) perm1[i] = perm1[i + 1];
                perm1[r] = perm0;
                if (--count[r] > 0) break;
                r++;
            }
            permcount++;
        }
    }

    static String work() {
        long[] c = fannkuch(10);
        return c[0] + "\nPfannkuchen(10) = " + c[1] + "\n";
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
