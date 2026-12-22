# AGENTS.md

clantic is a Pydantic-inspired Clojure library for data validation, coercion, extra-key stripping, and Malli schema conversion. See README.md for usage.

## Layout

- `src/conao3/clantic.clj`: core schema conversion (`->malli`), coercion, extra-key stripping, `validate`, compiled decoders (`compile-decoder`, `decode-result`, `output-schema`), and custom Malli transformer options (`{:transformer ...}`).
- `src/conao3/clantic/typing.clj`: function-based typing DSL (`ct/str`, `ct/int`, `ct/optional`, etc.).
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

## Release

Requires GitHub environment `clojars` with secret `CLOJARS_DEPLOY_TOKEN`:

```bash
gh workflow run release.yml --repo conao3/clojure-clantic --ref master -f version_bump=minor
```
