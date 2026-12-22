import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.StringJoiner;
import java.util.regex.Pattern;

public class jsoncli {
    private static final Pattern RECORD = Pattern.compile(
        "\\{\"group\":([0-9]+),\"score\":([0-9]+),\"active\":(true|false)\\}");

    static String aggregate(List<String> lines) {
        int[] totals = new int[32];
        for (String line : lines) {
            var record = RECORD.matcher(line);
            if (!record.matches()) throw new IllegalArgumentException("Invalid record: " + line);
            int group = Integer.parseInt(record.group(1));
            int score = Integer.parseInt(record.group(2));
            if (record.group(3).equals("true") && score >= 50) totals[group] += score;
        }
        var result = new StringJoiner(",");
        for (int total : totals) result.add(Integer.toString(total));
        return result + "\n";
    }

    public static void main(String[] args) throws Exception {
        var lines = Files.readAllLines(Path.of(System.getenv("BENCH_JSON_INPUT")));
        int iters = Integer.parseInt(System.getenv().getOrDefault("BENCH_ITERS", "10"));
        String result = "";
        for (int i = 1; i <= iters; i++) {
            long start = System.nanoTime();
            result = aggregate(lines);
            System.err.printf("iter %d %.3f%n", i, (System.nanoTime() - start) / 1e6);
        }
        System.out.print(result);
    }
}
