# Publishing ocaml4j

## Documentation

A push to `main` builds the website, checks its links and deploys it to
[ocaml4j.org](https://ocaml4j.org/) through GitHub Pages. The Pages source is
GitHub Actions. The site has its own workflow so documentation can ship independently
of the compiler tests.

## Maven Central credentials

In the [Central Portal](https://central.sonatype.com/), verify the `org.ocaml4j`
namespace using the DNS TXT record supplied by Sonatype. Generate a Central
Portal user token for an account with publishing rights. Publish the signing
key's public part to a [supported keyserver](https://central.sonatype.org/publish/requirements/gpg/).

In GitHub, open **Settings → Environments → maven-central**. This environment
allows deployments from tags matching `v*`. Add these environment secrets.

| Secret | Value |
| --- | --- |
| `CENTRAL_USERNAME` | Username from the Central Portal token |
| `CENTRAL_PASSWORD` | Password from the same token |
| `GPG_PRIVATE_KEY` | ASCII-armored private signing key, including the header and footer |
| `GPG_PASSPHRASE` | Passphrase for the signing key |

The workflow uses GitHub's built-in token to create releases. Keep the signing
key and Central token out of the repository.

## Release a version

1. Update the parent and module versions, examples, lockfiles and release notes.
2. Merge to `main` and check CI. Tag the exact commit you want to release.

```sh
git switch main
git pull --ff-only
python3 scripts/central.py check v5.5.2-alpha-2
git tag -a v5.5.2-alpha-2 -m "ocaml4j 5.5.2-alpha-2"
git push origin v5.5.2-alpha-2
```

Pushing the tag authorizes automatic publication. The release workflow checks
the tag against the POMs, runs CI, and tests one SDK JAR on Linux and macOS.
It signs the parent POM, modules, sources, Javadoc and three native bridge
classifiers and uploads one [Central Portal bundle](https://central.sonatype.org/publish/publish-portal-api/).
After Central reports `PUBLISHED`, GitHub publishes the SDK JAR, Linux x86-64
Dune archive and SHA-256 checksums. Versions with a hyphen are prereleases.

If the Central job stops after upload, check the deployment ID from its log in
the portal before retrying. Published versions are immutable. If only the GitHub
release job failed, rerun that job so the Central upload is skipped.
