package org.ocaml4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.ocaml4j.core.capi.StubLibraries;

/** The DLLS section of OCaml 5.4+ executables: ':' plain names, '-' names with the runtime's -HOST-ID. */
class SharedLibraryNamesTest {
    @Test
    void decodesPrefixes() {
        BytecodeFile f = BytecodeFile.synthetic(Block.atom(0),
                List.of(":dllbigstringaf_stubs", "-dllunixbyt", "dllzarith"), List.of());
        assertEquals(List.of("dllbigstringaf_stubs", "dllunixbyt" + BytecodeFile.RUNTIME_SUFFIX, "dllzarith"),
                f.sharedLibraries());
    }

    @Test
    void suffixedDistributionLibrariesAreBuiltIn() {
        assertTrue(StubLibraries.builtIn("/opam/lib/ocaml/stublibs/dllunixbyt-x86_64-pc-linux-gnu-a104.so"));
        assertTrue(StubLibraries.isBuiltIn("dllthreads" + BytecodeFile.RUNTIME_SUFFIX));
        assertTrue(StubLibraries.isBuiltIn("dllcamlstrbyt.so"));
        assertFalse(StubLibraries.isBuiltIn("dllbigstringaf_stubs"));
    }
}
