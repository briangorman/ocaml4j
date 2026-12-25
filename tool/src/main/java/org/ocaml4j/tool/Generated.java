package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.ocaml4j.core.Primitives;

/**
 * The ocamlj-gen/ directory of a project, written by `ocamlj deps`: the Jvm
 * library as an ordinary dune library (so merlin/ocaml-lsp see it), and the
 * primitive list that executables link against (-use-prims), since ocamlc
 * otherwise rejects externals that the standard runtime does not provide.
 */
final class Generated {
    static final String DIR = "ocamlj-gen";

    private Generated() {}

    /**
     * Typed bindings (M5): ocamlj-gen/bindings/ is the dune library "jbind". Files are rewritten
     * only when their contents change, and stale ones removed, so dune rebuilds only what changed.
     */
    /** Returns the jvm: primitive names the bindings declare. */
    static java.util.List<String> writeBindings(Project p, Path dir, java.util.List<Path> jars) throws IOException {
        BindingsCache cache = new BindingsCache(dir);
        var out = org.ocaml4j.tool.bindgen.Bindgen.generate(jars, p.bindgen, java.util.List.of(p.root),
                java.util.Map.of(), cache);
        if (out.files() == null) { // the bindings on disk are this run's
            for (String w : out.warnings()) Log.info(w);
            return out.primitives();
        }
        java.util.List<String> prims = write(dir, out);
        cache.commit();
        return prims;
    }

    /**
     * The last generation's key and results, next to the bindings (.cache), and a stamp of the
     * files it wrote: a hit returns them without the files (null), which are already on disk.
     */
    private static final class BindingsCache implements org.ocaml4j.tool.bindgen.Bindgen.Cache {
        private final Path dir;
        private String pending;
        private org.ocaml4j.tool.bindgen.Bindgen.Output pendingOutput;

        BindingsCache(Path dir) {
            this.dir = dir;
        }

        private Path file() {
            return dir.getParent().resolve(".bindings.cache");
        }

        @Override
        public org.ocaml4j.tool.bindgen.Bindgen.Output get(String key) {
            try {
                Path f = file();
                if (!Files.exists(f) || !Files.isDirectory(dir)) return null;
                java.util.List<String> lines = Files.readAllLines(f);
                if (lines.size() < 2 || !lines.get(0).equals("key " + key) || !lines.get(1).equals("stamp " + stamp(dir))) return null;
                java.util.List<String> classes = new java.util.ArrayList<>(), warnings = new java.util.ArrayList<>(),
                        prims = new java.util.ArrayList<>();
                for (String l : lines.subList(2, lines.size())) {
                    if (l.startsWith("c ")) classes.add(l.substring(2));
                    else if (l.startsWith("w ")) warnings.add(l.substring(2).replace("\\n", "\n"));
                    else if (l.startsWith("p ")) prims.add(l.substring(2));
                }
                return new org.ocaml4j.tool.bindgen.Bindgen.Output(null, classes, warnings, prims);
            } catch (IOException e) {
                return null;
            }
        }

        @Override
        public void put(String key, org.ocaml4j.tool.bindgen.Bindgen.Output out) {
            pending = key;
            pendingOutput = out;
        }

