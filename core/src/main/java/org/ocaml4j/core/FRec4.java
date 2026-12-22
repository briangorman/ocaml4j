package org.ocaml4j.core;

/** A float record of size 4, or the first 4 fields of a larger one (see FRec1). */
public sealed class FRec4 extends FRec3 permits FRec5 {
    public double d3;

    public FRec4(double d0, double d1, double d2, double d3) {
        super(d0, d1, d2);
        this.d3 = d3;
    }

    @Override
    public int size() {
        return 4;
    }

    @Override
    public FloatBlock copy() {
        return new FRec4(d0, d1, d2, d3);
    }
}
