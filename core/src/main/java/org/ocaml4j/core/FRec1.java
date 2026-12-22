package org.ocaml4j.core;

/**
 * A float record made by ocamljc (see FloatBlock), of size 1 or the first field of a larger one:
 * field k is the double {@code d<k>}, declared in FRec{k+1}. Its {@code values} is null.
 */
public sealed class FRec1 extends FloatBlock permits FRec2 {
    public double d0;

    public FRec1(double d0) {
        this.d0 = d0;
    }

    @Override
    public int size() {
        return 1;
    }

    @Override
    public FloatBlock copy() {
        return new FRec1(d0);
    }

    @Override
    public final double get(int i) {
        try {
            switch (i) {
                case 0: return ((FRec1) this).d0;
                case 1: return ((FRec2) this).d1;
                case 2: return ((FRec3) this).d2;
                case 3: return ((FRec4) this).d3;
                case 4: return ((FRec5) this).d4;
                case 5: return ((FRec6) this).d5;
                case 6: return ((FRec7) this).d6;
                case 7: return ((FRec8) this).d7;
                default: throw new ArrayIndexOutOfBoundsException(i);
            }
        } catch (ClassCastException e) {
            throw new ArrayIndexOutOfBoundsException(i);
        }
    }

    @Override
    public final void set(int i, double v) {
        try {
            switch (i) {
                case 0: ((FRec1) this).d0 = v; return;
                case 1: ((FRec2) this).d1 = v; return;
                case 2: ((FRec3) this).d2 = v; return;
                case 3: ((FRec4) this).d3 = v; return;
                case 4: ((FRec5) this).d4 = v; return;
                case 5: ((FRec6) this).d5 = v; return;
                case 6: ((FRec7) this).d6 = v; return;
                case 7: ((FRec8) this).d7 = v; return;
                default: throw new ArrayIndexOutOfBoundsException(i);
            }
        } catch (ClassCastException e) {
            throw new ArrayIndexOutOfBoundsException(i);
        }
    }

    @Override
    public final double[] toArray() {
        double[] a = new double[size()];
        for (int i = 0; i < a.length; i++) a[i] = get(i);
        return a;
    }
}
