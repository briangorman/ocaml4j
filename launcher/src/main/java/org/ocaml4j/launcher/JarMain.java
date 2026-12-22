package org.ocaml4j.launcher;

import java.io.InputStream;

/**
 * Entry point of jars built by `ocamlj jar` / `ocamlj uberjar`: runs the OCaml
 * program stored as the classpath resource ocaml/program.byte.
 */
public final class JarMain {
    public static final String RESOURCE = "ocaml/program.byte";
    /** Runtime settings written by the project tool (e.g. ocamlj.cLibs); -D options override them. */
    public static final String PROPERTIES = "ocaml/runtime.properties";

    private JarMain() {}

    public static void main(String[] args) throws Exception {
        try (InputStream in = JarMain.class.getClassLoader().getResourceAsStream(PROPERTIES)) {
            if (in != null) {
                java.util.Properties p = new java.util.Properties();
                p.load(in);
                for (String k : p.stringPropertyNames()) {
                    if (System.getProperty(k) == null) System.setProperty(k, p.getProperty(k));
                }
            }
        }
        byte[] program;
        try (InputStream in = JarMain.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                System.err.println("ocamlj: this jar does not contain " + RESOURCE);
                System.exit(3);
                return;
            }
            program = in.readAllBytes();
        }
        String name = System.getProperty("ocamlj.programName", "program");
        int status = Main.runOnLargeStack(program, name, args);
        System.out.flush();
        System.exit(status);
    }
}
