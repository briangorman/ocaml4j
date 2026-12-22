package org.ocaml4j.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.ocaml4j.core.compiled.Rt;
import org.ocaml4j.core.prims.ArrayPrims;

class FlagArrayTest {
    @Test
    void genericBuffersPreserveFullWidthIntegersAndFlatFloats() {
        ArrayBlock small = (ArrayBlock) Rt.makeGeneric(32, 500L);
        assertInstanceOf(Object[].class, small.storage);
        Rt.aseti(small, 1, (1L << 62) - 1);
        assertEquals((1L << 62) - 1, Rt.arrayGet(small, 1));
        assertEquals(500L, Rt.ageti(small, 0));
        ArrayBlock large = (ArrayBlock) Rt.makeGeneric(33, 0L);
        assertInstanceOf(long[].class, large.storage);
        ArrayPrims.blit(small, 0L, large, 1L, 32L);
        assertEquals((1L << 62) - 1, Rt.ageti(large, 2));
        assertInstanceOf(FloatBlock.class, Rt.makeGeneric(8, 1.5));
        assertSame(Block.atom(0), Rt.makeGeneric(0, 1L));
    }

    @Test
    void typedAndGenericAccessShareOneArray() {
        ArrayBlock a = (ArrayBlock) Rt.makeFlags(4L, 1L);
        assertInstanceOf(boolean[].class, a.storage);
        Rt.setFlag(a, 0, 0);
        Rt.aseti(a, 1, 0);
        Rt.arraySet(a, 2, 0L);
        assertEquals(0L, Rt.arrayGet(a, 0));
        assertEquals(0L, Rt.getFlag(a, 1));
        assertEquals(0L, Rt.ageti(a, 2));
        assertEquals(1L, a.get(3));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> Rt.getFlag(a, 4));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> Rt.setFlag(a, -1, 0));
        assertSame(Block.atom(0), Rt.makeFlags(0L, 1L));
    }

    @Test
    void bulkOperationsAndWidening() {
        ArrayBlock a = (ArrayBlock) Rt.makeFlags(4L, 0L);
        ArrayPrims.fill(a, 1L, 2L, 1L);
        ArrayPrims.blit(a, 0L, a, 1L, 3L);
        ArrayBlock b = (ArrayBlock) ArrayPrims.sub(a, 1L, 2L);
        ArrayBlock c = (ArrayBlock) ArrayPrims.append(b, b.copy());
        assertInstanceOf(boolean[].class, c.storage);
        assertArrayEquals(new Object[]{0L, 1L, 0L, 1L}, c.toArray());
        Rt.arraySet(c, 2, 7L);
        assertInstanceOf(Object[].class, c.storage);
        assertArrayEquals(new Object[]{0L, 1L, 7L, 1L}, c.toArray());
        ArrayBlock ints = (ArrayBlock) Rt.makeFlags(4L, 5L);
        assertInstanceOf(long[].class, ints.storage);
        ArrayPrims.blit(a, 0L, ints, 0L, 4L);
        Rt.setFlag(ints, 1, 9L);
        ArrayPrims.blit(ints, 0L, a, 0L, 4L);
        assertArrayEquals(new Object[]{0L, 9L, 1L, 1L}, a.toArray());
    }
}
