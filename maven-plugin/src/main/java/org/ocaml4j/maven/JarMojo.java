package org.ocaml4j.maven;

import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;

/** `ocamlj jar` as a Maven goal (bound to the package phase by default). */
@Mojo(name = "jar", defaultPhase = LifecyclePhase.PACKAGE, threadSafe = false)
public class JarMojo extends OcamljMojo {
    @Override
    String[] command() {
        return new String[] {"jar"};
    }
}
