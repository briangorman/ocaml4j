package org.ocaml4j.tool;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

/**
 * `ocamlj jar` and `ocamlj uberjar`. The program is the resource
 * ocaml/program.byte, started by org.ocaml4j.launcher.JarMain.
 */
final class Packager {
    private Packager() {}

    static final String MAIN_CLASS = "org.ocaml4j.launcher.JarMain";

    private static Manifest manifest(String classPath, Compiled.Program compiled) {
        Manifest m = new Manifest();
        Attributes a = m.getMainAttributes();
        a.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        a.put(Attributes.Name.MAIN_CLASS, compiled != null ? "Main" : MAIN_CLASS);
        a.put(new Attributes.Name("Multi-Release"), "true");
        a.put(new Attributes.Name("Enable-Native-Access"), "ALL-UNNAMED");
        a.put(new Attributes.Name("Add-Exports"), "java.base/jdk.internal.vm java.base/jdk.internal.access");
        a.put(new Attributes.Name("Created-By"), "ocamlj");
        if (classPath != null) a.put(Attributes.Name.CLASS_PATH, classPath);
        return m;
    }

    /**
     * Writes an entry for every directory above a file, before the file, as the jar tool does:
     * ClassLoader.getResource finds a directory in a jar only through such an entry (Spark's web UI
     * looks up org/apache/spark/ui/static, for example).
     */
    static final class DirJarOutputStream extends JarOutputStream {
        private Set<String> dirs; // created on first use: super(out, m) writes the manifest through putNextEntry

        DirJarOutputStream(java.io.OutputStream out, java.util.jar.Manifest m) throws IOException {
            super(out, m);
        }

        @Override
        public void putNextEntry(ZipEntry e) throws IOException {
            if (dirs == null) dirs = new java.util.HashSet<>();
            String name = e.getName();
            for (int i = name.indexOf('/'); i >= 0 && i < name.length() - 1; i = name.indexOf('/', i + 1)) {
                String dir = name.substring(0, i + 1);
                if (dirs.add(dir)) {
                    super.putNextEntry(new ZipEntry(dir));
                    super.closeEntry();
                }
            }
            if (name.endsWith("/") && !dirs.add(name)) return;
            super.putNextEntry(e);
        }
    }

