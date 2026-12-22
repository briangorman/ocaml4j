package org.ocaml4j.runtime;

import org.ocaml4j.core.Closure;

import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.RootNode;

/**
 * Entry point of a partial application closure (code at a RESTART instruction):
 * prepends the arguments saved in the closure and tail-calls the function.
 * Closure layout: [code; closinfo; function; saved args...].
 */
final class RestartRootNode extends RootNode {
    private final int pc;

    RestartRootNode(OCamlLanguage language, Program program, int pc) {
        super(language);
        this.pc = pc;
    }

    @Override
    public Object execute(VirtualFrame frame) {
        Object[] call = frame.getArguments(); // [closure, args...]
        Closure c = (Closure) call[0];
        Object[] args = java.util.Arrays.copyOfRange(call, 1, call.length);
        return new TailCall((Closure) c.field(2), prepend(c, args));
    }

    private static Object[] prepend(Closure c, Object[] args) {
        int saved = c.size() - 3;
        Object[] all = new Object[saved + args.length];
        for (int i = 0; i < saved; i++) all[i] = c.field(3 + i);
        System.arraycopy(args, 0, all, saved, args.length);
        return all;
    }

    @Override
    public String getName() {
        return "ocaml-partial@" + pc;
    }
}
