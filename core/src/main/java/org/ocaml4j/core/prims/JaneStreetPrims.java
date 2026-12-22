package org.ocaml4j.core.prims;

import org.ocaml4j.core.BigArray;
import org.ocaml4j.core.Block;
import org.ocaml4j.core.GuestAllocations;
import org.ocaml4j.core.Io;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlFatalError;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/**
 * Stubs of Jane Street's core and core_unix that read OCaml runtime internals the C API shim
 * cannot reproduce: the GC's private counters (core/src/gc_stubs.c) and the fields of
 * {@code struct channel} (bigstring_unix_stubs.c). Built-in primitives are found before stub
 * libraries, so these replace the C versions; the rest of those libraries' stubs run as compiled.
 * Behaviour follows the stubs on OCaml 5 (functions that fail there fail here too).
 */
public final class JaneStreetPrims {
    private JaneStreetPrims() {}

    // ------------------------------------------------------------------ Core.Gc (gc_stubs.c)

    // The C stubs read the runtime's counters and return ints, allocating nothing; Core's tests
    // check that (e.g. major_words + minor_words = major_plus_minor_words). Promoted words are 0
    // on ocamlj, as in Gc.quick_stat.

    @Primitive("core_gc_minor_words")
    public static Object minorWords(Object unit) {
        return GuestAllocations.minorWords();
    }

    @Primitive("core_gc_promoted_words")
    public static Object promotedWords(Object unit) {
        return 0L;
    }

    @Primitive("core_gc_major_words")
    public static Object majorWords(Object unit) {
        return GuestAllocations.majorWords();
    }

    @Primitive("core_gc_major_plus_minor_words")
    public static Object majorPlusMinorWords(Object unit) {
        return GuestAllocations.majorWords() + GuestAllocations.minorWords();
    }

    @Primitive("core_gc_allocated_words")
    public static Object allocatedWords(Object unit) {
        return GuestAllocations.majorWords() + GuestAllocations.minorWords();
    }

    @Primitive("core_gc_minor_collections")
    public static Object minorCollections(Object unit) {
        return MiscPrims.minorCollections();
    }

    @Primitive("core_gc_major_collections")
    public static Object majorCollections(OCamlRuntime rt, Object unit) {
        return MiscPrims.majorCollections(rt);
    }

    @Primitive("core_gc_run_memprof_callbacks")
    public static Object runMemprofCallbacks(Object unit) {
        return Values.UNIT;
    }

    @Primitive("core_gc_compactions")
    public static Object compactions(Object unit) {
        throw MlError.failure("core_gc_compactions: not yet supported in OCaml 5.");
    }

    @Primitive("core_gc_heap_words")
    public static Object heapWords(Object unit) {
        throw MlError.failure("core_gc_heap_words: not supported in OCaml 5.");
    }

    @Primitive("core_gc_heap_chunks")
    public static Object heapChunks(Object unit) {
        throw MlError.failure("core_gc_heap_chunks: not supported in OCaml 5.");
    }

    @Primitive("core_gc_top_heap_words")
    public static Object topHeapWords(Object unit) {
        throw MlError.failure("core_gc_top_heap_words: not supported in OCaml 5.");
    }

    // ------------------------------------------------------------------ Bigstring_unix channel I/O

    /**
     * Bigstring_unix.input: reads at least min_len and at most len bytes from the channel into
     * the bigstring at pos; returns how many. Raises IOError (bytes read, End_of_file) if the
     * channel ends first.
     */
    @Primitive("bigstring_input_stub")
    public static Object input(OCamlRuntime rt, Object minLen, Object chan, Object pos, Object len, Object bstr) {
        Io.Channel ch = (Io.Channel) chan;
        BigArray ba = (BigArray) bstr;
        int p = (int) (long) (Long) pos, n = (int) (long) (Long) len, min = (int) (long) (Long) minLen;
        if (n == 0) return 0L;
        byte[] tmp = new byte[n];
        int got = 0;
        do {
            int r = ch.getBlock(tmp, got, n - got);
            if (r == 0) {
                ba.data.put(p, tmp, 0, got);
                Object ioError = rt.namedValues.get("Bigstring.IOError");
                Object eof = rt.namedValues.get("Bigstring.End_of_file");
                if (ioError == null || eof == null) throw new OCamlFatalError("Bigstring_unix exceptions are not registered");
                throw new OCamlException(Block.of(0, ioError, (long) got, eof));
            }
            got += r;
            // like the C stub, take what is already buffered even beyond min_len
        } while (got < min);
        ba.data.put(p, tmp, 0, got);
        return (long) got;
    }

