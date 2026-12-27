<p align="center"><img src="docs/assets/banner.png" alt="clantic: Validate, coerce, and clean Clojure maps in one call" width="880"></p>
<p align="center"><strong>Validate, coerce, and clean Clojure maps in one call</strong></p>
<p align="center"><a href="https://clojars.org/io.github.conao3/clantic"><img src="https://img.shields.io/clojars/v/io.github.conao3/clantic" alt="Clojars Project"></a> <a href="https://github.com/conao3/clojure-clantic/actions/workflows/ci.yml"><img src="https://github.com/conao3/clojure-clantic/actions/workflows/ci.yml/badge.svg?branch=master" alt="CI"></a> <a href="LICENSE"><img src="https://img.shields.io/github/license/conao3/clojure-clantic" alt="License"></a> <a href="https://github.com/conao3/clojure-clantic/stargazers"><img src="https://img.shields.io/github/stars/conao3/clojure-clantic?style=flat" alt="GitHub stars"></a></p>
<p align="center"><a href="#quick-start">Quick start</a> | <a href="#before-and-after">Before and after</a> | <a href="#features">Features</a> | <a href="#documentation">Documentation</a> | <a href="#license">License</a></p>
<h1>clantic</h1>

Validating untrusted input at an API boundary with raw Malli usually means chaining a default-value transformer, a string/JSON coercion transformer, an extra-key stripper, a validator, and an error humanizer in every handler. `clantic` combines all of those steps into a single CLJC call that runs on JVM Clojure (JDK 17+), Babashka, and ClojureScript. You pass a Malli schema and a raw map, and get back clean, coerced data or structured errors.

## Quick start

Add `clantic` to `deps.edn`:

```clojure
{:deps {io.github.conao3/clantic {:mvn/version "0.3.0"}}}
```

Validate, coerce, apply defaults, and strip unknown keys in one call:

```clojure
(require '[conao3.clantic :as clantic])

(def User
  [:map
   [:name :string]
   [:age :int]
   [:role {:default "member"} :string]])

(clantic/validate User {:name "Alice" :age "30" :extra "ignored"})
;; => {:name "Alice", :age 30, :role "member"}
```

## Before and after

With raw Malli, each boundary repeats transformer assembly and error handling:

```clojure
;; Before: raw Malli pipeline
(require '[malli.core :as m]
         '[malli.transform :as mt]
         '[malli.error :as me])

(def transformer
  (mt/transformer
    mt/default-value-transformer
    mt/string-transformer
    mt/strip-extra-keys-transformer))

(let [decoded (m/decode User input transformer)]
  (if (m/validate User decoded)
    decoded
    (throw (ex-info "Invalid input"
                    {:errors (me/humanize (m/explain User decoded))}))))
```

With `clantic`, the same behavior is a single expression:

```clojure
;; After: one call
(clantic/validate User input)
```

## Features

- **Single-call boundary handling**: `clantic/validate` applies defaults, coerces values, strips extra keys, and raises structured errors on invalid input.
- **Pre-compiled hot paths**: `compile-validator` and `compile-decoder` pre-compile schemas for repeated calls in tight loops or HTTP handlers.
- **Non-throwing result mode**: `decode-result` returns structured success or error values without exceptions.
- **JSON Schema export**: `->json-schema` converts Malli schemas into JSON Schema maps for OpenAPI or external tooling.
- **Typing helpers**: `conao3.clantic.typing` provides reusable schema constructors for common boundary shapes.
- **Cross-platform CLJC**: Tested on JVM Clojure (JDK 17+), Babashka, and ClojureScript.

## Documentation

API details, custom transformer options, error formats, and `conao3.clantic.typing` examples are in [docs/reference.md](docs/reference.md).

## License

Licensed under the [Apache License 2.0](LICENSE).
