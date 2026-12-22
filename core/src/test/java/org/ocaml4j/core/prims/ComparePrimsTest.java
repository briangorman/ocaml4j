package org.ocaml4j.core.prims;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.ocaml4j.core.Block;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Tags;

class ComparePrimsTest {
    @Test
    void comparesBytesLexicographicallyAndPreservesLengthDifference() {
        var low = new MlString(new byte[] { 0, 0x7f });
        var high = new MlString(new byte[] { 0, (byte) 0xff, 1, 2, 3 });
        var prefix = new MlString(new byte[] { 0, (byte) 0xff });

        assertEquals(-1, ComparePrims.compareVal(low, high, false));
        assertEquals(1, ComparePrims.compareVal(high, low, true));
        assertEquals(3, ComparePrims.compareVal(high, prefix, false));
        assertEquals(-3, ComparePrims.compareVal(prefix, high, true));
        assertEquals(-1L, ComparePrims.compare(prefix, high));
    }

    @Test
    void observesMutationAndComparesNestedStrings() {
        var left = MlString.of("abc");
        var right = MlString.of("abc");
        var leftBlock = Block.of(0, left);
        var rightBlock = Block.of(0, right);

        assertEquals(0, ComparePrims.compareVal(left, right, false));
        left.bytes[2] = 'd';
        assertEquals(0, ComparePrims.compareVal(left, left, false));
        assertEquals(1, ComparePrims.compareVal(left, right, true));
        assertEquals(1, ComparePrims.compareVal(leftBlock, rightBlock, false));
    }

    @Test
    void preservesCrossTypeAndForwardedComparisons() {
        var s = MlString.of("abc");
        assertEquals(1, ComparePrims.compareVal(s, 42L, true));
        assertEquals(Tags.STRING - Tags.DOUBLE, ComparePrims.compareVal(s, 3.0, false));
        assertEquals(0, ComparePrims.compareVal(Block.of(Tags.FORWARD, s), s, false));
        assertEquals(0, ComparePrims.compareVal(s, Block.of(Tags.FORWARD, s), true));
    }
}
