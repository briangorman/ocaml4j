package org.ocaml4j.tool;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Drives opam for a project's [opam] dependencies. Packages
 * are installed into a dedicated switch (default "ocamlj-5.5.2"), created on
 * first use with --no-switch so the user's current switch never changes.
 */
final class Opam {
    private Opam() {}

    static void requireOpam() {
        if (Exec.capture(null, List.of("opam", "--version")).status() != 0) {
            throw new ToolException("opam is not installed; it is needed to build OCaml projects (see README)");
        }
    }

    static boolean switchExists(String name) {
        // a named switch is a directory of opam's root: no need to start opam (about 0.3 s) to see it
        if (namedSwitch(name) != null) return true;
        String out = Exec.check(null, List.of("opam", "switch", "list", "--short", "--color=never"), "opam switch list");
        return out.lines().map(String::strip).anyMatch(name::equals);
    }

    static void ensureSwitch(String name) {
        requireOpam();
        if (switchExists(name)) return;
        Log.info("creating opam switch " + name + " (OCaml " + Project.OCAML_VERSION
                + "); this compiles OCaml and takes a few minutes, once");
        int st = Exec.inherit(null, List.of("opam", "switch", "create", name,
                "ocaml-base-compiler." + Project.OCAML_VERSION, "--no-switch", "-y"));
        if (st != 0) throw new ToolException("opam switch create " + name + " failed");
    }

    /** Installs packages ("*" or "latest" means any version) plus dune. */
    static void install(String sw, Map<String, String> packages) {
        List<String> cmd = new ArrayList<>(List.of("opam", "install", "--switch=" + sw, "-y", "dune"));
        for (var e : packages.entrySet()) {
            String v = e.getValue();
            cmd.add(v.equals("*") || v.equals("latest") ? e.getKey() : e.getKey() + "." + v);
        }
        Log.info("installing opam packages into switch " + sw + ": " + String.join(" ", cmd.subList(5, cmd.size())));
        int st = Exec.inherit(null, cmd);
        if (st != 0) throw new ToolException("opam install failed");
    }

    /**
     * Rebuilds packages so that their typed trees (.cmt files) exist for ocamljc:
     * packages not built by dune install none. OCAMLPARAM adds -bin-annot to every compiler run
     * whatever the build system; the build directories are kept, where Compiled finds the .cmt
     * files. The interfaces are rebuilt from the same sources, so their CRCs do not change.
     */
    static void reinstallWithTypedTrees(String sw, java.util.Collection<String> packages) {
        List<String> cmd = new ArrayList<>(List.of("opam", "reinstall", "--switch=" + sw, "-y", "--keep-build-dir"));
        cmd.addAll(packages);
        Log.info("rebuilding opam packages with typed trees for the compiled backend (once): " + String.join(" ", packages));
        int st = Exec.inherit(null, cmd, Map.of("OCAMLPARAM", "_,bin-annot=1"));
        if (st != 0) throw new ToolException("opam reinstall failed");
    }

    /** Installed versions in the switch, by package name. */
    static Map<String, String> installed(String sw) {
        // opam list takes about 0.6 s, the most of a rebuild after an edit: its answer is kept, keyed by
        // the switch's package directories (opam adds, renames or removes an entry in each on every
        // install, upgrade or removal, which changes the directory's modification time)
        Path stampFile = null;
        String stamp = null;
        try {
            Path meta = switchPrefix(sw).resolve(".opam-switch");
            Path pkgs = meta.resolve("packages"), inst = meta.resolve("install");
            if (Files.isDirectory(pkgs) && Files.isDirectory(inst)) {
                String xdg = System.getenv("XDG_CACHE_HOME");
                Path base = xdg != null && !xdg.isEmpty() ? Path.of(xdg) : Path.of(System.getProperty("user.home"), ".cache");
                stampFile = base.resolve("ocamlj/opam").resolve(sw.replaceAll("[^A-Za-z0-9._-]", "_") + ".installed");
                stamp = "# " + meta + " " + Files.getLastModifiedTime(pkgs).toMillis() + " "
                        + Files.getLastModifiedTime(inst).toMillis() + " " + Files.getLastModifiedTime(meta).toMillis();
                if (Files.exists(stampFile)) {
                    List<String> lines = Files.readAllLines(stampFile);
                    if (!lines.isEmpty() && lines.get(0).equals(stamp)) return parseInstalled(String.join("\n", lines.subList(1, lines.size())));
                }
            }
        } catch (java.io.IOException | ToolException e) {
            stampFile = null; // opam list, uncached
        }
        // --color=never: OPAMCOLOR=always (CI) would wrap the names in escape codes
        String out = Exec.check(null, List.of("opam", "list", "--switch=" + sw, "--installed", "--short", "--color=never",
                "--columns=name,version"), "opam list");
        if (stampFile != null) {
            try {
                Files.createDirectories(stampFile.getParent());
                Path tmp = Files.createTempFile(stampFile.getParent(), "installed", ".tmp");
                Files.writeString(tmp, stamp + "\n" + out);
                Files.move(tmp, stampFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.io.IOException e) {
                // no cache: the next run asks opam again
            }
        }
        return parseInstalled(out);
    }

    private static Map<String, String> parseInstalled(String out) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : out.lines().toList()) {
            String[] p = line.strip().split("\\s+");
            if (p.length == 2) m.put(p[0], p[1]);
        }
        return m;
    }

    static String license(String sw, String pkg) {
        Exec.Result r = Exec.capture(null, List.of("opam", "show", "--switch=" + sw, "--color=never", "-f", "license", pkg));
        return r.status() == 0 ? r.output().strip().replace("\"", "") : "unknown";
    }

    /** opam exec --switch=sw -- cmd... */
    static List<String> exec(String sw, List<String> cmd) {
        List<String> out = new ArrayList<>(List.of("opam", "exec", "--switch=" + sw, "--"));
        out.addAll(cmd);
        return out;
    }

    private static final Map<String, Path> prefixes = new java.util.concurrent.ConcurrentHashMap<>();

    static Path switchPrefix(String sw) {
        return prefixes.computeIfAbsent(sw, s -> {
            // a named switch's prefix is its directory in opam's root (as switchExists)
            Path named = namedSwitch(s);
            if (named != null) return named;
            return Path.of(Exec.check(null, List.of("opam", "var", "--switch=" + s, "--color=never", "prefix"), "opam var").strip());
        });
    }

    /** The directory of a named switch in opam's root, if there is one. */
    private static Path namedSwitch(String name) {
        if (!name.matches("[A-Za-z0-9._+-]+")) return null;
        String r = System.getenv("OPAMROOT");
        Path root = r != null && !r.isEmpty() ? Path.of(r) : Path.of(System.getProperty("user.home"), ".opam");
        Path dir = root.resolve(name);
        return Files.isRegularFile(dir.resolve(".opam-switch/switch-config")) ? dir : null;
    }

    /** Where opam puts the C stub libraries of installed packages (dll*.so). */
    static Path stublibs(String sw) {
        return switchPrefix(sw).resolve("lib/stublibs");
    }
}
