package org.ocaml4j.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A bytecode executable produced by ocamlc: a sequence of sections followed by a
 * section table and a trailer (runtime/caml/exec.h).
 *
 * <pre>
 *   [optional #! header] [section data ...] [table: (name[4], length u32be)*]
 *   [num_sections u32be] [magic "Caml1999X0nn" (12 bytes)]
 * </pre>
 */
public final class BytecodeFile {
    public static final String MAGIC_PREFIX = "Caml1999X";
    /** The exec magic number of OCaml 5.5. */
    public static final String SUPPORTED_MAGIC = "Caml1999X037";

    private static final int TRAILER_SIZE = 16;

    public final String magic;
    private final Map<String, byte[]> sections;

    private BytecodeFile(String magic, Map<String, byte[]> sections) {
        this.magic = magic;
        this.sections = sections;
    }

    /** Global data of a file made by {@link #synthetic}, else null. */
    private Block syntheticData;

    /**
     * A file with no code and the given global data: the runtime of a program compiled to JVM
     * classes (M15), which uses the runtime's primitives and the global data's predefined
     * exceptions but has no bytecode.
     */
    public static BytecodeFile synthetic(Block globalData) {
        return synthetic(globalData, List.of(), List.of());
    }

    /** A synthetic file whose program uses these C stub libraries (DLLS) found in these directories (DLPT). */
    public static BytecodeFile synthetic(Block globalData, List<String> dlls, List<String> dlpt) {
        Map<String, byte[]> sections = new LinkedHashMap<>();
        sections.put("CODE", new byte[0]);
        sections.put("PRIM", new byte[0]);
        if (!dlls.isEmpty()) sections.put("DLLS", nulTerminated(dlls));
        if (!dlpt.isEmpty()) sections.put("DLPT", nulTerminated(dlpt));
        BytecodeFile f = new BytecodeFile(SUPPORTED_MAGIC, sections);
        f.syntheticData = globalData;
        return f;
    }

    public static BytecodeFile read(Path path) throws IOException {
        return parse(Files.readAllBytes(path));
    }

    public static BytecodeFile parse(byte[] data) {
        if (data.length < TRAILER_SIZE) {
            throw new OCamlFatalError("not a bytecode executable (file too short)");
        }
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        String magic = new String(data, data.length - 12, 12, StandardCharsets.ISO_8859_1);
        if (!magic.startsWith(MAGIC_PREFIX)) {
            throw new OCamlFatalError("not a bytecode executable (bad magic number)");
        }
        if (!magic.equals(SUPPORTED_MAGIC)) {
            throw new OCamlFatalError("unsupported bytecode version " + magic
                    + " (this runtime supports " + SUPPORTED_MAGIC + ", OCaml 5.5)");
        }
        int numSections = buf.getInt(data.length - TRAILER_SIZE);
        int tableStart = data.length - TRAILER_SIZE - numSections * 8;
        List<String> names = new ArrayList<>();
        List<Integer> lengths = new ArrayList<>();
        for (int i = 0; i < numSections; i++) {
            int p = tableStart + i * 8;
            names.add(new String(data, p, 4, StandardCharsets.ISO_8859_1));
            lengths.add(buf.getInt(p + 4));
        }
        Map<String, byte[]> sections = new LinkedHashMap<>();
        int end = tableStart;
        for (int i = numSections - 1; i >= 0; i--) {
            int len = lengths.get(i);
            int start = end - len;
            byte[] content = new byte[len];
            System.arraycopy(data, start, content, 0, len);
            sections.put(names.get(i), content);
            end = start;
        }
        // Restore file order.
        Map<String, byte[]> ordered = new LinkedHashMap<>();
        for (String n : names) {
            ordered.put(n, sections.get(n));
        }
        return new BytecodeFile(magic, ordered);
    }

    public Map<String, byte[]> sections() {
        return sections;
    }

    public byte[] section(String name) {
        return sections.get(name);
    }

    /** The CODE section as 32-bit little-endian words. */
    public int[] code() {
        byte[] raw = sections.get("CODE");
        if (raw == null) throw new OCamlFatalError("no CODE section");
        int[] words = new int[raw.length / 4];
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(words);
        return words;
    }

    /** Primitive names from the PRIM section, indexed as C_CALL operands. */
    public List<String> primitives() {
        return nulSeparated(sections.get("PRIM"));
    }

    /** Shared libraries listed in the DLLS section. */
    private static byte[] nulTerminated(List<String> names) {
        StringBuilder sb = new StringBuilder();
        for (String n : names) sb.append(n).append('\0');
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * The shared libraries of the DLLS section, as file names without extension. OCaml 5.4+
     * prefixes each entry: ':' for a name used as is, '-' for one linked with -dllib-suffixed,
     * whose file name ends with the runtime's -HOST-ID (dynlink.c open_shared_lib), as the
     * distribution's own stub libraries do (dllunixbyt-x86_64-pc-linux-gnu-a104.so). Entries
     * without a prefix (ocamljc's synthetic files) are names.
     */
    public List<String> sharedLibraries() {
        List<String> names = new java.util.ArrayList<>();
        for (String e : nulSeparated(sections.get("DLLS"))) {
            if (e.startsWith(":")) names.add(e.substring(1));
            else if (e.startsWith("-")) names.add(e.substring(1) + RUNTIME_SUFFIX);
            else names.add(e);
        }
        return names;
    }

    /** The bytecode runtime ID of OCaml 5.5's ocamlrun (Misc.RuntimeID: the release, no variant). */
    public static final String RUNTIME_ID = "a104";

    /** -HOST-ID: the suffix of suffixed stub libraries this runtime loads (HOST as configure's). */
    public static final String RUNTIME_SUFFIX = "-" + host() + "-" + RUNTIME_ID;

    /** configure's host triplet for this platform (-Docamlj.host overrides it). */
    static String host() {
        String h = System.getProperty("ocamlj.host");
        if (h != null) return h;
        String arch = switch (System.getProperty("os.arch")) {
            case "amd64", "x86_64" -> "x86_64";
            case "aarch64", "arm64" -> "aarch64";
            case String a -> a;
        };
        String os = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("linux")) return arch + (arch.equals("x86_64") ? "-pc" : "-unknown") + "-linux-gnu";
        if (os.contains("mac")) return arch + "-apple-darwin";
        if (os.contains("windows")) return arch + "-w64-mingw32";
        return arch + "-unknown-" + os;
    }

    /** Directories to search for shared libraries, from the DLPT section. */
    public List<String> sharedLibraryPaths() {
        return nulSeparated(sections.get("DLPT"));
    }

    /** The global data array, unmarshalled from the DATA section. */
    public ArrayBlock globalData() {
        Block g;
        if (syntheticData != null) {
            g = syntheticData;
        } else {
            byte[] raw = sections.get("DATA");
            if (raw == null) throw new OCamlFatalError("no DATA section");
            g = (Block) Intern.read(raw, 0).value();
        }
        // the globals grow (OCamlRuntime): an array, whatever its size
        return g instanceof ArrayBlock a ? a : Block.array(g.tag, g.toArray());
    }

    private static List<String> nulSeparated(byte[] raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        int start = 0;
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] == 0) {
                out.add(new String(raw, start, i - start, StandardCharsets.ISO_8859_1));
                start = i + 1;
            }
        }
        return out;
    }
}
