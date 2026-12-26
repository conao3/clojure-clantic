# AGENTS.md

clantic is a Pydantic-inspired Clojure library for data validation, coercion, extra-key stripping, and Malli schema conversion. See README.md for usage.

## Layout

- `src/conao3/clantic.cljc`: `parse-schema` turns a Clantic schema into one node tree. `emit-malli` (behind `->malli` and `output-schema`) and `compile-node` (behind `validate`, `compile-validator`, `compile-decoder`, and `decode-result`) both read that tree, so add schema syntax in the parser only.
- `src/conao3/clantic/typing.cljc`: function-based typing DSL (`ct/str`, `ct/int`, `ct/optional`, etc.).
- `test/conao3/`: `clojure.test` unit, property-based (`test.check`), and hygiene/doctest suites run via `cognitect.test-runner`.
- `dev/user.clj`: starts `malli.dev/start!` when loading the `:dev` alias.
- `build.clj`: `tools.build` + `deps-deploy` tasks (`jar`, `deploy`, `bump`).

## Conventions

- Keep `(set! *warn-on-reflection* true)` in namespaces using Java interop.
- Annotate functions with `malli.core/=>` and verify tests under `:dev` (which runs `malli.dev/start!`).
- Format Nix files with `nix fmt` and Clojure files with `cljstyle` (`.cljstyle`).
- Default branch is `master`.

## Verification

```bash
nix develop --command make check
nix develop --command make jar
```

CI also runs the tests on JDK 17, 21, and 25 with Clojure 1.11 and 1.12:

```bash
nix develop .#jdk17 --command make test-clojure-1.11
```

## Release

Requires GitHub environment `clojars` with secret `CLOJARS_DEPLOY_TOKEN`:

```bash
gh workflow run release.yml --repo conao3/clojure-clantic --ref master -f version_bump=minor
```

When the Clojars deploy fails after the tag was pushed, deploy the existing tag again. `version_bump` is required by the form and ignored:

```bash
gh workflow run release.yml --repo conao3/clojure-clantic --ref master -f version_bump=patch -f redeploy_tag=vX.Y.Z
```
