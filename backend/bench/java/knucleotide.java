// knucleotide.ml in Java: generate the same input, count substrings, and sort all frequencies.
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

public class knucleotide {
    static final class Count {
        int value = 1;
    }

    static String generate() {
        char[] sequence = new char[250_000];
        int state = 42;
        for (int i = 0; i < sequence.length; i++) {
            state = (state * 3877 + 29573) % 139968;
            double r = (double) state / 139968;
            sequence[i] = r < 0.3 ? 'a' : r < 0.5 ? 'c' : r < 0.7 ? 'g' : 't';
        }
        return new String(sequence);
    }

    static String work() {
        String sequence = generate();
        StringBuilder result = new StringBuilder();
        for (int k : new int[] {1, 2, 3, 4, 6, 12, 18}) {
            Map<String, Count> counts = new HashMap<>(4096);
            for (int i = 0; i <= sequence.length() - k; i++) {
                String key = sequence.substring(i, i + k);
                Count count = counts.get(key);
                if (count == null) counts.put(key, new Count());
                else count.value++;
            }
            var entries = new ArrayList<>(counts.entrySet());
            entries.sort((a, b) -> {
                int order = Integer.compare(b.getValue().value, a.getValue().value);
                return order == 0 ? a.getKey().compareTo(b.getKey()) : order;
            });
            for (int i = 0; i < Math.min(3, entries.size()); i++) {
                var entry = entries.get(i);
                result.append(entry.getKey()).append(' ').append(entry.getValue().value).append('\n');
            }
        }
        return result.toString();
    }

    public static void main(String[] args) {
        int iters = Integer.parseInt(System.getenv().getOrDefault("BENCH_ITERS", "10"));
        String result = "";
        for (int i = 1; i <= iters; i++) {
            long start = System.nanoTime();
            result = work();
            System.err.printf("iter %d %.3f%n", i, (System.nanoTime() - start) / 1e6);
        }
        System.out.print(result);
    }
}