    /** Bigstring_unix.output: writes len bytes of the bigstring at pos to the channel; returns len. */
    @Primitive("bigstring_output_stub")
    public static Object output(Object minLen, Object chan, Object pos, Object len, Object bstr) {
        BigArray ba = (BigArray) bstr;
        int p = (int) (long) (Long) pos, n = (int) (long) (Long) len;
        byte[] tmp = new byte[n];
        ba.data.get(p, tmp, 0, n);
        ((Io.Channel) chan).putBytes(tmp, 0, n);
        return (long) n;
    }

    // ppx_expect's runtime: its stubs dup2 the test's output file over the fds behind stdout and
    // stderr, read through OCaml's C struct channel. ocamlj's channels are Java objects and fds
    // 1 and 2 are Java streams, so the redirection is done on ocamlj's descriptors instead.

    private static Io.Fd savedStdout, savedStderr;

    @Primitive("ppx_expect_runtime_before_test")
    public static Object expectBeforeTest(Object output, Object stdout, Object stderr) {
        Io.Fd target = ((Io.Channel) output).fd;
        Io.Fd out = ((Io.Channel) stdout).fd, err = ((Io.Channel) stderr).fd;
        savedStdout = out.redirect();
        savedStderr = err.redirect();
        out.redirect(target);
        err.redirect(target);
        return Values.UNIT;
    }

    @Primitive("ppx_expect_runtime_after_test")
    public static Object expectAfterTest(Object stdout, Object stderr) {
        ((Io.Channel) stdout).fd.redirect(savedStdout);
        ((Io.Channel) stderr).fd.redirect(savedStderr);
        savedStdout = savedStderr = null;
        return Values.UNIT;
    }

    /** The descriptor's position (lseek), which counts the redirected writes too. */
    @Primitive("ppx_expect_runtime_out_channel_position")
    public static Object expectOutChannelPosition(Object chan) {
        try {
            return ((Io.Channel) chan).fd.position();
        } catch (java.io.IOException e) {
            throw MlError.sysError(e.getMessage());
        }
    }

    // Base's exn_stubs.c reads the backtrace fields of Caml_state (CAML_INTERNALS).

    @Primitive("Base_caml_exn_is_most_recent_exn")
    public static Object exnIsMostRecent(OCamlRuntime rt, Object exn) {
        return Values.bool(rt.backtraceState().lastExn == exn);
    }

    @Primitive("Base_clear_caml_backtrace_pos")
    public static Object clearBacktracePos(OCamlRuntime rt, Object unit) {
        rt.backtraceState().pos = 0;
        return Values.UNIT;
    }

    // Core's Bigstring.unsafe_destroy and unsafe_destroy_and_resize (bigstring_stubs.c): they
    // read and rewrite the C struct caml_ba_array. A destroyed array keeps its (garbage
    // collected) buffer but has no elements and is EXTERNAL, as in C.

    @Primitive("bigstring_destroy_stub")
    public static Object bigstringDestroy(Object bstr) {
        BigArray b = (BigArray) bstr;
        if (b.managed == BigArray.EXTERNAL)
            throw MlError.failure("bigstring_destroy: bigstring is external or already deallocated");
        if (b.proxy != null) throw MlError.failure("bigstring_destroy: bigstring has proxy");
        destroyed(b);
        return Values.UNIT;
    }

    @Primitive("bigstring_realloc")
    public static Object bigstringRealloc(Object bstr, Object size) {
        BigArray b = (BigArray) bstr;
        switch (b.managed) {
            case BigArray.EXTERNAL -> throw MlError.failure("bigstring_realloc: bigstring is external or deallocated");
            case BigArray.MAPPED_FILE -> throw MlError.failure("bigstring_realloc: bigstring is backed by memory map");
            default -> {
                if (b.proxy != null) throw MlError.failure("bigstring_realloc: bigstring has proxy");
            }
        }
        long n = (Long) size;
        long[] dims = b.dims.clone();
        dims[0] = n;
        BigArray r = BigArray.create(b.kind, b.layout, dims);
        long keep = Math.min(b.data.capacity(), r.data.capacity());
        r.data.put(0, b.data, 0, (int) keep);
        destroyed(b);
        return r;
    }

    private static void destroyed(BigArray b) {
        b.managed = BigArray.EXTERNAL;
        java.util.Arrays.fill(b.dims, 0);
    }
}
