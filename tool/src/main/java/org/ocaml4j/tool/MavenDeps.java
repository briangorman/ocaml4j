package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.Exclusion;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResult;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResult;
import org.eclipse.aether.supplier.RepositorySystemSupplier;
import org.eclipse.aether.supplier.SessionBuilderSupplier;
import org.eclipse.aether.util.artifact.JavaScopes;
import org.eclipse.aether.util.filter.DependencyFilterUtils;

/** Resolves [maven] dependencies with Maven Resolver into ~/.m2. */
final class MavenDeps {
    private MavenDeps() {}

    record Resolved(String coords, Path file, String sha256) {}

    private static final RemoteRepository CENTRAL =
            new RemoteRepository.Builder("central", "default", "https://repo.maven.apache.org/maven2/").build();

    private static Path localRepo() {
        return Path.of(System.getProperty("user.home"), ".m2", "repository");
    }

    private static <T> T withSession(java.util.function.BiFunction<RepositorySystem, RepositorySystemSession, T> f) {
        RepositorySystem system = new RepositorySystemSupplier().get();
        // SessionBuilderSupplier applies Maven 3's defaults: scopes, optional dependencies
        // excluded, nearest-wins conflict resolution, dependency management.
        try (RepositorySystemSession.CloseableSession session = new SessionBuilderSupplier(system).get()
                .withLocalRepositoryBaseDirectories(localRepo())
                .setSystemProperties(System.getProperties())
                .build()) {
            return f.apply(system, session);
        } finally {
            system.shutdown();
        }
    }

    /** Transitive runtime resolution of "group:artifact" = "version" entries. */
    static List<Resolved> resolve(Map<String, String> deps) {
        if (deps.isEmpty()) return List.of();
        return withSession((system, session) -> {
            CollectRequest collect = new CollectRequest();
            collect.setRepositories(List.of(CENTRAL));
            // Published facades declare these for plain Java consumers. The SDK
            // supplies its own runtime, including when building entirely offline.
            var provided = List.of(new Exclusion("org.ocaml4j", "ocaml4j-core", "*", "*"),
                    new Exclusion("org.ocaml4j", "ocaml4j-launcher", "*", "*"),
                    new Exclusion("org.ocaml4j", "ocaml4j-runtime", "*", "*"));
            for (var e : deps.entrySet()) {
                collect.addDependency(new Dependency(new DefaultArtifact(e.getKey() + ":" + e.getValue()),
                        JavaScopes.RUNTIME, false, provided));
            }
            try {
                DependencyResult r = system.resolveDependencies(session,
                        new DependencyRequest(collect, DependencyFilterUtils.classpathFilter(JavaScopes.RUNTIME)));
                List<Resolved> out = new ArrayList<>();
                for (ArtifactResult ar : r.getArtifactResults()) out.add(of(ar.getArtifact()));
                return out;
            } catch (Exception e) {
                throw new ToolException("resolving Maven dependencies failed: " + e.getMessage());
            }
        });
    }

    /** Resolves exact coordinates from the lockfile (no transitive resolution) and checks checksums. */
    static List<Resolved> resolveLocked(List<Lockfile.MavenEntry> entries) {
        if (entries.isEmpty()) return List.of();
        List<Resolved> local = lockedInLocalRepo(entries);
        if (local != null) return local;
        return withSession((system, session) -> {
            List<ArtifactRequest> reqs = new ArrayList<>();
            for (Lockfile.MavenEntry e : entries) {
                reqs.add(new ArtifactRequest(new DefaultArtifact(e.coords()), List.of(CENTRAL), null));
            }
            try {
                List<Resolved> out = new ArrayList<>();
                List<ArtifactResult> results = system.resolveArtifacts(session, reqs);
                for (int i = 0; i < results.size(); i++) {
                    Resolved r = of(results.get(i).getArtifact());
                    String expected = entries.get(i).sha256();
                    if (expected != null && !r.sha256().equals(expected)) {
                        throw new ToolException("checksum mismatch for " + r.coords() + " (lockfile " + expected
                                + ", downloaded " + r.sha256() + ")");
                    }
                    out.add(r);
                }
                return out;
            } catch (ToolException e) {
                throw e;
            } catch (Exception e) {
                throw new ToolException("resolving locked Maven dependencies failed: " + e.getMessage());
            }
        });
    }

