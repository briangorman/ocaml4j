package org.ocaml4j.core.prims;

import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.ocaml4j.core.Abstract;
import org.ocaml4j.core.BigArray;
import org.ocaml4j.core.Block;
import org.ocaml4j.core.Closure;
import org.ocaml4j.core.Intern;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Opcodes;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;
import org.ocaml4j.core.capi.StubLibraries;

/**
 * Bytecode Dynlink (runtime/meta.c, runtime/dynlink.c): the stdlib's Dynlink library
 * relocates a .cmo/.cma against the program's symbol table itself; the runtime provides the
 * program's sections, a growable global table and primitive table, and installs code fragments.
 */
public final class DynlinkPrims {
    private DynlinkPrims() {}

    /** Enables compressed Marshal (Compression, used by compiler-libs), as an OCaml built with zstd. */
    private static final boolean ZSTD = !"false".equals(System.getProperty("ocamlj.zstd"));

    @Primitive("caml_zstd_initialize")
    public static Object zstdInitialize(org.ocaml4j.core.OCamlRuntime rt, Object unit) {
        // -Docamlj.zstd=false: behave like an OCaml configured without zstd (the compiler then
        // writes uncompressed .cmi/.cmo files, byte-identical to such an ocamlrun's)
        if (!ZSTD) return Values.FALSE;
        rt.zstdEnabled = true;
        return Values.TRUE;
    }

    @Primitive("caml_get_global_data")
    public static Object globalData(OCamlRuntime rt, Object unit) {
        return rt.globals;
    }

    @Primitive("caml_realloc_global")
    public static Object reallocGlobal(OCamlRuntime rt, Object size) {
        rt.ensureGlobals((int) (long) (Long) size);
        return Values.UNIT;
    }

    /** caml_reify_bytecode(code, debuginfo, digest): installs a fragment; returns (bytecode, closure). */
    @Primitive("caml_reify_bytecode")
    public static Object reifyBytecode(OCamlRuntime rt, Object prog, Object debuginfo, Object digest) {
        BigArray b = (BigArray) prog;
        var data = b.data.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int words = data.capacity() / 4;
        int[] fragment = new int[words + 2];
        for (int i = 0; i < words; i++) fragment[i] = data.getInt(i * 4);
        fragment[words] = Opcodes.RETURN;
        fragment[words + 1] = 1;
        int base = rt.appendCode(fragment);
        Closure clos = Closure.single(base, new Object[0]);
        return Block.of(0, new Abstract(base), clos);
    }

    @Primitive("caml_static_release_bytecode")
    public static Object releaseBytecode(Object bc) {
        return Values.UNIT; // fragments stay; closures into them may still exist
    }

    private static Object section(OCamlRuntime rt, String name) {
        byte[] raw = rt.file.section(name);
        return raw == null ? Values.UNIT : Intern.read(raw, 0).value();
    }

    /** Directories searched for shared libraries, as ocamlrun's caml_shared_libs_path. */
    private static List<String> libraryPath(OCamlRuntime rt) {
        Set<String> dirs = new LinkedHashSet<>();
        String env = System.getenv("CAML_LD_LIBRARY_PATH");
        if (env != null) for (String d : env.split(":")) if (!d.isEmpty()) dirs.add(d);
        dirs.addAll(rt.file.sharedLibraryPaths());
        String prefix = System.getenv("OPAM_SWITCH_PREFIX");
        if (prefix != null) {
            dirs.add(prefix + "/lib/stublibs");
            dirs.add(prefix + "/lib/ocaml/stublibs");
        }
        return new ArrayList<>(dirs);
    }

    private static Object list(List<String> items) {
        Object l = Values.UNIT;
        for (int i = items.size() - 1; i >= 0; i--) l = Block.of(0, MlString.of(items.get(i)), l);
        return l;
    }

