package org.ocaml4j.core;

/** A float record of size 3, or the first 3 fields of a larger one (see FRec1). */
public sealed class FRec3 extends FRec2 permits FRec4 {
    public double d2;

    public FRec3(double d0, double d1, double d2) {
        super(d0, d1);
        this.d2 = d2;
    }

    @Override
    public int size() {
        return 3;
    }

    @Override
    public FloatBlock copy() {
        return new FRec3(d0, d1, d2);
    }
}
