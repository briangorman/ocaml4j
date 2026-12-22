package org.ocaml4j.core.compiled;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Intern;
import org.ocaml4j.core.JavaRef;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/**
 * Natdynlink for compiled programs (the stdlib's native Dynlink, compiled into jstd):
 * a plugin (.cmxs) is a jar that ocamljc -shared writes: the units' classes, ocaml/dynheader (the
 * marshalled Cmxs_format.dynheader that ocamlopt puts in a shared object's caml_plugin_header)
 * and ocaml/units.properties (unit name to class). Plugins' classes are loaded by one class
 * loader, a child of the program's, so a plugin sees the program and the plugins before it.
 */
public final class NatDynlink {
    private NatDynlink() {}

    /** The units the program links (Main sets it): name, interface CRC, implementation CRC (hex, "" if none). */
    static volatile String[] globalMap = new String[0];

    /** How many of them are initialised (Main.init counts them), for Dynlink's Check_inited. */
    static volatile int inited;

    private static final class PluginLoader extends URLClassLoader {
        PluginLoader(ClassLoader parent) {
            super("ocaml-plugins", new URL[0], parent);
        }

        void add(URL u) {
            addURL(u);
        }
    }

    private static PluginLoader loader;

    private static synchronized PluginLoader loader() {
        if (loader == null) loader = new PluginLoader(NatDynlink.class.getClassLoader());
        return loader;
    }

    private record Plugin(Path file, Properties units) {}

    /** Main's static initialiser: the program's global map (see globalMap). */
    public static void setGlobalMap(String[] map) {
        globalMap = map;
    }

    /** Project launchers keep the checksums in a resource so edits can reuse Main.class. */
    public static void loadGlobalMap(Class<?> main) {
        try (var in = main.getResourceAsStream("/ocaml/global-map")) {
            if (in == null) throw new IllegalStateException("Missing ocaml/global-map");
            setGlobalMap(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                    .lines().toArray(String[]::new));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** Main.init: n units are initialised. */
    public static void inited(int n) {
        inited = n;
    }

    @Primitive("caml_natdynlink_open")
    public static Object open(OCamlRuntime rt, Object filename, Object global) {
        Path file = Path.of(((MlString) filename).toString());
        if (!Files.isRegularFile(file)) throw MlError.failure(file + ": no such plugin");
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry h = zip.getEntry("ocaml/dynheader");
            ZipEntry u = zip.getEntry("ocaml/units.properties");
            if (h == null || u == null) throw MlError.failure(file + ": not a plugin compiled by ocamljc -shared");
            byte[] header;
            try (InputStream in = zip.getInputStream(h)) {
                header = in.readAllBytes();
            }
            Properties units = new Properties();
            try (InputStream in = zip.getInputStream(u)) {
                units.load(in);
            }
            loader().add(file.toUri().toURL());
            Object dynheader = Intern.read(header, 0, rt).value();
            return Block.of(0, new JavaRef(new Plugin(file, units)), dynheader);
        } catch (IOException e) {
            throw MlError.failure(file + ": " + e.getMessage());
        }
    }

    /**
     * Dynlink closes a plugin it rejects (OCaml 5.4+: a wrong magic number) before any of its units
     * ran. Its jar stays on the plugin class loader, which cannot drop one; no class of it was loaded.
     */
    @Primitive("caml_natdynlink_close")
    public static Object close(Object handle) {
        return Values.UNIT;
    }

    @Primitive("caml_natdynlink_register")
    public static Object register(OCamlRuntime rt, Object handle, Object symbols) {
        return Values.UNIT;
    }

    /** Runs a plugin unit's initialiser (ocamlopt: the symbol camlUNIT__entry). */
    @Primitive("caml_natdynlink_run")
    public static Object run(OCamlRuntime rt, Object handle, Object symbol) {
        String unit = ((MlString) symbol).toString();
        if (unit.equals("_shared_startup")) return Values.UNIT;
        Plugin p = (Plugin) ((JavaRef) handle).target;
        String cls = p.units().getProperty(unit);
        if (cls == null) throw MlError.failure(p.file() + ": no unit " + unit);
        try {
            Class.forName(cls, true, loader()).getMethod("init").invoke(null);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof NoClassDefFoundError missing && missing.getMessage() != null
                    && missing.getMessage().startsWith("org/ocaml4j/core/TRec$"))
                // typed record classes come with the code that uses them since layout version 1
                throw MlError.failure(p.file() + ": compiled by an older ocamljc, whose runtime had "
                        + missing.getMessage() + ": compile it again");
            throw Rt.sneaky(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw MlError.failure(p.file() + ": cannot run " + unit + ": " + e);
        }
        return Values.UNIT;
    }

    /** The program's units: a list of { name; crc_intf; crc_impl; syms } (Dynlink's global_map). */
    @Primitive("caml_natdynlink_getmap")
    public static Object getmap(OCamlRuntime rt, Object unit) {
        String[] m = globalMap;
        Object list = Values.UNIT;
        for (int i = m.length - 3; i >= 0; i -= 3) {
            Object name = MlString.of(m[i]);
            Object entry = Block.of(0, name, digest(m[i + 1]), digest(m[i + 2]), Block.of(0, name, Values.UNIT));
            list = Block.of(0, entry, list);
        }
        return list;
    }

    private static Object digest(String hex) {
        return hex.isEmpty() ? Values.UNIT : Block.of(0, new MlString(HexFormat.of().parseHex(hex)));
    }

    @Primitive("caml_natdynlink_globals_inited")
    public static Object globalsInited(OCamlRuntime rt, Object unit) {
        return (long) inited;
    }

    @Primitive("caml_natdynlink_loadsym")
    public static Object loadsym(OCamlRuntime rt, Object symbol) {
        throw MlError.failure("Dynlink.unsafe_get_global_value is not supported by compiled programs");
    }
}
