import java.lang.management.ManagementFactory;
import java.lang.classfile.ClassFile;
import java.nio.file.*;
import java.util.Arrays;
import javax.tools.ToolProvider;

/** JDK 25 benchmark instrumentation, independent of the compiler. */
public class EmitterProbe {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("compile")) {
            var compiler = ToolProvider.getSystemJavaCompiler();
            var flags = Arrays.copyOfRange(args, 2, args.length);
            boolean hasSources = Arrays.stream(flags).anyMatch(s -> s.endsWith(".java"));
            for (int i = 0; hasSources && i < 8; i++) {
                long start = System.nanoTime();
                if (compiler.run(null, null, null, flags) != 0) throw new AssertionError("javac");
                System.out.println((System.nanoTime() - start) / 1e6);
            }
            int methods = 0;
            try (var files = Files.list(Path.of(args[1]))) {
                for (Path path : files.filter(p -> p.toString().endsWith(".class")).toList()) {
                    methods += ClassFile.of().parse(path).methods().size();
                }
            }
            System.out.println(methods);
            return;
        }
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        var collectors = ManagementFactory.getGarbageCollectorMXBeans();
        long initial = threads.getTotalThreadAllocatedBytes();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            long allocated = threads.getTotalThreadAllocatedBytes() - initial;
            long gc = collectors.stream().mapToLong(c -> c.getCollectionTime()).sum();
            System.err.println("METRICS " + allocated + " " + gc);
        }));
        Class.forName("Main").getMethod("main", String[].class).invoke(null, (Object) args);
    }
}
