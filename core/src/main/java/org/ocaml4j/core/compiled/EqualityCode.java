package org.ocaml4j.core.compiled;

/**
 * The code of a function that is just an equality of its two arguments ({@code ( == )}, Int.equal):
 * a call that tests two values with a function it was given does it in place ({@link Rt#isEquality}).
 */
public abstract class EqualityCode extends Code {
    protected EqualityCode(int equality) {
        super(2, equality);
    }
}
