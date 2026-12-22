package org.ocaml4j.runtime;

import java.lang.invoke.MethodHandle;

import org.ocaml4j.core.JavaMember;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.prims.JvmPrims;

import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.ExplodeLoop;

/**
 * A typed binding's Java call (a jvm: primitive) compiled inline at its call
 * site: the member's method handle and conversion codes are compilation constants, so Graal
 * inlines the conversions and, through the constant method handle, the Java method itself.
 * Members with varargs, and calls while interop profiling is on, take the primitive's generic path.
 */
final class JavaCall {
    private final OCamlRuntime rt;
    private final MethodHandle handle;
    @CompilationFinal(dimensions = 1) private final char[] params;
    private final char result;

    private JavaCall(OCamlRuntime rt, JavaMember member) {
        this.rt = rt;
        this.handle = member.handle();
        this.params = member.paramCodes();
        this.result = member.resultCode();
    }

    /** The inline call for a member, or null where the generic path must run. */
    static JavaCall of(OCamlRuntime rt, JavaMember member) {
        if (member == null || member.hasVarargs() || member.needsRuntime() || rt.interopProfile != null) return null;
        return new JavaCall(rt, member);
    }

    @ExplodeLoop
    Object call(Object[] args) {
        Object[] java = new Object[params.length];
        for (int i = 0; i < params.length; i++) java[i] = JavaMember.toJavaValue(args[i], params[i]);
        Object r;
        try {
            r = (Object) handle.invokeExact(java);
        } catch (Throwable t) {
            throw javaException(t);
        }
        return JavaMember.toOCamlValue(rt, r, result);
    }

    @TruffleBoundary
    private RuntimeException javaException(Throwable t) {
        return JvmPrims.javaExceptionOf(rt, t);
    }
}
