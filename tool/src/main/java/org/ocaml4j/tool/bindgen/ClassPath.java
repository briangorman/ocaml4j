package org.ocaml4j.tool.bindgen;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Class files of the JDK (jrt:/) and of a list of jars, by internal name (java/util/List). */
final class ClassPath implements AutoCloseable {
    private final FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
    private final List<ZipFile> zips = new ArrayList<>();
    private final Map<String, ZipFile> jarClasses = new HashMap<>();
    /** Classes in directories on the class path (a project's compiled java/ sources). */
    private final Map<String, Path> dirClasses = new HashMap<>();
    private final Map<String, byte[]> cache = new HashMap<>();

    ClassPath(List<Path> jars) throws IOException {
        for (Path j : jars) {
            if (Files.isDirectory(j)) {
                try (Stream<Path> files = Files.walk(j)) {
                    for (Path f : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                        String n = j.relativize(f).toString().replace(java.io.File.separatorChar, '/');
                        if (n.startsWith("META-INF/") || n.endsWith("module-info.class")) continue;
                        dirClasses.putIfAbsent(n.substring(0, n.length() - 6), f);
                    }
                }
                continue;
            }
            ZipFile z = new ZipFile(j.toFile());
            zips.add(z);
            for (var it = z.entries(); it.hasMoreElements(); ) {
                ZipEntry e = it.nextElement();
                String n = e.getName();
                if (n.endsWith(".class") && !n.startsWith("META-INF/") && !n.endsWith("module-info.class")) {
                    jarClasses.putIfAbsent(n.substring(0, n.length() - 6), z);
                }
            }
        }
    }

    private Path jdkPath(String internal) {
        int slash = internal.lastIndexOf('/');
        if (slash < 0) return null;
        Path pkg = jrt.getPath("/packages", internal.substring(0, slash).replace('/', '.'));
        if (!Files.isDirectory(pkg)) return null;
        try (Stream<Path> mods = Files.list(pkg)) {
            for (Path m : mods.toList()) {
                Path f = jrt.getPath("/modules", m.getFileName().toString(), internal + ".class");
                if (Files.exists(f)) return f;
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    /** The class file, or null when the class is not on the class path. */
    byte[] bytes(String internal) {
        if (cache.containsKey(internal)) return cache.get(internal);
        byte[] b = null;
        try {
            Path p = jdkPath(internal);
            if (p != null) {
                b = Files.readAllBytes(p);
            } else if (dirClasses.containsKey(internal)) {
                b = Files.readAllBytes(dirClasses.get(internal));
            } else {
                ZipFile z = jarClasses.get(internal);
                if (z != null) {
                    try (InputStream in = z.getInputStream(z.getEntry(internal + ".class"))) {
                        b = in.readAllBytes();
                    }
                }
            }
        } catch (IOException e) {
            b = null;
        }
        cache.put(internal, b);
        return b;
    }

    boolean exists(String internal) {
        return jarClasses.containsKey(internal) || dirClasses.containsKey(internal) || jdkPath(internal) != null;
    }

    /** Every package with classes: the JDK's and the jars'. */
    java.util.Set<String> packages() {
        java.util.Set<String> out = new java.util.TreeSet<>();
        for (String n : classNames()) {
            int slash = n.lastIndexOf('/');
            if (slash > 0) out.add(n.substring(0, slash).replace('/', '.'));
        }
        try (Stream<Path> pkgs = Files.list(jrt.getPath("/packages"))) {
            pkgs.forEach(p -> out.add(p.getFileName().toString()));
        } catch (IOException e) {
            // no JDK packages
        }
        return out;
    }

    /** Internal names of the top-level and nested classes in a package (not subpackages). */
    List<String> classesInPackage(String pkg) {
        String prefix = pkg.replace('.', '/') + "/";
        List<String> out = new ArrayList<>();
        for (String n : classNames()) {
            if (n.startsWith(prefix) && n.indexOf('/', prefix.length()) < 0) out.add(n);
        }
        Path p = jrt.getPath("/packages", pkg);
        if (Files.isDirectory(p)) {
            try (Stream<Path> mods = Files.list(p)) {
                for (Path m : mods.toList()) {
                    Path dir = jrt.getPath("/modules", m.getFileName().toString(), pkg.replace('.', '/'));
                    try (Stream<Path> files = Files.list(dir)) {
                        files.map(f -> f.getFileName().toString()).filter(f -> f.endsWith(".class"))
                                .forEach(f -> out.add(prefix + f.substring(0, f.length() - 6)));
                    }
                }
            } catch (IOException e) {
                // ignore unreadable modules
            }
        }
        out.sort(null);
        return out;
    }

    private java.util.Set<String> classNames() {
        java.util.Set<String> all = new java.util.HashSet<>(jarClasses.keySet());
        all.addAll(dirClasses.keySet());
        return all;
    }

    @Override
    public void close() throws IOException {
        for (ZipFile z : zips) z.close();
    }
}
