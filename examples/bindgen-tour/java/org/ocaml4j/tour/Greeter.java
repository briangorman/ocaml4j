package org.ocaml4j.tour;

import java.util.List;

/** A class of the project itself (java/): ocamlj compiles it before generating bindings, so it is bound too. */
public final class Greeter {
    private Greeter() {}

    public static String greet(String name) {
        return "hello " + name;
    }

    public static List<String> names() {
        return List.of("ada", "grace");
    }
}