        /** After the files are written: record them. */
        void commit() throws IOException {
            if (pending == null) return;
            StringBuilder sb = new StringBuilder("key " + pending + "\nstamp " + stamp(dir) + "\n");
            for (String c : pendingOutput.classes()) sb.append("c ").append(c).append('\n');
            for (String w : pendingOutput.warnings()) sb.append("w ").append(w.replace("\n", "\\n")).append('\n');
            for (String pr : pendingOutput.primitives()) sb.append("p ").append(pr).append('\n');
            Path tmp = Files.createTempFile(dir.getParent(), "bindings", ".tmp");
            Files.writeString(tmp, sb);
            Files.move(tmp, file(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        }

        private static String stamp(Path dir) throws IOException {
            StringBuilder sb = new StringBuilder();
            try (var files = Files.list(dir)) {
                for (Path f : files.sorted().toList()) {
                    sb.append(f.getFileName()).append(':').append(Files.size(f)).append(':')
                            .append(Files.getLastModifiedTime(f).toMillis()).append(';');
                }
            }
            return Integer.toHexString(sb.toString().hashCode()) + "-" + sb.length();
        }
    }

    /** As above, scanning editor buffers (path → unsaved text) instead of those files. */
    static java.util.List<String> writeBindings(Project p, Path dir, java.util.List<Path> jars,
                                                java.util.Map<Path, String> buffers) throws IOException {
        var out = org.ocaml4j.tool.bindgen.Bindgen.generate(jars, p.bindgen,
                java.util.List.of(p.root), buffers);
        return write(dir, out);
    }

    private static java.util.List<String> write(Path dir, org.ocaml4j.tool.bindgen.Bindgen.Output out) throws IOException {
        for (String w : out.warnings()) Log.info(w);
        Files.createDirectories(dir);
        java.util.Set<String> keep = new java.util.HashSet<>(out.files().keySet());
        try (var existing = Files.list(dir)) {
            for (Path f : existing.toList()) {
                if (!keep.contains(f.getFileName().toString())) Files.delete(f);
            }
        }
        int changed = 0;
        for (var e : out.files().entrySet()) {
            Path f = dir.resolve(e.getKey());
            if (Files.exists(f) && Files.readString(f).equals(e.getValue())) continue;
            Files.writeString(f, e.getValue());
            changed++;
        }
        if (changed > 0) Log.info("bindings: " + out.classes().size() + " Java classes (" + changed + " files updated)");
        return out.primitives();
    }

    /** ocamlj-gen/primitives.txt: the runtime's primitives and the bindings' jvm: externals. */
    static Path writePrimitives(Project p, java.util.List<String> bindingPrims) throws IOException {
        Path prims = p.root.resolve(DIR).resolve("primitives.txt");
        java.util.List<String> all = new java.util.ArrayList<>(Primitives.advertisedNames());
        all.addAll(bindingPrims);
        String text = String.join("\n", all) + "\n";
        if (!Files.exists(prims) || !Files.readString(prims).equals(text)) Files.writeString(prims, text);
        return prims;
    }

    /** Names and contents of the generated binding files, to tell whether a regeneration changed them. */
    static String bindingsFingerprint(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return "";
        StringBuilder sb = new StringBuilder();
        try (var files = Files.list(dir)) {
            for (Path f : files.sorted().toList()) {
                sb.append(f.getFileName()).append(':').append(Files.readString(f).hashCode()).append('\n');
            }
        }
        return sb.toString();
    }

    /** The dune field that runs the method-call ppx on a directory's sources. */
    static final String PPX = "(preprocess (action (run %{project_root}/" + DIR + "/ppx/ocamlj_ppx.bc -index %{project_root}/"
            + DIR + "/bindings/methods.idx %{input-file})))\n (preprocessor_deps %{project_root}/" + DIR
            + "/ppx/ocamlj_ppx.bc %{project_root}/" + DIR + "/bindings/methods.idx)";

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    static void write(Project p, java.util.List<Path> mavenJars) throws IOException {
        Path gen = p.root.resolve(DIR);
        Path jvm = gen.resolve("jvm");
        Files.createDirectories(jvm);
        Files.writeString(gen.resolve("README.md"),
                "Generated by `ocamlj deps`; do not edit. Add `" + DIR + "/` to .gitignore.\n");
        if (!p.directLibrary) Files.writeString(jvm.resolve("dune"), "; generated by ocamlj\n(library\n (name jvm)\n (wrapped false))\n");
        for (String f : new String[] {"jvm.ml", "jvm.mli"}) {
            Files.copy(Home.jvmLibrarySources().resolve(f), jvm.resolve(f), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        java.util.List<String> bindingPrims = writeBindings(p, gen.resolve("bindings"), mavenJars);
        if (p.directLibrary) {
            Files.deleteIfExists(gen.resolve("bindings/dune"));
            writePrimitives(p, bindingPrims);
            return;
        }
        // The method-call ppx (obj#!meth), a dune action preprocessor: see PPX.
        Path ppx = gen.resolve("ppx");
        Files.createDirectories(ppx);
        Path launcher = ppx.resolve("ocamlj_ppx.bc");
        Path prebuilt = Home.root().resolve("ocaml-lib/_build/ocamlj_ppx.bc");
        if (p.toolchain.bundled() && Files.isRegularFile(prebuilt)) {
            // Running via ocamlj avoids the build machine's ocamlrun path in the bytecode header.
            Files.deleteIfExists(ppx.resolve("dune"));
            Files.deleteIfExists(ppx.resolve("ocamlj_ppx.ml"));
            Files.writeString(launcher, """
                    #!/bin/sh
                    exec "$OCAMLJ" "$OCAMLJ_PPX" "$@"
                    """);
            if (!launcher.toFile().setExecutable(true)) throw new IOException("Cannot make executable: " + launcher);
        } else {
            Files.deleteIfExists(launcher);
            Files.writeString(ppx.resolve("dune"), "; generated by ocamlj\n(executable\n (name ocamlj_ppx)\n (modes byte)\n"
                    + " (flags (:standard -w -a))\n (libraries compiler-libs.common))\n");
            Files.copy(Home.root().resolve("ocaml-lib/ppx/ocamlj_ppx.ml"), ppx.resolve("ocamlj_ppx.ml"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        // The runtime's primitives plus the Java members the bindings declare as externals
        // (jvm:..., which the runtime binds by name): ocamlc links against this list (-use-prims),
        // and the .bc files start with #!.../bin/ocamlj (-use-runtime). dune runs the link step from
        // the build directory, so the paths are absolute.
        Path prims = writePrimitives(p, bindingPrims);
        Files.writeString(gen.resolve("link_flags.sexp"),
                "(-use-runtime " + quote(Home.root().resolve("bin/ocamlj").toAbsolutePath().toString())
                + " -use-prims " + quote(prims.toAbsolutePath().toString()) + ")\n");
    }
}
