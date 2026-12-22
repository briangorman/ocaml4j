package org.ocaml4j.tool;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** `ocamlj licenses`: the license of every component bundled into a jar. */
final class Licenses {
    private Licenses() {}

    record Entry(String component, String license) {}

    static List<Entry> collect(Lockfile lock, String opamSwitch) {
        List<Entry> out = new ArrayList<>();
        for (Path j : Home.runtimeJars()) {
            String n = j.getFileName().toString();
            String lic = n.startsWith("ocaml4j") ? "LGPL-2.1 with the ocaml4j linking exception"
                    : "Universal Permissive License 1.0 (GraalVM)";
            out.add(new Entry(n, lic));
        }
        for (Lockfile.MavenEntry e : lock.mavenFor(org.ocaml4j.core.Platform.id())) {
            out.add(new Entry(e.coords(), mavenLicense(e.coords(), 0)));
        }
        for (Lockfile.OpamEntry e : lock.opam) {
            out.add(new Entry("opam " + e.name() + "." + e.version(), Opam.license(opamSwitch, e.name())));
        }
        return out;
    }

    /** License names from a POM, following parent POMs. */
    private static String mavenLicense(String coords, int depth) {
        Path pom = MavenDeps.pom(coords);
        if (pom == null || depth > 5) return "unknown";
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document d = f.newDocumentBuilder().parse(pom.toFile());
            NodeList names = d.getElementsByTagName("license");
            List<String> found = new ArrayList<>();
            for (int i = 0; i < names.getLength(); i++) {
                NodeList n = ((Element) names.item(i)).getElementsByTagName("name");
                if (n.getLength() > 0) found.add(n.item(0).getTextContent().strip());
            }
            if (!found.isEmpty()) return String.join(" OR ", found);
            NodeList parents = d.getElementsByTagName("parent");
            if (parents.getLength() > 0) {
                Element parent = (Element) parents.item(0);
                String g = text(parent, "groupId");
                String a = text(parent, "artifactId");
                String v = text(parent, "version");
                if (g != null && a != null && v != null) return mavenLicense(g + ":" + a + ":pom:" + v, depth + 1);
            }
            return "unknown";
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String text(Element e, String tag) {
        NodeList n = e.getElementsByTagName(tag);
        return n.getLength() > 0 ? n.item(0).getTextContent().strip() : null;
    }

    private static final List<String> COPYLEFT = List.of("GPL", "AGPL", "EUPL", "MPL", "EPL", "CDDL");

    /**
     * Native libraries the bundled C stubs link against (libgmp, libz, libpcre2, ...): they are
     * not in the jar and must exist on the machine that runs it, like opam's depexts.
     */
    static List<String> nativeLibraries(Lockfile lock, String opamSwitch) {
        List<String> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        List<java.nio.file.Path> dirs = new ArrayList<>();
        dirs.add(Opam.stublibs(opamSwitch));
        String env = System.getenv("CAML_LD_LIBRARY_PATH");
        if (env != null) for (String d : env.split(":")) if (!d.isEmpty()) dirs.add(java.nio.file.Path.of(d));
        for (Lockfile.StublibEntry e : lock.stublibsFor(org.ocaml4j.core.Platform.id())) {
            java.nio.file.Path file = null;
            for (java.nio.file.Path d : dirs) {
                java.nio.file.Path f = d.resolve(e.name() + ".so");
                if (java.nio.file.Files.isRegularFile(f)) {
                    file = f;
                    break;
                }
            }
            if (file == null) continue;
            boolean macos = org.ocaml4j.core.Platform.MACOS;
            // macOS has no ldd: otool -L lists the file itself, then "PATH (compatibility version ...)"
            Exec.Result r = Exec.capture(null, macos ? List.of("otool", "-L", file.toString()) : List.of("ldd", file.toString()));
            if (r.status() != 0) continue;
            List<String> libs = new ArrayList<>();
            for (String line : r.output().lines().toList()) {
                if (macos) {
                    String s = line.strip();
                    int paren = s.indexOf(" (");
                    if (s.endsWith(":") || paren < 0) continue;
                    String path = s.substring(0, paren);
                    String name = path.substring(path.lastIndexOf('/') + 1);
                    // the library's own install name comes first (./dllzarith.so)
                    if (name.equals(file.getFileName().toString())) continue;
                    if (!GLIBC.contains(name) && !libs.contains(name)) libs.add(name);
                    continue;
                }
                String s = line.strip();
                int arrow = s.indexOf(" => ");
                String soname = arrow > 0 ? s.substring(0, arrow).strip()
                        : s.startsWith("/") ? s.substring(s.lastIndexOf('/') + 1) : "";
                int addr = soname.indexOf(" (0x");
                if (addr > 0) soname = soname.substring(0, addr);
                if (soname.isEmpty() || GLIBC.contains(soname)) continue;
                if (libs.contains(soname)) continue;
                libs.add(soname);
            }
            for (String lib : libs) {
                if (seen.add(e.name() + " " + lib)) out.add(e.name() + ": " + lib);
            }
        }
        return out;
    }

    /** Libraries every Linux/macOS system has; the jar does not provide them either. */
    private static final java.util.Set<String> GLIBC = java.util.Set.of("libc.so.6", "libm.so.6", "libpthread.so.0",
            "libdl.so.2", "librt.so.1", "libresolv.so.2", "ld-linux-x86-64.so.2", "ld-linux-aarch64.so.1",
            "libSystem.B.dylib", "libc++.1.dylib", "libobjc.A.dylib");

    static String report(List<Entry> entries) {
        return report(entries, List.of());
    }

    static String report(List<Entry> entries, List<String> nativeLibraries) {
        StringBuilder sb = new StringBuilder("Components bundled by ocamlj and their licenses\n\n");
        for (Entry e : entries) {
            sb.append(String.format("%-70s %s%n", e.component(), e.license()));
        }
        if (!nativeLibraries.isEmpty()) {
            sb.append("\nNative libraries required at run time by the C stubs")
                    .append(" (install them on the target machine, like opam depexts):\n");
            for (String n : nativeLibraries) sb.append("  ").append(n).append('\n');
        }
        List<String> warn = new ArrayList<>();
        for (Entry e : entries) {
            String l = e.license().toUpperCase();
            boolean copyleft = COPYLEFT.stream().anyMatch(l::contains) && !l.contains("LGPL")
                    && !e.component().startsWith("ocaml4j");
            if (copyleft || l.equals("UNKNOWN")) warn.add(e.component() + " (" + e.license() + ")");
        }
        if (!warn.isEmpty()) {
            sb.append("\nReview before distributing (copyleft or unknown license):\n");
            for (String w : warn) sb.append("  ").append(w).append('\n');
        }
        return sb.toString();
    }
}
