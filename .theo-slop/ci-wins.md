# CI execution audit

## One duplicate test invocation

In ci.yml, check runs make check, which depends on test. The default shell
in flake.nix uses JDK 25 and deps.edn selects Clojure 1.12.8. The compatibility
cell for 25 and 1.12 runs the same dev suite with an override to that exact
version. Keep the matrix and replace make check in the check job with
make format-check lint. Preserve the JAR build and production load check.

One less test JVM saves an estimated **7.060 execution seconds per run**
using the ten-run local median in baseline.json. This is a JDK 21 proxy for
JDK 25, excluding dependency downloads, queue wait and runner provisioning.
Parallel execution means elapsed workflow savings may be smaller.

Both ci.yml and release.yml already set concurrency and job timeouts.
Neither forces --max-jobs 1 or explicitly caches Maven, Gitlibs or Nix
store contents. No measured cache-hit or shell startup delta is available,
so no seconds credited. Release builds before tagging and deploys from the
tag in a separate environment. Retain both boundaries. No action changes.
