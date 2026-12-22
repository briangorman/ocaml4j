package org.ocaml4j.core;

import java.util.Set;

/**
 * How C primitives of opam packages are provided,
 * from system properties set by the launcher, the project tool or JarMain:
 * <ul>
 * <li>{@code ocamlj.cLibs} = {@code native} (default: the packages' own stubs through the C API
 *     bridge) or {@code java} (user-provided Java stubs only; no native library is loaded);
 * <li>{@code ocamlj.javaStubLibraries}: comma-separated stub libraries (e.g. {@code dllzarith})
 *     replaced by Java stubs while the others stay native (per-package {@code [c-libs]} overrides).
 * </ul>
 * Whenever Java stubs replace C code, a primitive with no implementation raises Failure when called.
 */
public final class CLibs {
    private CLibs() {}

    public static boolean allJava() {
        return "java".equals(System.getProperty("ocamlj.cLibs"));
    }

    private static Set<String> replaced() {
        String s = System.getProperty("ocamlj.javaStubLibraries", "");
        return s.isBlank() ? Set.of() : Set.of(s.split(","));
    }

    public static boolean replacedByJava(String library) {
        return replaced().contains(library.replace(".so", ""));
    }

    public static boolean javaStubsUsed() {
        return allJava() || !replaced().isEmpty();
    }
}
