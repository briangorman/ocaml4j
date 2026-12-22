package org.ocaml4j.tool.bindgen;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Packages and public classes on a project's class path (the JDK and its jars), for completion
 * in `ocamlj lsp`: Java.Util.Concurrent. offers the package's subpackages and classes.
 */
public final class ClassIndex implements AutoCloseable {
    private final ClassPath cp;
    private final Javadoc docs;
    private final TreeSet<String> packages = new TreeSet<>();
    private final Map<String, List<Entry>> classes = new ConcurrentHashMap<>();

    /** A class of a package: simple name, binary name and the first sentence of its Javadoc. */
    public record Entry(String simpleName, String binaryName, String doc) {}

    public ClassIndex(List<Path> jars) throws IOException {
        cp = new ClassPath(jars);
        docs = new Javadoc(jars);
        packages.addAll(cp.packages());
    }

    /** Direct subpackages of pkg ("" for the top level), as their last segment. */
    public synchronized List<String> subpackages(String pkg) {
        String prefix = pkg.isEmpty() ? "" : pkg + ".";
        TreeSet<String> out = new TreeSet<>();
        for (String p : packages.tailSet(prefix)) {
            if (!p.startsWith(prefix)) break;
            String rest = p.substring(prefix.length());
            int dot = rest.indexOf('.');
            out.add(dot < 0 ? rest : rest.substring(0, dot));
        }
        out.remove("");
        return new ArrayList<>(out);
    }

    public synchronized boolean isPackage(String pkg) {
        String p = packages.ceiling(pkg);
        return p != null && (p.equals(pkg) || p.startsWith(pkg + "."));
    }

    /** Public top-level classes of a package. */
    public List<Entry> classes(String pkg) {
        return classes.computeIfAbsent(pkg, p -> {
            Map<String, Entry> out = new TreeMap<>();
            synchronized (this) {
                for (String internal : cp.classesInPackage(p)) {
                    if (internal.contains("$") || internal.endsWith("package-info") || internal.endsWith("module-info")) continue;
                    byte[] b = cp.bytes(internal);
                    if (b == null) continue;
                    JClass c = new JClass(b);
                    if (!c.isPublic) continue;
                    String simple = internal.substring(internal.lastIndexOf('/') + 1);
                    out.put(simple, new Entry(simple, internal.replace('/', '.'), docs.classDoc(internal)));
                }
            }
            return new ArrayList<>(out.values());
        });
    }

    @Override
    public void close() throws IOException {
        cp.close();
        docs.close();
    }
}
