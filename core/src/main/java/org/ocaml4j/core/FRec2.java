package org.ocaml4j.core;

/** A float record of size 2, or the first 2 fields of a larger one (see FRec1). */
public sealed class FRec2 extends FRec1 permits FRec3 {
    public double d1;

    public FRec2(double d0, double d1) {
        super(d0);
        this.d1 = d1;
    }

    @Override
    public int size() {
        return 2;
    }

    @Override
    public FloatBlock copy() {
        return new FRec2(d0, d1);
    }
}
