package org.ocaml4j.maven;

import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;

/** `ocamlj build` as a Maven goal (bound to the compile phase by default). */
@Mojo(name = "build", defaultPhase = LifecyclePhase.COMPILE, threadSafe = false)
public class BuildMojo extends OcamljMojo {
    @Override
    String[] command() {
        return new String[] {"build"};
    }
}
