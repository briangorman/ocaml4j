package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.ocaml4j.core.BytecodeFile;
import org.ocaml4j.core.Platform;
import org.ocaml4j.core.capi.StubLibraries;

/**
 * The C stub libraries a built program needs (its DLLS section), found in the
 * project's opam switch like ocamlrun finds them.
 * Used to record checksums in ocamlj.lock, to bundle them into jars, and to
 * report the native libraries they require.
 */
final class Stubs {
    private Stubs() {}

    record Found(String name, String sha256, Path path) {}

    /** Directories searched, in ocamlrun's order plus the runtime's own overrides. */
    static List<Path> searchPath(Project p, List<Path> programs) {
        Set<Path> dirs = new LinkedHashSet<>();
        String env = System.getenv("CAML_LD_LIBRARY_PATH");
        if (env != null) for (String d : env.split(":")) if (!d.isEmpty()) dirs.add(Path.of(d));
        for (Path program : programs) {
            try {
                for (String d : BytecodeFile.read(program).sharedLibraryPaths()) if (!d.isEmpty()) dirs.add(Path.of(d));
            } catch (IOException | RuntimeException e) {
                throw new ToolException("cannot read " + program + ": " + e.getMessage());
            }
        }
        String stubs = System.getenv("OCAMLJ_STUBLIBS");
        if (stubs != null) for (String d : stubs.split(":")) if (!d.isEmpty()) dirs.add(Path.of(d));
        dirs.add(Opam.switchPrefix(p.opamSwitch).resolve("lib/stublibs"));
        return new ArrayList<>(dirs);
    }

    /** The dll names in the programs' DLLS sections, excluding OCaml's built-in libraries. */
    static List<String> names(List<Path> programs) {
        Set<String> out = new LinkedHashSet<>();
        for (Path program : programs) {
            if (!Files.exists(program)) continue;
            try {
                for (String name : BytecodeFile.read(program).sharedLibraries()) {
                    if (!StubLibraries.isBuiltIn(name)) out.add(name);
                }
            } catch (IOException e) {
                throw new ToolException("cannot read " + program + ": " + e.getMessage());
            }
        }
        List<String> sorted = new ArrayList<>(out);
        sorted.sort(String::compareTo);
        return sorted;
    }

    static Path find(Project p, List<Path> programs, String name) {
        String file = name.endsWith(".so") ? name : name + ".so";
        for (Path dir : searchPath(p, programs)) {
            Path f = dir.resolve(file);
            if (Files.isRegularFile(f)) return f;
        }
        return null;
    }

    /**
     * Resolves the programs' stub libraries and hashes them. When {@code verify} is set, a
     * library whose checksum differs from the lockfile fails the build: run `ocamlj deps --update`.
     */
    static List<Found> collect(Project p, List<Path> programs, Lockfile lock, boolean verify) {
        Map<String, String> locked = new LinkedHashMap<>();
        if (lock != null) for (Lockfile.StublibEntry e : lock.stublibsFor(Platform.id())) locked.put(e.name(), e.sha256());
        List<Found> out = new ArrayList<>();
        List<Path> existing = programs.stream().filter(Files::exists).toList();
        for (String name : names(programs)) {
            if (JavaStubs.replaced(p, name)) continue; // c-libs = "java": not loaded, bundled or locked
            Path f = find(p, existing, name);
            if (f == null) {
                throw new ToolException("cannot find C stub library " + name + ".so (searched "
                        + String.join(":", searchPath(p, existing).stream().map(Path::toString).toList())
                        + "); install the opam package in switch " + p.opamSwitch
                        + " or set CAML_LD_LIBRARY_PATH");
            }
            String sha = sha256(f);
            String want = locked.get(name);
            if (verify && want != null && !want.equals(sha)) {
                throw new ToolException("C stub library " + f + " changed since ocamlj.lock ("
                        + want.substring(0, 12) + " -> " + sha.substring(0, 12) + "); run 'ocamlj deps --update'");
            }
            out.add(new Found(name, sha, f));
        }
        return out;
    }

    /** The lockfile entries for resolved stub libraries. */
    static List<Lockfile.StublibEntry> entries(List<Found> found) {
        List<Lockfile.StublibEntry> out = new ArrayList<>();
        for (Found f : found) out.add(new Lockfile.StublibEntry(f.name(), f.sha256(), Platform.id()));
        return out;
    }

    static String sha256(Path file) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new ToolException("cannot hash " + file + ": " + e.getMessage());
        }
    }
}
