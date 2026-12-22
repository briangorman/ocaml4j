package org.ocaml4j.core.capi;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.ocaml4j.core.BigArray;

/**
 * Where C stubs run: the memory OCaml values live in while C works on them,
 * and the shim (capi/capi.c) that implements OCaml's C API there: {@link CApi}, the stubs as
 * shared libraries with 64-bit values in process memory. {@link CCall} converts values.
 */
public abstract class Bridge {
    /** Bytes per OCaml word. */
    public final int wordSize;
    /** ocaml.CApiCheck: poison released arena memory and validate headers on the way back. */
    final boolean check;
    long int32Ops, int64Ops, nativeintOps, baOps;
    /** One Java owner per custom block created by C (see NativeCustom.of). */
    final Map<Long, WeakReference<NativeCustom>> liveCustoms = new ConcurrentHashMap<>();

    private static final List<Bridge> LOADED = new CopyOnWriteArrayList<>();

    protected Bridge(int wordSize) {
        this.wordSize = wordSize;
        this.check = Boolean.getBoolean("ocaml.CApiCheck") || Boolean.getBoolean("ocamlj.capiCheck")
                || "1".equals(System.getenv("OCAMLJ_CAPI_CHECK"));
    }

    protected static void register(Bridge b) {
        LOADED.add(b);
    }

    /** The bridges in use (for unmarshalling custom blocks whose operations a stub registered). */
    static List<Bridge> loaded() {
        return LOADED;
    }

    protected void setOps(long int32, long int64, long nativeint, long ba) {
        int32Ops = int32;
        int64Ops = int64;
        nativeintOps = nativeint;
        baOps = ba;
    }

    // ------------------------------------------------------------------ memory

    /** A word, sign-extended. */
    protected abstract long word(long address);

    protected abstract void setWord(long address, long value);

    protected abstract byte getByte(long address);

    protected abstract void setByte(long address, byte value);

    protected abstract int getInt(long address);

    protected abstract void setInt(long address, int value);

    protected abstract long getLong(long address);

    protected abstract void setLong(long address, long value);

    protected abstract double getDouble(long address);

    protected abstract void setDouble(long address, double value);

    protected abstract void read(long address, byte[] dst, int offset, int length);

    protected abstract void write(byte[] src, int offset, long address, int length);

    protected abstract String cString(long address);

    // ------------------------------------------------------------------ calls and the arena

    protected abstract void ensureThread();

    /** Marks the arena; release frees what was allocated after the mark. */
    protected abstract Object mark();

    protected abstract void release(Object mark);

    protected abstract long alloc(long wosize, int tag);

    protected abstract long allocPerm(long wosize, int tag);

    protected abstract long allocHandle(long id, boolean channel, boolean permanent);

    protected abstract long allocClosureHandle(long id, boolean permanent);

    protected abstract long handleOf(long v);

    protected abstract void adopt(long v);

    protected abstract long atom(int tag);

    protected abstract long[] takePinnedHandles();

    /**
     * Calls the stub at address fn with native values; returns 0 with
     * result[0] set, or 1 when the stub raised (exnKind, exnValue, exnMessage).
     */
    protected abstract int call(long fn, long[] args, long[] result);

    protected abstract int exnKind();

    protected abstract long exnValue();

    protected abstract String exnMessage();

    // ------------------------------------------------------------------ bigarrays

    /** A Java bigarray as a native one (sharing its memory, where the bridge can). */
    protected abstract long allocBigarray(BigArray ba);

    /** A bigarray created by C; null if this bridge cannot map its data. */
    protected abstract BigArray bigarrayToJava(long v);

    // ------------------------------------------------------------------ custom blocks

    protected abstract String customIdentifier(long v);

    protected abstract int customCompare(long a, long b, boolean total);

    protected abstract Integer customCompareExt(long custom, long immediate, boolean immediateFirst);

    protected abstract long customHash(long v);

    protected abstract void finalizeCustom(long v);

    protected abstract NativeCustom.Serialized serialize(long v);

    /** Unmarshals a custom block whose operations a stub registered here, or null. */
    protected abstract CApi.Deserialized deserialize(String identifier, byte[] src, int pos, long size64);

    // ------------------------------------------------------------------ helpers for CCall

    /** Value header word for a block (the same layout on 32 and 64 bits). */
    static long makeHeader(long wosize, int tag) {
        return (wosize << 10) | tag;
    }

    long header(long v) {
        return word(v - wordSize);
    }
}
