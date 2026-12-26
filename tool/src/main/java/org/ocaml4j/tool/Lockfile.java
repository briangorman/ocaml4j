package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

/**
 * ocamlj.lock: exact versions and checksums of every dependency, so builds are
 * reproducible. Written by `ocamlj deps`; used by every
 * other command; refreshed by `ocamlj deps --update`.
 *
 * <p>Stub libraries (the dll*.so files named in the program's DLLS section) are
 * recorded with their SHA-256 once the program has been built, so a jar can never
 * silently bundle a different binary than the one that was tested (M6).
 */
public final class Lockfile {
    /**
     * A resolved Maven artifact. Resolution can depend on the platform (OpenJFX's POMs pick
     * javafx-graphics:linux or :mac-aarch64 with OS-activated profiles): an artifact that only some
     * of the lock's platforms resolve names its platform; {@code platform} is null for the others.
     */
    public record MavenEntry(String coords, String sha256, String platform) {
        public MavenEntry(String coords, String sha256) {
            this(coords, sha256, null);
        }
    }

    public record OpamEntry(String name, String version) {}

    /**
     * A C stub library built in the opam switch, on one platform (core Platform.id(): linux-x86_64,
     * macos-aarch64, ...). Its bytes differ per platform, so each platform has its own entries;
     * entries written before the field existed are Linux x86_64's.
     */
    public record StublibEntry(String name, String sha256, String platform) {}

    /** The platform of lockfiles written before platforms were recorded. */
    static final String LEGACY_STUBLIB_PLATFORM = "linux-x86_64";

    public final String ocaml;
    public final String runtime;
    /** The platforms the Maven dependencies were resolved on (lockfiles without the field: Linux x86_64). */
    public final List<String> platforms;
    public final List<MavenEntry> maven;
    /** Direct coordinates distinguish a removed dependency from a transitive one in the lock. */
    final List<String> mavenRoots;
    public final List<OpamEntry> opam;
    public final List<StublibEntry> stublibs;

    public Lockfile(String ocaml, String runtime, List<String> platforms, List<MavenEntry> maven,
                    List<OpamEntry> opam, List<StublibEntry> stublibs) {
        this(ocaml, runtime, platforms, maven, opam, stublibs, null);
    }

    Lockfile(String ocaml, String runtime, List<String> platforms, List<MavenEntry> maven,
             List<OpamEntry> opam, List<StublibEntry> stublibs, List<String> mavenRoots) {
        this.mavenRoots = mavenRoots;
        this.ocaml = ocaml;
        this.runtime = runtime;
        this.platforms = platforms;
        this.maven = maven;
        this.opam = opam;
        this.stublibs = stublibs;
    }

    /** A copy with a different stub-library list (the dependency lists are unchanged). */
    public Lockfile withStublibs(List<StublibEntry> entries) {
        return new Lockfile(ocaml, runtime, platforms, maven, opam, entries, mavenRoots);
    }

    /** The Maven artifacts of one platform: the shared ones and its own. */
    public List<MavenEntry> mavenFor(String platform) {
        return maven.stream().filter(e -> e.platform() == null || e.platform().equals(platform)).toList();
    }

    /**
     * A copy that also records {@code resolved}, the Maven artifacts {@code platform} resolves (the
     * same requests): artifacts every platform resolves stay shared, the others name their platform.
     */
    public Lockfile withMavenFor(String platform, List<MavenEntry> resolved) {
        java.util.function.Function<MavenEntry, String> key = e -> e.coords() + " " + e.sha256();
        java.util.Set<String> here = new java.util.HashSet<>();
        for (MavenEntry e : resolved) here.add(key.apply(e));
        java.util.Set<String> shared = new java.util.HashSet<>();
        List<MavenEntry> out = new ArrayList<>();
        List<MavenEntry> specific = new ArrayList<>();
        for (MavenEntry e : maven) {
            if (e.platform() != null) {
                if (!e.platform().equals(platform)) specific.add(e);
            } else if (here.contains(key.apply(e))) {
                out.add(e);
                shared.add(key.apply(e));
            } else {
                for (String q : platforms) if (!q.equals(platform)) specific.add(new MavenEntry(e.coords(), e.sha256(), q));
            }
        }
        for (MavenEntry e : resolved) {
            if (!shared.contains(key.apply(e))) specific.add(new MavenEntry(e.coords(), e.sha256(), platform));
        }
        specific.sort(java.util.Comparator.comparing(MavenEntry::coords).thenComparing(MavenEntry::platform));
        out.addAll(specific);
        List<String> ps = new ArrayList<>(platforms);
        if (!ps.contains(platform)) ps.add(platform);
        ps.sort(String::compareTo);
        return new Lockfile(ocaml, runtime, ps, out, opam, stublibs, mavenRoots);
    }

