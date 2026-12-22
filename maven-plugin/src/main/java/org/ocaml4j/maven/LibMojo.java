package org.ocaml4j.maven;

import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;

/** `ocamlj lib` as a Maven goal (bound to the package phase by default). */
@Mojo(name = "lib", defaultPhase = LifecyclePhase.PACKAGE, threadSafe = false)
public class LibMojo extends OcamljMojo {
    @Override
    String[] command() {
        return new String[] {"lib"};
    }
}
