import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Runs the JDK's bytecode verifier over every class in the directories given, without loading
 * them: {@code java -cp CORE-CLASSPATH backend/VerifyClasses.java DIR...}. The directories see
 * each other's classes.
 */
public class VerifyClasses {
    public static void main(String[] args) throws Exception {
        URL[] urls = new URL[args.length];
        for (int i = 0; i < args.length; i++) urls[i] = Path.of(args[i]).toUri().toURL();
        var loader = new URLClassLoader(urls, VerifyClasses.class.getClassLoader());
        var verifier = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                ClassHierarchyResolver.ofResourceParsing(loader).orElse(ClassHierarchyResolver.defaultResolver())));
        int classes = 0, failed = 0;
        for (String dir : args) {
            List<Path> files;
            try (var s = Files.list(Path.of(dir))) {
                files = s.filter(f -> f.toString().endsWith(".class")).sorted().toList();
            }
            for (Path f : files) {
                classes++;
                var errors = verifier.verify(Files.readAllBytes(f));
                if (!errors.isEmpty() && failed++ < 10) System.out.println(f + ": " + errors.getFirst().getMessage());
            }
        }
        System.out.println(classes + " classes verified, " + failed + " rejected");
        if (failed > 0 || classes == 0) System.exit(1);
    }
}
