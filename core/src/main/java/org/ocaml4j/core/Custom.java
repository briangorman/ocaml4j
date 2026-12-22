package org.ocaml4j.core;

/** A custom block (Custom_tag): boxed integers, channels, Java references, ... */
public abstract class Custom {
    /** Ephemeron data attached to this value, or null (see Sidecar). */
    Sidecar sidecar;

    /** The identifier used by Marshal and for error messages, e.g. "_j" for Int64. */
    public abstract String identifier();

    /**
     * Compares with another custom block of the same identifier. Returns
     * negative/zero/positive, or throws {@link UnsupportedOperationException}
     * when comparison is not supported (raises "compare: abstract value").
     */
    public int compareTo(Custom other, boolean total) {
        throw new UnsupportedOperationException();
    }

    /** Hash contribution, or throws {@link UnsupportedOperationException} if not hashable. */
    /**
     * Comparison with an immediate integer (custom_operations.compare_ext), in the caller's
     * argument order; null when the type has none (the immediate is then smaller).
     */
    public Integer compareExt(long immediate, boolean immediateFirst) {
        return null;
    }

    public long hash() {
        throw new UnsupportedOperationException();
    }
}