    /** (SYMB, CRCS, primitive names, shared library path): Dll.init_toplevel's view of the program. */
    @Primitive("caml_dynlink_get_bytecode_sections")
    public static Object bytecodeSections(OCamlRuntime rt, Object unit) {
        if (rt.file.section("SYMB") == null) throw MlError.failure("Dynlink: the program has no symbol table");
        return Block.of(0, section(rt, "SYMB"), section(rt, "CRCS"), list(rt.extendPrimitiveTable()),
                list(libraryPath(rt)));
    }

    @Primitive("caml_dynlink_get_current_libs")
    public static Object currentLibs(Object unit) {
        return Block.atom(0);
    }

    private record Handle(long address, String path, boolean builtIn) {}

    private record Symbol(long address, String name) {}

    @Primitive("caml_dynlink_open_lib")
    public static Object openLib(Object filename) {
        String path = ((MlString) filename).toJavaString();
        // OCaml's own libraries (unix, str, threads) are implemented by the runtime: nothing to load
        if (StubLibraries.builtIn(path)) return new Abstract(new Handle(0, path, true));
        return new Abstract(new Handle(StubLibraries.openForDynlink(path), path, false));
    }

    /**
     * The search path from ld.conf (dynlink.c caml_parse_ld_conf), used by ocamlc: the files in
     * $OCAMLLIB, $CAMLLIB and the given standard library directory, in that order, with entries
     * starting "./" or "../" (or exactly "." or "..") taken relative to the file's directory.
     */
    @Primitive("caml_dynlink_parse_ld_conf")
    public static Object parseLdConf(Object stdlib) {
        List<String> entries = new ArrayList<>();
        for (String location : new String[] {System.getenv("OCAMLLIB"), System.getenv("CAMLLIB"),
                ((MlString) stdlib).toJavaString()}) {
            if (location == null) continue;
            String root = location.replaceAll("/+$", "");
            java.nio.file.Path conf = java.nio.file.Path.of(root, "ld.conf");
            if (!java.nio.file.Files.exists(conf)) continue;
            String text;
            try {
                text = java.nio.file.Files.readString(conf, java.nio.charset.StandardCharsets.UTF_8);
            } catch (java.io.IOException e) {
                throw new org.ocaml4j.core.OCamlFatalError("cannot read loader config file " + conf, e);
            }
            int p = 0;
            while (p < text.length()) {
                int nl = text.indexOf('\n', p);
                int end = nl < 0 ? text.length() : nl;
                int q = end;
                if (nl >= 0) while (q > p && text.charAt(q - 1) == '\r') q--;
                entries.add(relativeTo(text.substring(p, q), root));
                p = nl < 0 ? text.length() : nl + 1;
            }
        }
        Object l = Values.UNIT;
        for (int i = entries.size() - 1; i >= 0; i--) {
            l = Block.of(0, MlString.of(entries.get(i)), l);
        }
        return l;
    }

    private static String relativeTo(String path, String root) {
        if (path.equals(".")) return root;
        if (path.startsWith("./")) return root + path.substring(1);
        if (path.equals("..") || path.startsWith("../")) return root + "/" + path;
        return path;
    }

    @Primitive("caml_dynlink_close_lib")
    public static Object closeLib(Object handle) {
        return Values.UNIT;
    }

    @Primitive("caml_dynlink_lookup_symbol")
    public static Object lookupSymbol(Object handle, Object name) {
        Handle h = (Handle) ((Abstract) handle).payload;
        String n = ((MlString) name).toJavaString();
        if (h.builtIn()) return Values.UNIT;
        long a = StubLibraries.symbol(h.address(), n);
        return a == 0 ? Values.UNIT : new Abstract(new Symbol(a, n));
    }

    @Primitive("caml_dynlink_add_primitive")
    public static Object addPrimitive(OCamlRuntime rt, Object symbol) {
        Symbol s = (Symbol) ((Abstract) symbol).payload;
        return (long) rt.addCPrimitive(s.name(), s.address());
    }
}
