package org.ocaml4j.runtime;

import org.graalvm.options.OptionCategory;
import org.graalvm.options.OptionDescriptors;
import org.graalvm.options.OptionKey;
import org.graalvm.options.OptionStability;
import org.ocaml4j.core.BytecodeFile;

import com.oracle.truffle.api.ContextThreadLocal;
import com.oracle.truffle.api.Option;

import com.oracle.truffle.api.CallTarget;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.source.Source;

/** The Truffle language "ocaml": executes OCaml bytecode executables. */
@TruffleLanguage.Registration(
        id = OCamlLanguage.ID,
        name = "OCaml",
        version = "5.5",
        byteMimeTypes = OCamlLanguage.MIME_TYPE,
        defaultMimeType = OCamlLanguage.MIME_TYPE,
        contextPolicy = TruffleLanguage.ContextPolicy.EXCLUSIVE)
@Option.Group(OCamlLanguage.ID)
public final class OCamlLanguage extends TruffleLanguage<OCamlContext> {
    public static final String ID = "ocaml";
    public static final String MIME_TYPE = "application/x-ocaml-bytecode";

    @Option(help = "Maximum depth of OCaml calls on the thread running the program before Stack_overflow "
            + "is raised (0: no limit, rely on the JVM stack). The ocamlj launcher derives it from the "
            + "stack size it gives that thread.", category = OptionCategory.USER, stability = OptionStability.STABLE)
    static final OptionKey<Integer> MaxCallDepth = new OptionKey<>(0);

    @Option(help = "Keep the initialized OCaml program available for Java calls.",
            category = OptionCategory.EXPERT, stability = OptionStability.STABLE)
    static final OptionKey<Boolean> Library = new OptionKey<>(false);

    final ContextThreadLocal<CallDepth> callDepth = locals.createContextThreadLocal((ctx, thread) -> new CallDepth());

    @Override
    protected OptionDescriptors getOptionDescriptors() {
        return new OCamlLanguageOptionDescriptors();
    }

    @Override
    protected OCamlContext createContext(Env env) {
        return new OCamlContext(env);
    }

    @Override
    protected boolean isThreadAccessAllowed(Thread thread, boolean singleThreaded) {
        return true;
    }

    @Override
    protected CallTarget parse(ParsingRequest request) {
        Source source = request.getSource();
        byte[] bytes = source.getBytes().toByteArray();
        BytecodeFile file = BytecodeFile.parse(bytes);
        String name = source.getPath() != null ? source.getPath() : source.getName();
        return new MainRootNode(this, file, name).getCallTarget();
    }
}
