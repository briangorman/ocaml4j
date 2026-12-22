package org.ocaml4j.maven;

import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;

/** `ocamlj test` as a Maven goal (bound to the test phase by default). */
@Mojo(name = "test", defaultPhase = LifecyclePhase.TEST, threadSafe = false)
public class TestMojo extends OcamljMojo {
    @Override
    String[] command() {
        return new String[] {"test"};
    }
}
