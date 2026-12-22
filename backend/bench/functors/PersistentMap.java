// Persistent Java peer for mapfunctor.ml. Like OCaml Map, allow height differences
// up to two, copy the search path on insertion, and traverse for cardinal and fold.
final class PersistentMap {
    record Node(Node left, long key, long value, Node right, int height) {}

    static int height(Node n) { return n == null ? 0 : n.height; }

    static Node make(Node l, long k, long v, Node r) {
        return new Node(l, k, v, r, 1 + Math.max(height(l), height(r)));
    }

    static Node balance(Node l, long k, long v, Node r) {
        if (height(l) > height(r) + 2) {
            Node m = l.right;
            if (height(l.left) >= height(m))
                return make(l.left, l.key, l.value, make(m, k, v, r));
            return make(make(l.left, l.key, l.value, m.left), m.key, m.value,
                        make(m.right, k, v, r));
        }
        if (height(r) > height(l) + 2) {
            Node m = r.left;
            if (height(r.right) >= height(m))
                return make(make(l, k, v, m), r.key, r.value, r.right);
            return make(make(l, k, v, m.left), m.key, m.value,
                        make(m.right, r.key, r.value, r.right));
        }
        return make(l, k, v, r);
    }

    static Node add(Node n, long key, long value) {
        if (n == null) return make(null, key, value, null);
        if (key < n.key) return balance(add(n.left, key, value), n.key, n.value, n.right);
        if (key > n.key) return balance(n.left, n.key, n.value, add(n.right, key, value));
        return make(n.left, key, value, n.right);
    }

    static Node find(Node n, long key) {
        while (n != null && key != n.key) n = key < n.key ? n.left : n.right;
        return n;
    }

    static int cardinal(Node n) {
        return n == null ? 0 : 1 + cardinal(n.left) + cardinal(n.right);
    }

    static long fold(Node n, long acc) {
        if (n == null) return acc;
        return fold(n.right, (fold(n.left, acc) + n.key) & 0xFFFFFFF);
    }

    static long key(long i) { return (i * 1_103_515_245L + 12345) & 0xFFFFFF; }

    static String work() {
        Node root = null;
        for (long i = 0; i < 200_000; i++) root = add(root, key(i), i);
        long sum = 0;
        for (long i = 0; i < 200_000; i++) {
            Node n = find(root, key(i));
            if (n != null) sum += n.value;
        }
        return cardinal(root) + " " + sum + " " + fold(root, 0);
    }

    public static void main(String[] args) {
        int iters = Integer.parseInt(System.getenv("BENCH_ITERS"));
        String result = "";
        for (int i = 1; i <= iters; i++) {
            long start = System.nanoTime();
            result = work();
            System.err.printf(java.util.Locale.ROOT, "iter %d %.3f%n", i, (System.nanoTime() - start) / 1e6);
        }
        System.out.println(result);
    }
}