    /** The stub libraries recorded for one platform. */
    public List<StublibEntry> stublibsFor(String platform) {
        return stublibs.stream().filter(e -> e.platform().equals(platform)).toList();
    }

    /**
     * A copy whose entries for {@code platform} are {@code entries}; the other platforms' are kept.
     * Sorted by name, then platform, so that builds on different platforms do not reorder the file.
     */
    public Lockfile withStublibsFor(String platform, List<StublibEntry> entries) {
        List<StublibEntry> all = new ArrayList<>(stublibs.stream().filter(e -> !e.platform().equals(platform)).toList());
        all.addAll(entries);
        all.sort(java.util.Comparator.comparing(StublibEntry::name).thenComparing(StublibEntry::platform));
        return withStublibs(all);
    }

    public static Lockfile read(Path file) throws IOException {
        if (!Files.exists(file)) return null;
        TomlParseResult t = Toml.parse(file);
        if (t.hasErrors()) throw new ToolException(file.getFileName() + ": " + t.errors().get(0));
        List<MavenEntry> maven = new ArrayList<>();
        TomlArray m = t.getArray("maven");
        for (int i = 0; m != null && i < m.size(); i++) {
            TomlTable e = m.getTable(i);
            maven.add(new MavenEntry(e.getString("coords"), e.getString("sha256"), e.getString("platform")));
        }
        List<OpamEntry> opam = new ArrayList<>();
        TomlArray o = t.getArray("opam");
        for (int i = 0; o != null && i < o.size(); i++) {
            TomlTable e = o.getTable(i);
            opam.add(new OpamEntry(e.getString("name"), e.getString("version")));
        }
        List<StublibEntry> stublibs = new ArrayList<>();
        TomlArray s = t.getArray("stublib");
        for (int i = 0; s != null && i < s.size(); i++) {
            TomlTable e = s.getTable(i);
            String platform = e.getString("platform");
            stublibs.add(new StublibEntry(e.getString("name"), e.getString("sha256"),
                    platform == null ? LEGACY_STUBLIB_PLATFORM : platform));
        }
        List<String> platforms = new ArrayList<>();
        TomlArray ps = t.getArray("lock.platforms");
        for (int i = 0; ps != null && i < ps.size(); i++) platforms.add(ps.getString(i));
        if (platforms.isEmpty()) platforms.add(LEGACY_STUBLIB_PLATFORM);
        TomlArray roots = t.getArray("lock.maven_roots");
        List<String> requests = roots == null ? null : new ArrayList<>();
        if (roots != null) for (int i = 0; i < roots.size(); i++) requests.add(roots.getString(i));
        return new Lockfile(t.getString("lock.ocaml"), t.getString("lock.runtime"), platforms, maven, opam, stublibs, requests);
    }

    public void write(Path file) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# Generated by `ocamlj deps`. Do not edit; run `ocamlj deps --update` to refresh.\n\n");
        sb.append("[lock]\n");
        sb.append("ocaml = \"").append(ocaml).append("\"\n");
        sb.append("runtime = \"").append(runtime).append("\"\n");
        sb.append("platforms = [").append(String.join(", ", platforms.stream().map(q -> "\"" + q + "\"").toList()))
                .append("]\n");
        if (mavenRoots != null && !mavenRoots.isEmpty()) {
            sb.append("maven_roots = [").append(String.join(", ", mavenRoots.stream()
                    .map(q -> "\"" + q + "\"").toList())).append("]\n");
        }
        for (MavenEntry e : maven) {
            sb.append("\n[[maven]]\ncoords = \"").append(e.coords()).append("\"\n");
            if (e.platform() != null) sb.append("platform = \"").append(e.platform()).append("\"\n");
            if (e.sha256() != null) sb.append("sha256 = \"").append(e.sha256()).append("\"\n"); // none for a SNAPSHOT
        }
        for (OpamEntry e : opam) {
            sb.append("\n[[opam]]\nname = \"").append(e.name()).append("\"\nversion = \"").append(e.version())
                    .append("\"\n");
        }
        for (StublibEntry e : stublibs) {
            sb.append("\n[[stublib]]\nname = \"").append(e.name()).append("\"\nplatform = \"").append(e.platform())
                    .append("\"\nsha256 = \"").append(e.sha256()).append("\"\n");
        }
        Files.writeString(file, sb.toString());
    }
}
