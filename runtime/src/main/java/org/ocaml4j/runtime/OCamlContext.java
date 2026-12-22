package org.ocaml4j.runtime;

import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.nodes.Node;

/** Per-context state of the OCaml language. */
public final class OCamlContext {
    private static final TruffleLanguage.ContextReference<OCamlContext> REFERENCE =
            TruffleLanguage.ContextReference.create(OCamlLanguage.class);

    final TruffleLanguage.Env env;

    OCamlContext(TruffleLanguage.Env env) {
        this.env = env;
    }

    public static OCamlContext get(Node node) {
        return REFERENCE.get(node);
    }

    public TruffleLanguage.Env env() {
        return env;
    }
}
