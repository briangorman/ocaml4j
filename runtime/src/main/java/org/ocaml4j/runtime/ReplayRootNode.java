package org.ocaml4j.runtime;

import java.util.function.Supplier;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.RootNode;

/** Gives a replayed activation a Truffle frame for guest stack walks. */
final class ReplayRootNode extends RootNode {
    private final FunctionRootNode function;

    ReplayRootNode(OCamlLanguage language, FunctionRootNode function) {
        super(language);
        this.function = function;
    }

    FunctionRootNode function() {
        return function;
    }

    @Override
    public Object execute(VirtualFrame frame) {
        return replay(frame.getArguments());
    }

    @TruffleBoundary
    private Object replay(Object[] args) {
        @SuppressWarnings("unchecked")
        Supplier<Object> action = (Supplier<Object>) args[2];
        return function.replay((VirtualFrame) args[0], (Integer) args[1], action);
    }

    @Override
    public String getName() {
        return function.getName() + " (resumed)";
    }
}
