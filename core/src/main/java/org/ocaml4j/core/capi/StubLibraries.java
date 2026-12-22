package org.ocaml4j.core.capi;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.ocaml4j.core.OCamlFatalError;

/**
 * The C stub libraries a program needs (the DLLS section, e.g. "dllzarith"),
 * opened through the C API bridge. Search order, as for ocamlrun: the
 * CAML_LD_LIBRARY_PATH environment variable, the DLPT section, then the
 * stublibs directory of the opam switch (OCAMLJ_STUBLIBS, or OPAM_SWITCH_PREFIX).
 * Jars built by `ocamlj jar`/`uberjar` carry the libraries as resources under
 * org/ocaml4j/stublibs/; they are extracted to a cache directory and loaded
 * from there.
 */
public final class StubLibraries {
    private static final String RESOURCE_DIR = "org/ocaml4j/stublibs";
    private final List<MemorySegment> handles = new ArrayList<>();
    private final List<String> loaded = new ArrayList<>();
    /** A primitive in a stub library: the bridge it runs in and its address. */
    public record CFunction(Bridge bridge, long fn) {}

    private static final Set<String> BUILT_IN = Set.of("dllunixbyt", "dllunix", "dllcamlstrbyt", "dllcamlstr",
            "dllthreads", "dllthreadsbyt", "dllcamlruntime_eventsbyt", "dllcamlruntime_events");

    private StubLibraries() {}

    /** OCaml's own libraries (unix, str, threads, runtime_events) are implemented by the runtime itself. */
    public static boolean isBuiltIn(String name) {
        return BUILT_IN.contains(unsuffixed(name.replace(".so", "")));
    }

    public static StubLibraries open(List<String> names, List<String> dlpt) {
        StubLibraries s = new StubLibraries();
        if (names.isEmpty()) return s;
        if (names.stream().allMatch(StubLibraries::isBuiltIn)) return s;
        CApi c = CApi.get();
        Set<String> dirs = new LinkedHashSet<>();
        addPath(dirs, System.getenv("CAML_LD_LIBRARY_PATH"));
        dirs.addAll(dlpt);
        addPath(dirs, System.getProperty("ocamlj.stublibs"));
        addPath(dirs, System.getenv("OCAMLJ_STUBLIBS"));
        String prefix = System.getenv("OPAM_SWITCH_PREFIX");
        if (prefix != null) dirs.add(prefix + "/lib/stublibs");
        for (String name : names) {
            if (isBuiltIn(name)) continue;
            String file = name.endsWith(".so") ? name : name + ".so";
            Path found = null;
            for (String d : dirs) {
                Path p = Path.of(d, file);
                if (Files.exists(p)) {
                    found = p;
                    break;
                }
            }
            if (found == null && !unsuffixed(name.replace(".so", "")).equals(name.replace(".so", ""))) {
                // A -dllib-suffixed library: the -HOST-ID of the ocamlrun that built it need not be
                // the one this runtime guesses (macOS hosts carry the Darwin release, and the ID
                // varies with configure options), so take any build of the same library.
                found = suffixedVariant(dirs, unsuffixed(name.replace(".so", "")));
            }
            if (found == null) found = extract(file);
            if (found == null) {
                throw new OCamlFatalError("cannot find shared library " + file + " (searched: " + String.join(":", dirs)
                        + "; set CAML_LD_LIBRARY_PATH to the opam switch's lib/stublibs)");
            }
            s.handles.add(c.open(found.toString()));
            s.loaded.add(found.toString());
        }
        return s;
    }

    /** The first BASE-HOST-ID.so in the search directories, whatever its HOST and ID. */
    private static Path suffixedVariant(Set<String> dirs, String base) {
        for (String d : dirs) {
            try (var files = Files.list(Path.of(d))) {
                var hit = files.filter(f -> {
                    String n = f.getFileName().toString();
                    return n.startsWith(base + "-") && n.endsWith(".so") && unsuffixed(n.replace(".so", "")).equals(base);
                }).sorted().findFirst();
                if (hit.isPresent()) return hit.get();
            } catch (IOException | java.nio.file.InvalidPathException e) {
                // not a directory: keep looking
            }
        }
        return null;
    }

    /** A stub library bundled into the jar, extracted next to the C API bridge in the cache. */
    private static Path extract(String file) {
        for (String resource : List.of("/" + RESOURCE_DIR + "/" + platform() + "/" + file, "/" + RESOURCE_DIR + "/" + file)) {
            try (InputStream in = StubLibraries.class.getResourceAsStream(resource)) {
                if (in == null) continue;
                byte[] bytes = in.readAllBytes();
                String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
                        .substring(0, 16);
                Path dir = Path.of(System.getProperty("user.home"), ".cache", "ocaml4j", "stublibs", hash);
                Path lib = dir.resolve(file);
                if (!Files.exists(lib)) {
                    Files.createDirectories(dir);
                    Path tmp = Files.createTempFile(dir, "lib", ".so");
                    Files.write(tmp, bytes);
                    Files.move(tmp, lib, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                }
                return lib;
            } catch (IOException | java.security.NoSuchAlgorithmException e) {
                throw new OCamlFatalError("cannot extract stub library " + file + ": " + e);
            }
        }
        return null;
    }

    /** The jar layout platform directory, matching the C API bridge (linux-x86_64, ...). */
    private static String platform() {
        return org.ocaml4j.core.Platform.id();
    }

    private static void addPath(Set<String> dirs, String path) {
        if (path == null || path.isEmpty()) return;
        for (String d : path.split(":")) if (!d.isEmpty()) dirs.add(d);
    }

    /** A primitive of the program's stub libraries, or null. */
    public CFunction find(String name) {
        if (handles.isEmpty()) return null;
        CApi c = CApi.get();
        for (MemorySegment h : handles) {
            long a = c.lookup(h, name);
            if (a != 0) return new CFunction(c, a);
        }
        return null;
    }

    /** Opens a stub library for Dynlink (caml_dynlink_open_lib); returns its handle address. */
    public static long openForDynlink(String path) {
        return CApi.get().open(path).address();
    }

    /** A symbol of a library opened by openForDynlink, or 0. */
    public static long symbol(long handle, String name) {
        return CApi.get().lookup(java.lang.foreign.MemorySegment.ofAddress(handle), name);
    }

    /** Whether a library name (dllunixbyt.so, ...) is one of OCaml's own, implemented by the runtime. */
    public static boolean builtIn(String nameOrPath) {
        String base = java.nio.file.Path.of(nameOrPath).getFileName().toString().replace(".so", "");
        return BUILT_IN.contains(unsuffixed(base));
    }

    /** A library name without the -HOST-ID suffix of OCaml 5.4+ (dllunixbyt-x86_64-pc-linux-gnu-a104). */
    private static String unsuffixed(String base) {
        return base.replaceFirst("-[A-Za-z0-9_.]+(-[A-Za-z0-9_.]+)*-[0-9a-f]{4}$", "");
    }

    public List<String> loaded() {
        return loaded;
    }

    static long shimSymbol(String name) {
        CApi c = CApi.get();
        long a = c.lookup(c.shim, name);
        if (a == 0) throw new OCamlFatalError("C API bridge: missing symbol " + name);
        return a;
    }
}
