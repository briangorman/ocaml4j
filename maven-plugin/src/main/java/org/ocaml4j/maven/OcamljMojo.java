package org.ocaml4j.maven;

import java.io.File;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Parameter;

/**
 * Base of the goals: runs an ocamlj command for the ocamlj.toml project in {@code projectDirectory}
 * (default: the Maven project's base directory), in process.
 */
abstract class OcamljMojo extends AbstractMojo {
    /** Directory holding ocamlj.toml. */
    @Parameter(defaultValue = "${project.basedir}", property = "ocamlj.projectDirectory")
    protected File projectDirectory;

    /** The ocaml4j installation (its launcher and runtime jars), as for bin/ocamlj. */
    @Parameter(property = "ocamlj.home", required = true)
    protected File ocamljHome;

    /** Skips the goal. */
    @Parameter(property = "ocamlj.skip", defaultValue = "false")
    protected boolean skip;

    abstract String[] command();

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("ocamlj: skipped");
            return;
        }
        System.setProperty("ocamlj.home", ocamljHome.getAbsolutePath());
        String[] cmd = command();
        getLog().info("ocamlj " + String.join(" ", cmd) + " in " + projectDirectory);
        int status;
        try {
            status = org.ocaml4j.tool.Ocamlj.run(projectDirectory.toPath().toAbsolutePath(), cmd);
        } catch (org.ocaml4j.tool.ToolException e) {
            throw new MojoFailureException("ocamlj " + cmd[0] + ": " + e.getMessage());
        } catch (Exception e) {
            throw new MojoExecutionException("ocamlj " + cmd[0] + " failed", e);
        }
        if (status != 0) throw new MojoFailureException("ocamlj " + cmd[0] + " exited with status " + status);
    }
}
