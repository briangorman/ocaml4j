// binarytrees (tests/bench/suite/programs/binarytrees.ml) in Java, for the M15 comparison.
public class binarytrees {
    record Node(Node l, Node r) {}

    static Node make(int d) { return d == 0 ? new Node(null, null) : new Node(make(d - 1), make(d - 1)); }

    static long check(Node t) { return t == null ? 0 : 1 + check(t.l) + check(t.r); }

    static String work() {
        int maxDepth = 16;
        StringBuilder b = new StringBuilder();
        Node longLived = make(maxDepth);
        for (int d = 4; d <= maxDepth; d += 2) {
            int iters = 1 << (maxDepth - d + 4);
            long c = 0;
            for (int i = 1; i <= iters; i++) c += check(make(d));
            b.append(iters).append(" trees of depth ").append(d).append(" check ").append(c).append('\n');
        }
        b.append("long lived tree of depth ").append(maxDepth).append(" check ").append(check(longLived)).append('\n');
        return b.toString();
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
