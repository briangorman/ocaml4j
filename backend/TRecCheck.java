import org.ocaml4j.core.*;
import org.ocaml4j.core.compiled.Rt;

/**
 * The typed record classes ocamljc writes (backend/trec_layout.ml), from the output of
 * tests/ocaml/basic/trec_layouts.ml: the uniform view, the type-directed accessors and their
 * fallbacks. Run by backend/compiler-test.sh, for each emitter.
 */
public class TRecCheck {
    interface Body { void run() throws Throwable; }

    static void assertTrue(boolean b) { if (!b) throw new AssertionError(); }
    static void assertFalse(boolean b) { assertTrue(!b); }
    static void assertEquals(Object a, Object b) {
        if (!java.util.Objects.equals(a, b)) throw new AssertionError(a + " != " + b);
    }
    static void assertEquals(long a, long b) { assertEquals((Object) a, (Object) b); }
    static void assertSame(Object a, Object b) { if (a != b) throw new AssertionError(a + " is not " + b); }
    static void assertNotSame(Object a, Object b) { if (a == b) throw new AssertionError("same " + a); }
    static void assertInstanceOf(Class<?> c, Object x) {
        if (!c.isInstance(x)) throw new AssertionError(x + " is not a " + c.getName());
    }
    static void assertArrayEquals(Object[] a, Object[] b) {
        if (!java.util.Arrays.equals(a, b)) throw new AssertionError(java.util.Arrays.toString(a) + " != " + java.util.Arrays.toString(b));
    }
    static <T extends Throwable> T assertThrows(Class<T> c, Body b) {
        try {
            b.run();
        } catch (Throwable t) {
            if (c.isInstance(t)) return c.cast(t);
            throw new AssertionError("expected " + c.getName() + ", got " + t, t);
        }
        throw new AssertionError("expected " + c.getName());
    }

    static void nonIntInAnIntFieldIsRejected() {
        TRec1_R4_6 r = new TRec1_R4_6(0, "s", 7L, -2L, 9L);
        MlError e = assertThrows(MlError.class, () -> r.set(1, "not an int"));
        assertEquals(MlError.Kind.INVALID_ARGUMENT, e.kind);
        assertEquals(7L, r.l1); // unchanged
        assertThrows(MlError.class, () -> TRec1_L7_3.of(0, 1 << 1 | 1 << 4 | 1 << 9, new Object[] {"0", 1L, "2", "3", 4L, "5", "6", "7", "8", 9L}).set(1, "no"));
    }

    static void largeOfAnotherShape() {
        // a mask of other numbers of fields: an ordinary block
        assertInstanceOf(BlockN.class, TRec1_L7_3.of(0, 2, new Object[] {"0", 1L, "2", "3", "4", "5", "6", "7", "8", 9L}));
    }

    static void classesAreTheirOwn() {
        // the classes of the program's output, in its package; the runtime has only the int list cell
        assertTrue(!TRec1_R4_6.class.getProtectionDomain().getCodeSource().equals(TRec.class.getProtectionDomain().getCodeSource()));
        assertEquals("", TRec1_R4_6.class.getPackageName());
        assertTrue(java.lang.reflect.Modifier.isFinal(TRec1_R4_6.class.getModifiers()));
        assertSame(TRec.class, TRec1_L8_1.class.getSuperclass());
    }