    /**
     * The locked artifacts straight from the local repository, when every one is there with the
     * locked checksum: starting the resolver to find them took most of a no-op build's 0.17 s. null
     * when one is missing or differs (the resolver then downloads it, or reports the mismatch).
     */
    private static List<Resolved> lockedInLocalRepo(List<Lockfile.MavenEntry> entries) {
        List<Resolved> out = new ArrayList<>();
        for (Lockfile.MavenEntry e : entries) {
            Artifact a;
            try {
                a = new DefaultArtifact(e.coords());
            } catch (IllegalArgumentException ex) {
                return null;
            }
            Path f = localRepo();
            for (String part : a.getGroupId().split("\\.")) f = f.resolve(part);
            f = f.resolve(a.getArtifactId()).resolve(a.getVersion()).resolve(a.getArtifactId() + "-" + a.getVersion()
                    + (a.getClassifier().isEmpty() ? "" : "-" + a.getClassifier()) + "." + a.getExtension());
            // a SNAPSHOT installed locally keeps its version in the file name (a downloaded one is
            // timestamped: resolved below); its lock entry has no checksum
            if (!Files.isRegularFile(f)) return null;
            String sha = sha256(f);
            if (e.sha256() != null ? !sha.equals(e.sha256()) : !a.isSnapshot()) return null;
            out.add(new Resolved(e.coords(), f, sha));
        }
        return out;
    }

    static boolean isSnapshot(String coords) {
        try {
            return new DefaultArtifact(coords).isSnapshot();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Installs a jar and its POM into the local repository (~/.m2). */
    static void install(String coords, Path jar, Path pom) {
        withSession((system, session) -> {
            try {
                var req = new org.eclipse.aether.installation.InstallRequest();
                req.addArtifact(new DefaultArtifact(coords).setPath(jar));
                String[] gav = coords.split(":");
                req.addArtifact(new DefaultArtifact(gav[0] + ":" + gav[1] + ":pom:" + gav[2]).setPath(pom));
                system.install(session, req);
                return null;
            } catch (Exception e) {
                throw new ToolException("installing " + coords + " failed: " + e.getMessage());
            }
        });
    }

    /**
     * Deploys a jar and its POM to a remote repository. Credentials come from the environment
     * (OCAMLJ_REPOSITORY_USER, OCAMLJ_REPOSITORY_PASSWORD).
     */
    static void deploy(String coords, Path jar, Path pom, String url) {
        withSession((system, session) -> {
            try {
                var repo = new RemoteRepository.Builder("deploy", "default", url);
                String user = System.getenv("OCAMLJ_REPOSITORY_USER");
                if (user != null) {
                    repo.setAuthentication(new org.eclipse.aether.util.repository.AuthenticationBuilder()
                            .addUsername(user).addPassword(System.getenv("OCAMLJ_REPOSITORY_PASSWORD")).build());
                }
                var req = new org.eclipse.aether.deployment.DeployRequest();
                req.setRepository(repo.build());
                req.addArtifact(new DefaultArtifact(coords).setPath(jar));
                String[] gav = coords.split(":");
                req.addArtifact(new DefaultArtifact(gav[0] + ":" + gav[1] + ":pom:" + gav[2]).setPath(pom));
                system.deploy(session, req);
                return null;
            } catch (Exception e) {
                throw new ToolException("deploying " + coords + " to " + url + " failed: " + e.getMessage());
            }
        });
    }

    /** The POM of an artifact, from the local repository (resolving it if needed). */
    static Path pom(String coords) {
        String[] p = coords.split(":");
        String c = p[0] + ":" + p[1] + ":pom:" + p[p.length - 1];
        return withSession((system, session) -> {
            try {
                return system.resolveArtifact(session, new ArtifactRequest(new DefaultArtifact(c), List.of(CENTRAL), null))
                        .getArtifact().getPath();
            } catch (Exception e) {
                return null;
            }
        });
    }

    private static Resolved of(Artifact a) {
        String coords = a.getGroupId() + ":" + a.getArtifactId() + ":" + a.getExtension()
                + (a.getClassifier().isEmpty() ? "" : ":" + a.getClassifier()) + ":" + a.getVersion();
        return new Resolved(coords, a.getPath(), sha256(a.getPath()));
    }

    static String sha256(Path f) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f)));
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            throw new ToolException("cannot hash " + f + ": " + e.getMessage());
        }
    }
}
