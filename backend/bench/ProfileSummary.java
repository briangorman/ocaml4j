// Summarize the latter half (by recording time) of single-threaded JVM workloads.
// java ProfileSummary.java /path/to/*.jfr > profiles.csv
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import jdk.jfr.consumer.RecordingFile;

class ProfileSummary {
    static void report(String file, String metric, Map<String, Long> counts) {
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed())
            .limit(8).forEach(e -> System.out.printf(java.util.Locale.ROOT, "%s,%s,%s,%d,%d,%.2f%n",
                file, metric, e.getKey(), e.getValue(), total, 100.0 * e.getValue() / total));
    }

    static void summarize(Path path) throws Exception {
        Instant first = Instant.MAX, last = Instant.MIN;
        try (var recording = new RecordingFile(path)) {
            while (recording.hasMoreEvents()) {
                var t = recording.readEvent().getStartTime();
                if (t.isBefore(first)) first = t;
                if (t.isAfter(last)) last = t;
            }
        }
        var midpoint = first.plus(Duration.between(first, last).dividedBy(2));
        Map<String, Long> cpu = new HashMap<>(), bytes = new HashMap<>(), sites = new HashMap<>();
        try (var recording = new RecordingFile(path)) {
            while (recording.hasMoreEvents()) {
                var event = recording.readEvent();
                if (event.getStartTime().isBefore(midpoint)) continue;
                String type = event.getEventType().getName();
                boolean allocation = type.equals("jdk.ObjectAllocationSample");
                if (!allocation && !type.equals("jdk.ExecutionSample")) continue;
                var thread = allocation ? event.getThread() : event.getThread("sampledThread");
                if (thread == null || !"main".equals(thread.getJavaName())) continue;
                var trace = event.getStackTrace();
                if (trace == null || trace.getFrames().isEmpty()) continue;
                var method = trace.getFrames().getFirst().getMethod();
                String leaf = method.getType().getName() + "." + method.getName();
                if (allocation) {
                    long weight = event.getLong("weight");
                    bytes.merge(event.getClass("objectClass").getName(), weight, Long::sum);
                    sites.merge(leaf, weight, Long::sum);
                } else cpu.merge(leaf, 1L, Long::sum);
            }
        }
        String name = path.getFileName().toString();
        report(name, "samples", cpu);
        report(name, "weighted_bytes", bytes);
        report(name, "site_bytes", sites);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("recording,metric,leaf_or_class,count,total,percent");
        for (String file : args) summarize(Path.of(file));
    }
}