    static void uniformViewBoxesLongFields() {
        // fields 1 and 2 are ints
        TRec1_R4_6 r = new TRec1_R4_6(3, "s", 7L, -2L, 9L);
        assertEquals(4, r.size());
        assertEquals(3, r.tag);
        assertEquals(6, r.mask());
        assertEquals("s", r.get(0));
        assertEquals(7L, r.get(1));
        assertEquals(-2L, r.get(2));
        assertEquals(9L, r.get(3)); // an Object field holding an int
        r.set(1, 40L);
        r.set(3, "p");
        assertEquals(40L, r.l1);
        assertEquals("p", r.o3);
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> r.get(4));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> r.set(-1, 0L));
    }

    static void copyKeepsClassAndFields() {
        TRec1_R3_5 r = new TRec1_R3_5(1, 1L, "mid", 3L);
        Block c = r.copy();
        assertNotSame(r, c);
        assertInstanceOf(TRec1_R3_5.class, c);
        assertEquals(1, c.tag);
        assertEquals(java.util.List.of(1L, "mid", 3L), java.util.List.of(c.toArray()));
        Block t = r.withTag(4);
        assertEquals(4, t.tag);
        assertInstanceOf(TRec1_R3_5.class, t);
    }

    static void ofFallsBackToAnOrdinaryBlock() {
        assertInstanceOf(TRec1_R2_2.class, TRec1_R2_2.of(0, "a", 1L));
        Block b = TRec1_R2_2.of(0, "a", "b");
        assertInstanceOf(Block2.class, b);
        assertEquals("b", b.get(1));
    }

    static void accessorsFallBackForOtherBlocks() {
        TRec1_R4_6 r = new TRec1_R4_6(0, "s", 7L, -2L, 9L);
        assertEquals(7L, TRec1_R4_6.gl1(r));
        TRec1_R4_6.sl2(r, 11L);
        assertEquals(11L, r.l2);
        assertSame("s", TRec1_R4_6.go0(r));
        // the same record as an ordinary block (unmarshalled, made by the interpreter)
        Block b = Block.of(0, "s", 7L, -2L, 9L);
        assertEquals(7L, TRec1_R4_6.gl1(b));
        TRec1_R4_6.sl2(b, 12L);
        assertEquals(12L, b.get(2));
        TRec1_R4_6.so3(b, "q");
        assertEquals("q", TRec1_R4_6.go3(b));
        // a typed record of another layout reaching the site
        TRec1_R4_2 other = new TRec1_R4_2(0, "s", 8L, "t", "u");
        assertEquals(8L, TRec1_R4_6.gl1(other));
        assertEquals("u", TRec1_R4_6.go3(other));
        // the general helpers on typed records
        assertEquals(7L, Rt.fi1(r));
        assertEquals("s", Rt.fm0(r));
        assertEquals("s", Rt.f0(r));
        Rt.seti1(r, 70L);
        Rt.setm3(r, "w");
        assertEquals(70L, r.l1);
        assertEquals("w", r.o3);
        assertEquals(11L, Rt.field(r, 2));
    }

    static void optionFieldsHoldThePayload() {
        TRec1_R3_4 r = new TRec1_R3_4(0, 2, "a", 0L, 5L); // field 1 is an option, None
        TRec1_R3_4.sp1(r, "x");
        assertEquals("x", r.o1);
        assertEquals("x", Rt.some(TRec1_R3_4.go1(r)));
        Block some = (Block) TRec1_R3_4.ga1(r); // an escaping read makes the option, once
        assertInstanceOf(Block1.class, some);
        assertEquals("x", some.get(0));
        assertSame(some, r.get(1));
        assertSame(some, r.o1);
        assertEquals("x", Rt.some(TRec1_R3_4.go1(r)));
        TRec1_R3_4.sp1(r, "y");
        assertSame(r.copy().getClass(), r.getClass());
        assertEquals("y", ((Block) r.copy().get(1)).get(0));
        // an int, and a block of one field, could be taken for an option: they keep the Some
        TRec1_R3_4.sp1(r, 3L);
        assertEquals(3L, ((Block1) r.o1).f0);
        Block1 nested = new Block1(0, 4L);
        TRec1_R3_4.sp1(r, nested);
        assertSame(nested, Rt.some(TRec1_R3_4.go1(r)));
        assertSame(nested, ((Block) r.get(1)).get(0));
    }

    static void otherRecordsGetTheOptionItself() {
        TRec1_R3_4 r = new TRec1_R3_4(0, "a", 0L, 5L); // not known to hold options
        TRec1_R3_4.sp1(r, "x");
        assertEquals("x", ((Block1) r.o1).f0);
        Block b = Block.of(0, "a", 0L, 5L);
        TRec1_R3_4.sp1(b, "x");
        assertEquals("x", ((Block1) b.get(1)).f0);
    }

    static void largeRecords() {
        // ten fields, ints at 1, 4 and 9
        int mask = 1 << 1 | 1 << 4 | 1 << 9;
        Object[] f = {"0", 1L, "2", "3", 4L, "5", "6", "7", "8", 9L};
        Block r = TRec1_L7_3.of(2, mask, f.clone());
        assertInstanceOf(TRec1_L7_3.class, r);
        assertEquals(10, r.size());
        assertEquals(2, r.tag);
        assertArrayEquals(f, r.toArray());
        assertEquals(4L, TRec1_L7_3.gl1(r, mask, 4));
        assertEquals("8", TRec1_L7_3.go6(r, mask, 8));
        TRec1_L7_3.sl2(r, -1L, mask, 9);
        r.set(8, "z");
        assertEquals(-1L, r.get(9));
        assertEquals("z", r.get(8));
        assertArrayEquals(r.toArray(), r.copy().toArray());
        assertThrows(MlError.class, () -> r.set(4, "no"));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> r.get(10));
        // the same class with its ints elsewhere: by index
        int other = 1 | 1 << 2 | 1 << 3;
        assertEquals(4L, TRec1_L7_3.gl2(r, other, 4));
        assertEquals("2", TRec1_L7_3.go0(r, other, 2));
        TRec1_L7_3.so0(r, "w", other, 5);
        assertEquals("w", r.get(5));
        // an int field without an int: an ordinary block
        f[4] = "x";
        assertInstanceOf(BlockN.class, TRec1_L7_3.of(0, mask, f));
    }

    static void largeRecordsWithOptions() {
        int mask = 1;
        // field 2, the second Object field, is an option
        TRec1_L8_1 r = new TRec1_L8_1(0, mask, 2, "1", 0L, "3", "4", "5", "6", "7", "8", 9L);
        TRec1_L8_1.sp1(r, "x", mask, 2);
        assertEquals("x", r.o1);
        Object some = r.get(2);
        assertEquals("x", ((Block1) some).f0);
        assertSame(some, TRec1_L8_1.ga1(r, mask, 2));
    }

    public static void main(String[] args) {
        Body[] all = {
            TRecCheck::nonIntInAnIntFieldIsRejected,
            TRecCheck::classesAreTheirOwn,
            TRecCheck::largeOfAnotherShape,
            TRecCheck::uniformViewBoxesLongFields,
            TRecCheck::copyKeepsClassAndFields,
            TRecCheck::ofFallsBackToAnOrdinaryBlock,
            TRecCheck::accessorsFallBackForOtherBlocks,
            TRecCheck::optionFieldsHoldThePayload,
            TRecCheck::otherRecordsGetTheOptionItself,
            TRecCheck::largeRecords,
            TRecCheck::largeRecordsWithOptions,
        };
        for (Body b : all) {
            try {
                b.run();
            } catch (Throwable t) {
                throw new AssertionError(t);
            }
        }
        System.out.println("TRecCheck: " + all.length + " passed");
    }
}
