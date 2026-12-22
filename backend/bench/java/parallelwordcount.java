import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.FutureTask;

public class parallelwordcount {
    private static final class Counter {
        int value;
    }

    private static void addCount(HashMap<String, Counter> counts, String word, int amount) {
        counts.computeIfAbsent(word, unused -> new Counter()).value += amount;
    }

    private static HashMap<String, Counter> countSlice(String[] corpus, int lo, int hi) {
        var counts = new HashMap<String, Counter>(512);
        for (int i = lo; i < hi; i++) {
            addCount(counts, corpus[i], 1);
        }
        return counts;
    }

    static String work(String[] words, String[] corpus, int workers) throws Exception {
        int slice = corpus.length / workers;
        var tasks = new ArrayList<FutureTask<HashMap<String, Counter>>>(workers);
        for (int i = 0; i < workers; i++) {
            int lo = i * slice;
            var task = new FutureTask<>(() -> countSlice(corpus, lo, lo + slice));
            tasks.add(task);
            new Thread(task).start();
        }
        var totals = new HashMap<String, Counter>(512);
        for (var task : tasks) {
            task.get().forEach((word, count) -> addCount(totals, word, count.value));
        }
        int count = 0, checksum = 0;
        for (int i = 0; i < words.length; i++) {
            Counter counter = totals.get(words[i]);
            int n = counter == null ? 0 : counter.value;
            count += n;
            checksum += (i + 1) * n;
        }
        return totals.size() + " " + count + " " + checksum + "\n";
    }

    public static void main(String[] args) throws Exception {
        int workers = Integer.parseInt(System.getenv().getOrDefault("BENCH_WORKERS", "1"));
        if (workers != 1 && workers != 2 && workers != 4) throw new IllegalArgumentException("BENCH_WORKERS");
        String[] words = new String[512];
        for (int i = 0; i < words.length; i++) words[i] = "word" + i;
        String[] corpus = new String[524_288];
        int state = 1;
        for (int i = 0; i < corpus.length; i++) {
            state = (state * 1_664_525 + 1_013_904_223) & 0xFFFFFF;
            int index = state >>> 15;
            corpus[i] = words[index < 256 ? index & 15 : index - 256 + 16];
        }
        int iters = Integer.parseInt(System.getenv().getOrDefault("BENCH_ITERS", "10"));
        String result = "";
        for (int i = 1; i <= iters; i++) {
            long start = System.nanoTime();
            result = work(words, corpus, workers);
            System.err.printf("iter %d %.3f%n", i, (System.nanoTime() - start) / 1e6);
        }
        System.out.print(result);
    }
}
