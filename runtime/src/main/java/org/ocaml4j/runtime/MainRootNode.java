package org.ocaml4j.runtime;

import org.ocaml4j.core.BytecodeFile;
import org.ocaml4j.core.OCamlRuntime;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.RootNode;

/** Runs a whole program; the result is its exit status. */
final class MainRootNode extends RootNode {
    private final OCamlLanguage language;
    private final BytecodeFile file;
    private final String executableName;

    MainRootNode(OCamlLanguage language, BytecodeFile file, String executableName) {
        super(language);
        this.language = language;
        this.file = file;
        this.executableName = executableName;
    }

    @Override
    public Object execute(VirtualFrame frame) {
        return run(OCamlContext.get(this).env());
    }

    @TruffleBoundary
    private int run(TruffleLanguage.Env env) {
        OCamlRuntime rt = new OCamlRuntime(file, executableName, env.getApplicationArguments(),
                env.in(), env.out(), env.err());
        Program program = new Program(language, rt, env.getContext());
        int maxDepth = env.getOptions().get(OCamlLanguage.MaxCallDepth);
        if (maxDepth > 0) language.callDepth.get().limit = maxDepth;
        return ProgramRunner.run(program, env.getOptions().get(OCamlLanguage.Library));
    }

    @Override
    public String getName() {
        return "ocaml-main";
    }
}
