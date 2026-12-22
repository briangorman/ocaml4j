// spectralnorm (tests/bench/suite/programs/spectralnorm.ml) in Java.
public class spectralnorm {
    static double evalA(int i, int j) { return 1.0 / ((i + j) * (i + j + 1) / 2 + i + 1); }

    static void aTimesU(double[] u, double[] v) {
        for (int i = 0; i < v.length; i++) {
            double s = 0;
            for (int j = 0; j < v.length; j++) s += evalA(i, j) * u[j];
            v[i] = s;
        }
    }

    static void atTimesU(double[] u, double[] v) {
        for (int i = 0; i < v.length; i++) {
            double s = 0;
            for (int j = 0; j < v.length; j++) s += evalA(j, i) * u[j];
            v[i] = s;
        }
    }

    static void ataTimesU(double[] u, double[] v) {
        double[] w = new double[u.length];
        aTimesU(u, w);
        atTimesU(w, v);
    }

    static String work() {
        int n = 400;
        double[] u = new double[n], v = new double[n];
        java.util.Arrays.fill(u, 1.0);
        for (int k = 0; k < 10; k++) { ataTimesU(u, v); ataTimesU(v, u); }
        double vv = 0, vbv = 0;
        for (int i = 0; i < n; i++) { vv += v[i] * v[i]; vbv += u[i] * v[i]; }
        return String.format("%.9f%n", Math.sqrt(vbv / vv));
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
