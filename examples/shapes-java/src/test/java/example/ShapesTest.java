package example;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.ocaml4j.examples.Shapes;
import org.ocaml4j.examples.Shapes.Point;
import org.ocaml4j.examples.Shapes.Shape;
import org.ocaml4j.examples.Shapes.Tree;
import org.ocaml4j.api.OCamlError;

/** Java using an OCaml module through the facade generated from its signature, without glue. */
class ShapesTest {
    static final Shape CIRCLE = new Shape.Circle(new Point(0, 0), 1);
    static final Shape RECT = new Shape.Rect(new Point(1, 2), 3, 4);
    static final Shape TRIANGLE = new Shape.Polygon(List.of(new Point(0, 0), new Point(4, 0), new Point(0, 3)));

    @Test
    void recordsAndVariants() {
        assertEquals(Math.PI, Shapes.area(CIRCLE), 1e-9);
        assertEquals(12, Shapes.area(RECT), 1e-9);
        assertEquals(6, Shapes.area(TRIANGLE), 1e-9);
        assertEquals(0, Shapes.area(new Shape.Empty()), 1e-9);
        assertEquals(12, Shapes.perimeter(TRIANGLE), 1e-9);
        // variants come back as the sealed interface's records, so Java can switch over them
        Shape scaled = Shapes.scale(2, RECT);
        assertEquals(new Shape.Rect(new Point(2, 4), 6, 8), scaled);
        String kind = switch (Shapes.scale(3, CIRCLE)) {
            case Shape.Circle c -> "circle r=" + c._2();
            case Shape.Rect r -> "rect";
            case Shape.Polygon p -> "polygon";
            case Shape.Empty e -> "empty";
        };
        assertEquals("circle r=3.0", kind);
    }

    @Test
    void optionsTuplesAndLists() {
        assertEquals(Optional.of(new Shapes.Tuple2<>(new Point(-1, -1), new Point(1, 1))), Shapes.boundingBox(CIRCLE));
        assertEquals(Optional.empty(), Shapes.boundingBox(new Shape.Empty()));
        assertEquals(Optional.of(RECT), Shapes.largest(List.of(CIRCLE, RECT, TRIANGLE)));
        assertEquals(Optional.empty(), Shapes.largest(List.of()));
        List<Shapes.Labelled> labelled = Shapes.labelAll("s", List.of(CIRCLE, RECT));
        assertEquals(2, labelled.size());
        assertEquals(new Shapes.Labelled("s1", RECT, List.of("s"), Optional.of(1L)), labelled.get(1));
        assertEquals("s1: area 12.00, tags [s], weight 1", Shapes.describe(labelled.get(1)));
        assertEquals("x: area 0.00, tags [a, b]",
                Shapes.describe(new Shapes.Labelled("x", new Shape.Empty(), List.of("a", "b"), Optional.empty())));
        assertEquals(6.5, Shapes.sumFloats(List.of(1.5, 2.0, 3.0)), 1e-9);
        assertEquals(0.0, Shapes.sumFloats(List.of()), 1e-9);
    }

    @Test
    void genericTypesAndFunctions() {
        Tree<Long> t = Shapes.treeOfList(List.of(5L, 2L, 8L, 1L));
        assertEquals(List.of(1L, 2L, 5L, 8L), Shapes.treeToList(t));
        assertInstanceOf(Tree.Node.class, t);
        Tree<String> s = Shapes.treeMap((Long n) -> "#" + n, t);
        assertEquals(List.of("#1", "#2", "#5", "#8"), Shapes.treeToList(s));
        assertEquals(List.of(), Shapes.treeToList(new Tree.Leaf<String>()));
        assertEquals(20, Shapes.applyTwice(x -> x * 2, 5));
        assertEquals(7, Shapes.adder(3, 4));
        assertEquals("a0,b1", Shapes.combine((str, i) -> str + i, List.of("a", "b")));
    }

    @Test
    void abstractTypesOptionalArgumentsAndScalars() {
        Shapes.Counter c = Shapes.makeCounter(Optional.of(10L));
        assertEquals(11, Shapes.next(c));
        assertEquals(12, Shapes.next(c));
        assertEquals(1, Shapes.next(Shapes.makeCounter()));
        assertEquals(65, Shapes.charCode('A'));
        assertEquals("shapes 0.1.0", Shapes.version());
        assertEquals(5, Shapes.javaStringLength("hello"));
    }

    @Test
    void modulesAndFunctors() {
        Shapes.Transform increment = Shapes.increment();
        assertEquals(4L, increment.apply().apply(3L));
        Shapes.Transform twice = Shapes.twice(new Shapes.Transform(7, x -> x + 7));
        assertEquals(14, twice.offset());
        assertThrows(Shapes.NoShapeException.class, () -> twice.apply().apply(-1L));
        assertEquals(17L, twice.apply().apply(3L));
        assertEquals(5L, Shapes.twice(increment).apply().apply(3L));
    }

    @Test
    void typedExceptions() {
        Shapes.checkRadius(1);
        assertThrows(Shapes.NoShapeException.class, () -> Shapes.checkRadius(0));
        var bad = assertThrows(Shapes.InvalidRadiusException.class, () -> Shapes.checkRadius(-2));
        assertEquals("negative", bad.arg0);
        assertEquals(-2.0, bad.arg1);
        assertInstanceOf(OCamlError.class, bad.getCause());
        Point p = new Point(1, 2);
        var error = assertThrows(Shapes.BadPointException.class, () -> Shapes.checkPoint(3, p));
        assertEquals(3, error.index);
        assertEquals(p, error.point);
    }

    @Test
    void exceptions() {
        OCamlError e = assertThrows(OCamlError.class, () -> Shapes.failWith("boom"));
        assertEquals("Failure", e.exceptionName());
        assertTrue(e.getMessage().contains("boom"), e.getMessage());
        // a Java exception thrown by a Java function called from OCaml comes back through OCaml
        assertThrows(RuntimeException.class, () -> Shapes.applyTwice(x -> { throw new IllegalStateException("no"); }, 1));
    }
}
