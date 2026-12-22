package org.ocaml4j.core;

/**
 * A block with Double_array_tag: float arrays and records made only of floats.
 *
 * <p>Float arrays, and float records made by the interpreter, unmarshalled or built as constants,
 * hold their doubles in {@link #values}. A float record of at most 8 fields made by ocamljc is
 * an {@link FRec1}..FRec8 instead: its fields are {@code double} fields (d0..d7, a prefix chain
 * as Block1..Block8) and {@code values} is null. Code that may see a record (Obj, compare, hash,
 * Marshal, the C API, the interpreter) goes through {@link #size}, {@link #get}, {@link #set},
 * {@link #toArray} and {@link #copy}; code that only sees float arrays may read {@code values}.
 */
public sealed class FloatBlock permits FRec1 {
    /** The doubles of a float array, or of a float record not made by ocamljc; null in an FRec. */
    public final double[] values;

    public FloatBlock(double[] values) {
        this.values = values;
        GuestAllocations.record(values.length);
    }

    public FloatBlock(int size) {
        this(new double[size]);
    }

    /** An FRec: fields, no array. */
    FloatBlock() {
        this.values = null;
        if (GuestAllocations.tracking) GuestAllocations.record(size());
    }

    public int size() {
        return values.length;
    }

    public double get(int i) {
        return values[i];
    }

    public void set(int i, double v) {
        values[i] = v;
    }

    /** The doubles: the array itself, or a new array with an FRec's fields. */
    public double[] toArray() {
        return values;
    }

    /** A copy of the same class (Obj.dup, Pduprecord). */
    public FloatBlock copy() {
        return new FloatBlock(values.clone());
    }

    @Override
    public String toString() {
        return Values.debugString(this);
    }
}
