// polylist.ml in Java: the same map/filter/fold over boxed Longs in immutable-style lists.
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongPredicate;
import java.util.function.LongUnaryOperator;

public class polylist {
    static <T> List<Long> map(List<Long> l, LongUnaryOperator f) {
        List<Long> r = new ArrayList<>(l.size());
        for (Long x : l) r.add(f.applyAsLong(x));
        return r;
    }

    static List<Long> filter(List<Long> l, LongPredicate p) {
        List<Long> r = new ArrayList<>();
        for (Long x : l) if (p.test(x)) r.add(x);
        return r;
    }

    static String work() {
        List<Long> l = new ArrayList<>();
        for (long i = 0; i < 1000; i++) l.add(i);
        long total = 0;
        for (int k = 0; k < 3000; k++) {
            List<Long> m = map(l, x -> x * 3 + 1);
            List<Long> f = filter(m, x -> (x & 1) == 0);
            long s = 0;
            for (Long x : f) s += x;
            total += s;
        }
        return total + "\n";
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
