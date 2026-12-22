package org.ocaml4j.runtime;

import org.ocaml4j.core.Block;

import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

/**
 * A method send's lookup (GETPUBMET, GETDYNMET): the binary search of the object's method table
 * by method tag (caml_get_public_method), with an inline cache per site. A site usually sees
 * objects of one or a few classes, so the cache keys on the method table (one per class, by
 * identity) and the tag, and keeps the position the search found; the method is read from the
 * table each time, so a later update of the table's entries is seen.
 */
abstract class MethodLookupNode extends Node {
    abstract Object execute(Object obj, long tag);

    static Block table(Object obj) {
        return (Block) ((Block) obj).get(0);
    }

    @Specialization(guards = {"table(obj) == cachedTable", "tag == cachedTag"}, limit = "4")
    static Object cached(Object obj, long tag,
                         @Cached("table(obj)") Block cachedTable,
                         @Cached("tag") long cachedTag,
                         @Cached("position(cachedTable, cachedTag)") int position) {
        return cachedTable.get(position);
    }

    @Specialization(replaces = "cached")
    static Object generic(Object obj, long tag) {
        Block meths = table(obj);
        return meths.get(position(meths, tag));
    }

    /** The position of the method with this tag in the table (the C runtime's search). */
    @TruffleBoundary
    static int position(Block meths, long tag) {
        int li = 3;
        int hi = (int) (2 * (Long) meths.get(0) + 1); // the C code uses the tagged word
        while (li < hi) {
            int mi = ((li + hi) >> 1) | 1;
            if (tag < (Long) meths.get(mi)) hi = mi - 2;
            else li = mi;
        }
        return li - 1;
    }
}