    private static void putEntry(JarOutputStream out, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name);
        out.putNextEntry(e);
        out.write(data);
        out.closeEntry();
    }

    /**
     * The runtime jars a jar carries: the interpreter's (launcher, Truffle), or for a program
     * compiled by ocamljc (compiled != null) core's, whose class directories go into the jar.
     */
    private static List<Path> runtimeJars(Compiled.Program compiled) {
        if (compiled == null) return Home.runtimeJars();
        return compiled.runtime().stream().filter(j -> !Files.isDirectory(j)).toList();
    }

    /** The class directories of a compiled program (Main and its settings, the units, the stdlib). */
    private static List<Path> classDirs(Compiled.Program compiled) {
        if (compiled == null) return List.of();
        return compiled.classpath().stream().filter(Files::isDirectory).toList();
    }

    /** The program: the .bc for the interpreter; a compiled program's classes (Main) carry their settings. */
    private static void putProgram(JarOutputStream out, Project p, Path program, Compiled.Program compiled,
                                   Set<String> seen) throws IOException {
        if (compiled == null) {
            putEntry(out, "ocaml/program.byte", Files.readAllBytes(program));
            seen.add("ocaml/program.byte");
            putRuntimeProperties(out, p);
            seen.add("ocaml/runtime.properties");
        } else {
            for (Path d : classDirs(compiled)) putDirectory(out, d, seen, compiled::packageFile);
        }
    }

    /** Thin jar: the program plus a Class-Path manifest pointing at lib/ (runtime and Maven jars copied there). */
    static Path thinJar(Project p, Path program, List<Path> mavenJars, Lockfile lock, Compiled.Program compiled)
            throws IOException {
        Path target = Files.createDirectories(p.targetDir());
        Path lib = Files.createDirectories(target.resolve("lib"));
        List<String> cp = new ArrayList<>();
        List<Path> all = new ArrayList<>(runtimeJars(compiled));
        all.addAll(mavenJars);
        Set<String> names = new LinkedHashSet<>();
        for (Path j : new LinkedHashSet<>(all)) {
            if (Files.isDirectory(j)) continue; // Java stub classes go into the jar itself
            String base = j.getFileName().toString();
            String name = base;
            for (int suffix = 2; !names.add(name.toLowerCase(java.util.Locale.ROOT)); suffix++) {
                name = suffix + "-" + base;
            }
            Files.copy(j, lib.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            cp.add("lib/" + name);
        }
        Path jar = target.resolve(p.artifact + "-" + p.version + ".jar");
        try (JarOutputStream out = new DirJarOutputStream(Files.newOutputStream(jar), manifest(String.join(" ", cp), compiled))) {
            Set<String> seen = new LinkedHashSet<>();
            putProgram(out, p, program, compiled, seen);
            putStublibs(out, p, program, lock);
            for (Path j : mavenJars) if (Files.isDirectory(j)) putDirectory(out, j, seen);
            putEntry(out, "META-INF/maven/" + p.group + "/" + p.artifact + "/pom.xml",
                    pom(p).getBytes(StandardCharsets.UTF_8));
        }
        return jar;
    }

    /** Single shaded jar: runtime, Maven dependencies, the program and its C stub libraries. */
    static Path uberJar(Project p, Path program, List<Path> mavenJars, String licenseReport, Lockfile lock,
                        Compiled.Program compiled) throws IOException {
        Path target = Files.createDirectories(p.targetDir());
        Path jar = target.resolve(p.artifact + "-" + p.version + "-standalone.jar");
        List<Path> inputs = new ArrayList<>(runtimeJars(compiled));
        inputs.addAll(mavenJars);
        Map<String, ByteArrayOutputStream> services = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        try (JarOutputStream out = new DirJarOutputStream(Files.newOutputStream(jar), manifest(null, compiled))) {
            seen.add("META-INF/MANIFEST.MF");
            putProgram(out, p, program, compiled, seen);
            putStublibs(out, p, program, lock);
            String stubList = org.ocaml4j.core.Primitives.STUB_LIST;
            for (Path j : mavenJars) {
                if (!Files.isDirectory(j)) continue;
                Path list = j.resolve(stubList);
                if (Files.exists(list)) {
                    // merged with the stub lists of stub artifacts below, like service files
                    services.computeIfAbsent(stubList, k -> new ByteArrayOutputStream()).write(Files.readAllBytes(list));
                }
                seen.add(stubList);
                putDirectory(out, j, seen);
            }
            for (Path in : inputs) {
                if (Files.isDirectory(in)) continue;
                String component = in.getFileName().toString().replaceAll("\\.jar$", "");
                try (JarFile jf = new JarFile(in.toFile())) {
                    for (var it = jf.entries(); it.hasMoreElements(); ) {
                        ZipEntry e = it.nextElement();
                        String name = e.getName();
                        if (e.isDirectory() || skip(name)) continue;
                        // c-libs = "java": no native code of ours (the C API bridge) in the jar
                        if (JavaStubs.allJava(p) && name.startsWith("org/ocaml4j/capi/")) continue;
                        byte[] data;
                        try (InputStream is = jf.getInputStream(e)) {
                            data = is.readAllBytes();
                        }
                        if (name.startsWith("META-INF/services/") || name.equals(stubList)) {
                            ByteArrayOutputStream b = services.computeIfAbsent(name, k -> new ByteArrayOutputStream());
                            b.write(data);
                            if (data.length > 0 && data[data.length - 1] != '\n') b.write('\n');
                            continue;
                        }
                        if (isLicense(name)) {
                            name = "META-INF/LICENSES/" + component + "/" + name.substring(name.lastIndexOf('/') + 1);
                        }
                        if (!seen.add(name)) continue; // first one wins
                        putEntry(out, name, data);
                    }
                }
            }
            for (var e : services.entrySet()) putEntry(out, e.getKey(), e.getValue().toByteArray());
            putEntry(out, "META-INF/LICENSES/REPORT.txt", licenseReport.getBytes(StandardCharsets.UTF_8));
            putEntry(out, "META-INF/maven/" + p.group + "/" + p.artifact + "/pom.xml", pom(p).getBytes(StandardCharsets.UTF_8));
        }
        return jar;
    }

    /**
     * Bundles the program's C stub libraries as resources, verified against their lockfile
     * checksums. The runtime extracts them to a cache directory and loads them with dlopen.
     */
    private static void putStublibs(JarOutputStream out, Project p, Path program, Lockfile lock) throws IOException {
        List<Stubs.Found> stubs = Stubs.collect(p, List.of(program), lock, true);
        for (Stubs.Found s : stubs) {
            String name = s.path().getFileName().toString();
            putEntry(out, "org/ocaml4j/stublibs/" + platform() + "/" + name, Files.readAllBytes(s.path()));
        }
    }

    /** Runtime settings for JarMain (which C libraries are replaced by Java stubs). */
    private static void putRuntimeProperties(JarOutputStream out, Project p) throws IOException {
        var props = JavaStubs.runtimeProperties(p);
        if (props.isEmpty()) return;
        StringBuilder sb = new StringBuilder("# written by ocamlj\n");
        for (var e : props.entrySet()) sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        putEntry(out, "ocaml/runtime.properties", sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** The contents of a classes directory (the project's Java stubs) as jar entries. */
    private static void putDirectory(JarOutputStream out, Path dir, Set<String> seen) throws IOException {
        putDirectory(out, dir, seen, file -> true);
    }

    private static void putDirectory(JarOutputStream out, Path dir, Set<String> seen,
                                     java.util.function.Predicate<Path> include) throws IOException {
        try (var files = Files.walk(dir)) {
            for (Path f : files.filter(Files::isRegularFile).filter(include).sorted().toList()) {
                String name = dir.relativize(f).toString().replace(java.io.File.separatorChar, '/');
                if (seen.add(name)) putEntry(out, name, Files.readAllBytes(f));
            }
        }
    }

    /** Same platform naming as the C API bridge and the runtime's stub-library extractor. */
    private static String platform() {
        return org.ocaml4j.core.Platform.id();
    }

    private static boolean skip(String name) {
        String upper = name.toUpperCase();
        if (name.equals("META-INF/MANIFEST.MF")) return true;
        if (upper.startsWith("META-INF/") && (upper.endsWith(".SF") || upper.endsWith(".DSA") || upper.endsWith(".RSA")
                || upper.endsWith(".EC"))) return true;
        return name.equals("module-info.class") || name.matches("META-INF/versions/\\d+/module-info\\.class");
    }

    private static boolean isLicense(String name) {
        String n = name.toUpperCase();
        return n.startsWith("META-INF/") && (n.contains("LICENSE") || n.contains("NOTICE"));
    }

    static String pom(Project p) {
        StringBuilder deps = new StringBuilder();
        deps.append("    <dependency><groupId>org.ocaml4j</groupId><artifactId>ocaml4j-launcher</artifactId>"
                + "<version>" + Ocamlj.RUNTIME_VERSION + "</version></dependency>\n");
        for (var e : p.maven.entrySet()) {
            String[] ga = e.getKey().split(":");
            deps.append("    <dependency><groupId>").append(ga[0]).append("</groupId><artifactId>").append(ga[1])
                    .append("</artifactId><version>").append(e.getValue()).append("</version></dependency>\n");
        }
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>%s</groupId>
                  <artifactId>%s</artifactId>
                  <version>%s</version>
                  <dependencies>
                %s  </dependencies>
                </project>
                """.formatted(p.group, p.artifact, p.version, deps);
    }
}
