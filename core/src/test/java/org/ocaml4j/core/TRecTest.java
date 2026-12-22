package org.ocaml4j.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.ocaml4j.core.compiled.Rt;

/**
 * Typed records (TRec): the runtime's int list cell and the bare arrays in fields. The classes of
 * other layouts are written by ocamljc (backend/trec_layout.ml): backend/TRecCheck.java tests them.
 */
class TRecTest {
    @Test
    void nonIntInAnIntFieldIsRejected() {
        TRec.R2_1 r = new TRec.R2_1(0, 5L, "x");
        MlError e = assertThrows(MlError.class, () -> r.set(0, "not an int"));
        assertEquals(MlError.Kind.INVALID_ARGUMENT, e.kind);
        assertEquals(5L, r.l0); // unchanged
        assertEquals("x", r.get(1));
    }

    @Test
    void bareArraysAreOneValueToEveryReader() {
        Object[] raw = (Object[]) Rt.rawMake(3, "x");
        TRec.R2_1 r = new TRec.R2_1(0, 7L, null);
        TRec.R2_1.sr1(r, raw);
        assertSame(raw, TRec.R2_1.go1(r));
        Rt.arraySet(raw, 1, "y");
        TRec c = (TRec) r.copy();
        Object a = r.get(1);
        assertInstanceOf(ArrayBlock.class, a);
        assertSame(a, r.get(1));
        assertSame(a, c.get(1));
        assertSame(a, TRec.R2_1.ga1(r));
        assertSame(a, TRec.R2_1.go1(r));
        assertEquals("y", Rt.arrayGet(a, 1));
        assertEquals(3, Rt.arrayLength(a));
        // a value that is not this record's class, and one for an ordinary block
        Block b = Block.of(0, 1L, 2L);
        TRec.R2_1.sr1(b, Rt.rawMake(2, "z"));
        assertInstanceOf(ArrayBlock.class, b.get(1));
        assertInstanceOf(ArrayBlock.class, TRec.R2_1.of(0, "not an int", Rt.rawMake(2, "z")).get(1));
        // elements that have a storage of their own
        assertInstanceOf(FloatBlock.class, Rt.rawMake(2, 1.5));
        assertSame(Block.atom(0), Rt.rawMake(0, "x"));
        assertInstanceOf(long[].class, ((ArrayBlock) Rt.rawMake(33, 5L)).storage);
    }

    @Test
    void bareBlitCopiesOrDoesNothing() {
        Object[] from = {"a", "b", "c"};
        Object to = new ArrayBlock(0, new Object[] {"-", "-", "-"});
        assertFalse(Rt.rawBlit(from, 1, to, 0, 3));
        assertFalse(Rt.rawBlit(from, -1, to, 0, 1));
        assertFalse(Rt.rawBlit(from, 0, to, Long.MAX_VALUE, 1));
        assertFalse(Rt.rawBlit(from, 0, to, 0, -1));
        assertFalse(Rt.rawBlit(from, 0, new ArrayBlock(0, new long[3]), 0, 1));
        assertEquals("-", Rt.arrayGet(to, 0));
        assertTrue(Rt.rawBlit(from, 1, to, 0, 2));
        assertEquals("b", Rt.arrayGet(to, 0));
        assertTrue(Rt.rawBlit(from, 0, from, 1, 2));
        assertArrayEquals(new Object[] {"a", "a", "b"}, from);
    }

    @Test
    void everyArrayAccessTakesABareArray() {
        Object[] a = {1L, 0L, 300L};
        assertEquals(1L, Rt.aget(a, 0));
        assertEquals(300L, Rt.ageti(a, 2));
        assertEquals(1L, Rt.getFlag(a, 0));
        assertEquals(300L, Rt.arrayGet(a, 2));
        assertEquals(3, Rt.alen(a));
        assertEquals(3, Rt.arrayLength(a));
        Rt.aset(a, 0, 2L);
        Rt.aseti(a, 1, 3L);
        Rt.arraySet(a, 2, 4L);
        assertArrayEquals(new Object[] {2L, 3L, 4L}, a);
        Rt.setFlag(a, 0, 1);
        Rt.aseti(a, 1, 9L);
        assertArrayEquals(new Object[] {1L, 9L, 4L}, a);
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> Rt.ageti(a, 3));
    }
}
