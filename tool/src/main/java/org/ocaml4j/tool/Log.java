package org.ocaml4j.tool;

/** Progress messages on stderr, so stdout stays the program's. */
final class Log {
    private Log() {}

    static void info(String msg) {
        System.err.println("ocamlj: " + msg);
    }

    private static final boolean TRACE = System.getenv("OCAMLJ_TRACE") != null;

    /** With OCAMLJ_TRACE: the time since the JVM started, at a step of the build. */
    static void phase(String step) {
        if (TRACE) {
            long ms = System.currentTimeMillis() - java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime();
            System.err.println("ocamlj: [" + ms + " ms] " + step);
        }
    }
}
