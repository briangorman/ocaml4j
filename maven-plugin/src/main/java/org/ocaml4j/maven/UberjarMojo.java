package org.ocaml4j.maven;

import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;

/** `ocamlj uberjar` as a Maven goal (bound to the package phase by default). */
@Mojo(name = "uberjar", defaultPhase = LifecyclePhase.PACKAGE, threadSafe = false)
public class UberjarMojo extends OcamljMojo {
    @Override
    String[] command() {
        return new String[] {"uberjar"};
    }
}
