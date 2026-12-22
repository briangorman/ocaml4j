package org.ocaml4j.core.capi;

import java.lang.ref.Cleaner;
import java.lang.ref.Reference;

import org.ocaml4j.core.Custom;

/**
 * A custom block created by C code (caml_alloc_custom: zarith integers,
 * library handles, ...). It stays in native memory; comparison, hashing and
 * marshalling call its custom operations, and it is finalized when unreachable.
 */
public final class NativeCustom extends Custom {
    private static final Cleaner CLEANER = Cleaner.create();

    /** The bridge whose memory holds the block. */
    public final Bridge bridge;
    public final long address;
    private final String identifier;

    private NativeCustom(Bridge bridge, long address) {
        this.bridge = bridge;
        this.address = address;
        this.identifier = bridge.customIdentifier(address);
        CLEANER.register(this, () -> {
            bridge.liveCustoms.remove(address);
            bridge.finalizeCustom(address);
        });
    }

    /**
     * The Java owner of a custom block created by C, created (and the block adopted) on first
     * sight: a block that goes into C and comes back is the same object.
     */
    public static synchronized NativeCustom of(Bridge bridge, long address) {
        var ref = bridge.liveCustoms.get(address);
        NativeCustom n = ref == null ? null : ref.get();
        if (n != null) return n;
        n = new NativeCustom(bridge, address);
        bridge.liveCustoms.put(address, new java.lang.ref.WeakReference<>(n));
        return n;
    }

    @Override
    public String identifier() {
        return identifier;
    }

    @Override
    public int compareTo(Custom other, boolean total) {
        if (!(other instanceof NativeCustom o) || o.bridge != bridge) return identifier.compareTo(other.identifier());
        try {
            return bridge.customCompare(address, o.address, total);
        } finally {
            Reference.reachabilityFence(this);
            Reference.reachabilityFence(o);
        }
    }

    @Override
    public Integer compareExt(long immediate, boolean immediateFirst) {
        try {
            return bridge.customCompareExt(address, (immediate << 1) | 1, immediateFirst);
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    @Override
    public long hash() {
        try {
            return bridge.customHash(address) & 0xFFFFFFFFL;
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    /** Marshalled form: bytes, size on 32-bit and on 64-bit platforms. */
    public record Serialized(byte[] data, long size32, long size64) {}

    public Serialized serialize() {
        try {
            return bridge.serialize(address);
        } finally {
            Reference.reachabilityFence(this);
        }
    }
}
