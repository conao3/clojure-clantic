<p align="center"><img src="docs/assets/banner.png" alt="clantic: Validate, coerce, and clean Clojure maps in one call" width="880"></p>

<p align="center"><strong>Validate, coerce, and clean Clojure maps in one call</strong></p>

<p align="center"><a href="https://clojars.org/io.github.conao3/clantic"><img src="https://img.shields.io/clojars/v/io.github.conao3/clantic" alt="Clojars Project"></a> <a href="https://github.com/conao3/clojure-clantic/actions/workflows/ci.yml"><img src="https://github.com/conao3/clojure-clantic/actions/workflows/ci.yml/badge.svg?branch=master" alt="CI"></a> <a href="LICENSE"><img src="https://img.shields.io/github/license/conao3/clojure-clantic" alt="License"></a> <a href="https://github.com/conao3/clojure-clantic/stargazers"><img src="https://img.shields.io/github/stars/conao3/clojure-clantic?style=flat" alt="GitHub stars"></a></p>

<p align="center"><a href="#installation">Installation</a> | <a href="#compiled-decoders">Compiled Decoders</a> | <a href="#options">Options</a> | <a href="#custom-malli-transformers">Transformers</a> | <a href="#malli-interop">Malli Interop</a> | <a href="#schema-reference">Schema Reference</a> | <a href="#typing-dsl">Typing DSL</a> | <a href="#license">License</a></p>

<h1>clantic</h1>

**clantic** blends **Clojure** and **Pydantic**: a data validation and coercion library built on top of [Malli](https://github.com/metosin/malli) that turns plain map schemas into a single validate-and-coerce call.

## The problem: boilerplate around Malli boundaries

At an HTTP, JSON, or CLI boundary, you usually want four things at once: coerce strings into numbers, keywords, UUIDs, or `java.time` values; fill defaults; drop unknown keys; and throw readable field errors on failure.

With raw Malli, even a 4-field map requires nested `[:map ...]` vectors plus manual transformer wiring:

```clojure
(require '[malli.core :as m]
         '[malli.error :as me]
         '[malli.transform :as mt])

(def UserSchema
  [:map
   [:name :string]
   [:age :int]
   [:joined-on [:fn #(instance? java.time.LocalDate %)]]
   [:role {:optional true :default :member} :keyword]])

(def transformer
  (mt/transformer
    mt/strip-extra-keys-transformer
    mt/default-value-transformer
    mt/string-transformer
    (mt/transformer
      {:decoders
       {:local-date #(if (string? %) (java.time.LocalDate/parse %) %)}})))

(let [value (m/decode UserSchema raw-input transformer)]
  (when-not (m/validate UserSchema value)
    (throw (ex-info "Validation failed"
                    {:errors (me/humanize (m/explain UserSchema value))})))
  value)
```

`malli.experimental.lite` shortens the schema syntax, yet you still assemble transformers and `java.time` decoders yourself at every boundary.

## One-call solution

Try it right away with a single Clojure CLI command:

```bash
clojure -Sdeps '{:deps {io.github.conao3/clantic {:mvn/version "0.3.0"}}}' \
  -M -e '(require '\''[conao3.clantic :as c]) (prn (c/validate {:name :string :age :int :role [:default :keyword :member]} {:name "Alice" :age "30" :extra "ignored"}))'
```

Write the schema as a plain Clojure map and call `c/validate`:

```clojure
(require '[conao3.clantic :as c])

(c/validate
  {:name :string
   :age :int
   :joined-on :local-date
   :role [:default :keyword :member]}
  {:name "Alice"
   :age "30"
   :joined-on "2026-01-15"
   :extra "ignored"})
```

### Before (raw boundary input)

```clojure
{:name "Alice"
 :age "30"
 :joined-on "2026-01-15"
 :extra "ignored"}
```

### After (`c/validate` output)

```clojure
{:name "Alice"
 :age 30
 :joined-on #object[java.time.LocalDate "2026-01-15"]
 :role :member}
```

Invalid input throws `clojure.lang.ExceptionInfo` with humanized Malli errors in `ex-data`:

```clojure
(try
  (c/validate {:age :int} {:age "not-a-number"})
  (catch Exception e
    (ex-data e)))
;;=> {:errors {:age ["should be an integer"]}
;;    :schema {:age :int}}
```

The raw input is added to `ex-data` as `:value` only with the option `{:include-value? true}`. When a predicate, transformer, or input operation raised an exception, the first one is available as `ex-cause` for debugging. Return only `:errors` at external boundaries, because `:schema` may hold predicate functions, a cause may hold input values, and `:errors` itself may hold the input keys of typed maps. When error values must never carry input data, use `compile-decoder` and `decode-result` instead.

`c/validate` accepts any Clantic schema, including scalars such as `:int`, collections, unions, and typing functions. It compiles the schema on every call. Compile it once with `c/compile-validator` when the same schema handles many inputs:

```clojure
(def validate-user (c/compile-validator {:name :string :age :int}))

(validate-user {:name "Alice" :age "30"})
;;=> {:name "Alice" :age 30}

(validate-user {:name "Alice" :age "unknown"})
;; throws, :errors {:age ["should be an integer"]}
```

## Installation

Clantic runs on JVM Clojure (JDK 17+, Clojure 1.11+), Babashka and ClojureScript. Add `clantic` from Clojars to your `deps.edn`:

```clojure
{:deps {io.github.conao3/clantic {:mvn/version "0.3.0"}}}
```

To track an unreleased commit on `master`, you can also use a Git dependency with the `io.github.conao3/clantic` coordinate (`:git/url "https://github.com/conao3/clojure-clantic"` and `:git/sha "<commit-sha>"`).

See [Upgrading from 0.3 to 0.4](docs/upgrading-to-0.4.md) for the schemas and callers that need a change.

## Compiled Decoders

Compile a schema once and reuse the opaque `CompiledDecoder` value for each input, such as rows returned by a Grafir resolver:

```clojure
(require '[conao3.clantic :as c])

(def row-decoder
  (c/compile-decoder
    {:name :string
     :score [:default :int 0]
     :badges [{:level :int}]
     :nickname [:optional :string]}))

(c/decode-result row-decoder {:name "Ada" :badges [{:level "2"}]})
;;=> {:ok {:name "Ada" :score 0 :badges [{:level 2}]}}

(c/decode-result row-decoder {:name "Ada" :badges [{:level "invalid"}]})
;;=> {:error [{:path [:badges 0 :level] :code :invalid-value}]}

(c/output-schema row-decoder)
;;=> [:map {:closed true}
;;    [:name :string]
;;    [:score :int]
;;    [:badges [:vector [:map {:closed true} [:level :int]]]]
;;    [:nickname {:optional true} [:maybe :string]]]
```

Defaults are decoded and checked once during compilation, so an invalid default is a compile error. A supplied `nil` is validated as a value and stays present when accepted. Custom predicates run after the underlying value is decoded, with defaults filled and extra keys removed from Clantic map literals.

An issue contains a path and one of these codes:

| Code | Meaning |
| --- | --- |
| `:missing-key` | A required map entry was absent |
| `:invalid-value` | The value failed its type or constraint check |
| `:predicate-failed` | A custom Clantic predicate rejected the decoded value |
| `:key-collision` | Two input keys decoded to the same typed-map key |
| `:value-collision` | Two set items decoded to the same value with `{:set-collision :error}` |
| `:too-many-items` | A collection exceeded `:max-items` |
| `:max-depth-exceeded` | Input to a recursive schema exceeded a path length of 256 |
| `:decoder-exception` | A predicate, transformer, or input operation raised an exception |

Paths start at `[]` and use declared field names and zero-based collection indices. Typed maps (`:map-of`) use the entry's iteration index followed by `:key` or `:value` so input keys stay out of error results. Both `:set` and `:map-of` indices follow input iteration order (which is unspecified for unsorted Clojure hash maps and sets). Typed-map key collisions are reported as errors instead of silently overwriting a value; sets deduplicate unless `{:set-collision :error}` is given. Unions use the first successful branch and combine distinct issues when every branch fails.

`output-schema` returns a Malli form for the successful value, with literal Clantic maps closed recursively and defaulted entries marked required. It retains the underlying shape of `[:validate ...]` for consumers such as Grafir and cljsound, while the decoder enforces the predicate at runtime. Malli forms passed through directly keep their own validation rules and report failures at the containing path in `decode-result`. Forms containing JVM predicates or regex objects require a Clojure runtime and may be outside static tools' supported schema subset.

## Discriminated unions

Use `[:dispatch key branches]` or `(ct/dispatch key branches)` for maps with a tag. The compiler builds a lookup table and runs only the selected branch. Each branch supplies the other fields. Clantic adds the required keyword key and retains the tag in the decoded map.

```clojure
(require '[conao3.clantic :as c])

(def event
  [:dispatch :kind
   {:created {:id :int}
    :deleted {:reason [:optional :string]}}])

(def decode-event (c/compile-decoder event {:key-fn name}))

(c/decode-result decode-event {"kind" "created" "id" "42"})
;;=> {:ok {:kind :created :id 42}}

(c/decode-result decode-event {"kind" "unknown"})
;;=> {:error [{:path [:kind] :code :unknown-discriminator}]}

(c/decode-result decode-event {})
;;=> {:error [{:path [:kind] :code :missing-key}]}
```

Tags are keywords or strings with distinct JSON spellings. Lax decoding accepts a keyword tag as its string spelling, including its namespace. Strict decoding requires the exact tag. Lookup uses the raw input tag before leaf transformers. The discriminator path uses the declared key even when `:key-fn` changes the input key.

## JSON Schema

`c/->json-schema` returns a Draft 2020-12 map with string keys for a JSON encoder. The default input mode describes model types and required fields. Output mode closes maps and requires defaulted keys. The `:closed` option overrides map closure in either mode.

```clojure
(def model {:id :int :active [:default :boolean true]})

(get (c/->json-schema model) "required")
;;=> ["id"]

(get (c/->json-schema model {:mode :output}) "additionalProperties")
;;=> false
```

Dispatch exports as `oneOf` with a required single-value enum on each branch. Recursive models use `$defs` and `$ref`. Qualified keywords retain their namespace as `namespace/name`. Custom predicates contribute their underlying shape. Coercions, key transformations and predicate execution remain decoder behavior.

## Options

`validate`, `compile-validator`, and `compile-decoder` take the same options map:

| Option | Default | Effect |
| --- | --- | --- |
| `:transformer` | none | Malli transformer applied to leaves before built-in coercion |
| `:coercion` | `:lax` | `:strict` disables built-in coercion and accepts only Clojure maps, sequential collections, and sets |
| `:key-fn` | none | Function from a declared map key to its input key |
| `:allow-non-finite?` | `false` | Accept `NaN`, `Infinity`, and `-Infinity` for `:double` |
| `:max-items` | none | Largest accepted size of each vector, set, and typed map |
| `:set-collision` | `:dedupe` | `:error` reports set items that become equal after decoding |
| `:include-value?` | `false` | Add the raw input to `ex-data` as `:value` (`validate` and `compile-validator` only) |

In `:lax` mode, `java.util.Map`, `java.util.List`, and `java.util.Set` values decode to Clojure collections. Set `:max-items` for untrusted input; it also stops on infinite lazy sequences.

`:key-fn` reads string or renamed keys directly, without turning untrusted input keys into keywords. Results and issue paths use the declared keys, and so do `:default` values:

```clojure
(require '[clojure.string :as str])

(c/validate {:user-id :int :status [:enum :active :inactive] :tags [:set :keyword]}
            {"user_id" "1" "status" "active" "tags" ["admin"]}
            {:key-fn #(str/replace (name %) "-" "_")})
;;=> {:user-id 1 :status :active :tags #{:admin}}
```

## Custom Malli Transformers

Pass a Malli transformer to either entry point to extend coercion without changing the schema:

```clojure
(require '[malli.transform :as mt])

(def options {:transformer (mt/string-transformer)})
(def schema {:batch [:map [:count :int]]})

(c/validate schema {:batch {:count "2"}} options)
;;=> {:batch {:count 2}}

(c/decode-result (c/compile-decoder schema options) {:batch {:count "2"}})
;;=> {:ok {:batch {:count 2}}}
```

The transformer runs on converted Malli leaves, including the full contents of a directly supplied Malli form. It runs before Clantic's built-in coercion and validation checks, and also applies to inserted defaults. Clantic map, vector, set, and union shorthand still controls structure and stripping. An omitted optional field or an explicit `nil` in an optional field does not run its inner transformer.

## Malli Interop

Every `clantic` schema converts to a standard Malli schema with `c/->malli`, so you can reuse the same definitions with `malli.json-schema`, `malli.generator`, Reitit, or static checkers like [cljsound](https://github.com/conao3/rust-cljsound):

```clojure
(c/->malli {:name :string
            :age [:optional :int]
            :role [:default :keyword :user]})
;;=> [:map
;;    [:name :string]
;;    [:age {:optional true} [:maybe :int]]
;;    [:role {:optional true} :keyword]]

;; Emit closed map schemas recursively (useful for strict Malli or cljsound contracts)
(c/->malli {:user {:name :string}} {:closed true})
;;=> [:map {:closed true}
;;    [:user [:map {:closed true}
;;            [:name :string]]]]
```

`c/->malli` describes accepted input keys by default (`{:mode :input}`), so `:default` map fields carry `{:optional true}`. `{:mode :output}` describes decoded values instead, where maps are closed and defaulted fields are required. It returns the same form as `c/output-schema`:

```clojure
(c/->malli {:name :string :role [:default :keyword :user]} {:mode :output})
;;=> [:map {:closed true}
;;    [:name :string]
;;    [:role :keyword]]
```

## Schema Reference

### Primitive Types

| Type | Description | Coercion Example |
| --- | --- | --- |
| `:string` | String values | `"hello"` -> `"hello"` |
| `:int` | Integer values | `"42"` -> `42` |
| `:double` | Finite floating-point values | `"3.14"` -> `3.14`, `3` -> `3.0` |
| `:boolean` | Boolean values | `"true"` -> `true`, `"false"` -> `false` |
| `:keyword` | Clojure keywords | `"foo"` -> `:foo` |
| `:symbol` | Clojure symbols | `"foo"` -> `foo` |
| `:uuid` | UUID values | `"550e8400-..."` -> `#uuid "550e8400-..."` |
| `:nil` | Nil values | `nil` -> `nil` |
| `:any` | Any value, unchanged | none |

String coercion accepts one canonical notation per type:

- `:int` takes an optional sign and ASCII digits.
- `:double` takes finite ASCII decimal notation such as `"-1.5"` or `"2e3"`. Whitespace, `"1.5f"`, hexadecimal notation, and `"1e999"` are rejected.
- `:keyword` and `:symbol` take identifiers that read back from EDN as the same value, such as `"foo"` or `"app/foo"`. Strings such as `""`, `":admin"`, or `"user :admin true"` are rejected. Use a `:transformer` to convert free-form text.
- `:uuid` takes the 36-character form.

Registered Malli predicate functions such as `int?`, `string?`, and `pos-int?` can also be used directly as leaf schemas.

### Date and Time Types

Clojure and Babashka decode to the Java classes below. ClojureScript validates and retains ISO strings, with a four-digit year for dates and a required offset or `Z` for offset date-times.

| Type | Java Class | JSON Schema Format | Coercion Example |
| --- | --- | --- | --- |
| `:local-date` | `java.time.LocalDate` | `"date"` | `"2024-01-15"` |
| `:local-time` | `java.time.LocalTime` | `"time"` | `"10:30:00"` |
| `:local-date-time` | `java.time.LocalDateTime` | `"date-time"` | `"2024-01-15T10:30:00"` |
| `:offset-date-time` | `java.time.OffsetDateTime` | `"date-time"` | `"2024-01-15T10:30:00+09:00"` |

```clojure
(c/validate {:date :local-date}
            {:date "2024-01-15"})
;;=> {:date #object[java.time.LocalDate "2024-01-15"]}
```

### Composite Types

```clojure
;; Nested maps (extra keys are stripped at every level)
(c/validate {:user {:name :string :age :int}}
            {:user {:name "Alice" :age "30" :unused true}})
;;=> {:user {:name "Alice" :age 30}}

;; Vectors
(c/validate {:ids [:int] :users [{:name :string}]}
            {:ids ["1" "2" "3"] :users [{:name "Alice" :extra 1}]})
;;=> {:ids [1 2 3] :users [{:name "Alice"}]}

;; Sets
(c/validate {:tags [:set :keyword]}
            {:tags #{"a" "b"}})
;;=> {:tags #{:a :b}}

;; Sequential input such as a JSON array is accepted for a set
(c/validate {:tags [:set :keyword]}
            {:tags ["a" "b" "a"]})
;;=> {:tags #{:a :b}}

;; Typed maps
(c/validate {:scores [:map-of :string :int]}
            {:scores {"alice" "100" "bob" "85"}})
;;=> {:scores {"alice" 100 "bob" 85}}
```

`:vector`, `:set`, and `:map-of` accept a Malli property map. Items are coerced first, and then the constraints are checked on the decoded collection:

```clojure
(c/validate {:ids [:vector {:min 1 :max 3} :int]} {:ids ["1" "2"]})
;;=> {:ids [1 2]}

(c/validate {:ids [:vector {:min 1} :int]} {:ids []})
;; throws, :errors {:ids ["should have at least 1 elements"]}
```

### Recursive Schemas

A function schema may refer to itself or to other function schemas from inside a map, vector, set, or typed map. `c/->malli` and `c/output-schema` express the recursion as a local registry with `:ref` schemas:

```clojure
(defn Tree []
  {:value :int
   :children [:default [Tree] []]})

(c/validate Tree {:value "1" :children [{:value "2"}]})
;;=> {:value 1 :children [{:value 2 :children []}]}
```

### Unions and Enums

```clojure
;; First matching branch wins when coercion succeeds
(c/validate {:id [:or :int :string]} {:id "42"})
;;=> {:id 42}

(c/validate {:id [:or :string :int]} {:id "42"})
;;=> {:id "42"}

;; Inline or predefined enum values
(def StatusEnum ["active" "inactive" "pending"])
(c/validate {:status [:enum StatusEnum]} {:status "active"})
;;=> {:status "active"}

;; A string selects the keyword member with the same name
(c/validate {:status [:enum :active :inactive]} {:status "active"})
;;=> {:status :active}

;; A property map keeps a sequential value literal instead of expanding it
(c/validate {:pair [:enum {} [1 2]]} {:pair [1 2]})
;;=> {:pair [1 2]}
```

A union accepts Malli properties such as `[:or {:error/message "should be an id"} :int :uuid]`. Because a map can also be a union branch, a leading map counts as properties only when every key is a Malli property key in the `error`, `gen`, `json-schema`, `swagger`, `openapi`, `decode`, or `encode` namespace.

### Optional Fields and Defaults

```clojure
;; Optional key can be omitted or nil
(c/validate {:name :string :age [:optional :int]} {:name "Alice"})
;;=> {:name "Alice"}

(c/validate {:name :string :age [:optional :int]} {:name "Alice" :age nil})
;;=> {:name "Alice" :age nil}

;; Default values are coerced and checked when the key is absent
(c/validate {:name :string :age [:default :int "0"]} {:name "Alice"})
;;=> {:name "Alice" :age 0}
```

A supplied `nil` is not replaced by a default. It is accepted only when the field schema allows it. `[:nullable schema]` accepts `nil` while the key itself stays required:

```clojure
(c/validate {:age [:nullable :int]} {:age nil})
;;=> {:age nil}

(c/validate {:age [:nullable :int]} {})
;; throws, :errors {:age ["missing required key"]}
```

`:default` is only valid as a map field schema, optionally wrapped in `:validate`. Using it elsewhere, or with a value its schema rejects, raises an error when the schema is compiled.

### Constrained Types

Primitive types accept a Malli property map. Values are coerced first, and then the constraints are checked:

```clojure
(c/validate {:age [:int {:min 0 :max 120}]
             :ratio [:double {:min 0.0 :max 1.0}]
             :name [:string {:min 1 :max 100}]
             :slug [:re #"^[a-z]+$"]}
            {:age "30" :ratio "0.5" :name "Alice" :slug "alice"})
;;=> {:age 30 :ratio 0.5 :name "Alice" :slug "alice"}

(c/validate {:age [:int {:min 0 :max 120}]} {:age "121"})
;; throws, :errors {:age ["should be at most 120"]}
```

### Custom Validators

`[:validate schema pred]` and `[:validate schema pred error-message]` coerce with `schema`, and then run `pred` on the result. Use them on a single field:

```clojure
(c/validate {:age [:validate :int even? "must be even"]} {:age "3"})
;; throws, :errors {:age ["must be even"]}
```

Wrap a map schema to check several fields together, either as a nested field or as the whole model. Defaults are filled in before `pred` runs, and `pred` only runs once every field is valid:

```clojure
(def Range
  [:validate {:min :int :max [:default :int 10]}
   #(<= (:min %) (:max %))
   "min must be <= max"])

(c/validate Range {:min "5"})
;;=> {:min 5 :max 10}

(c/validate Range {:min "11"})
;; throws, :errors ["min must be <= max"]

(c/validate Range {})
;; throws, :errors {:min ["missing required key"]}

(c/validate {:range Range} {:range {:min 20 :max 5}})
;; throws, :errors {:range ["min must be <= max"]}
```

Validators compose: `[:validate Range pred2 msg2]` runs `Range` first. They also work inside or outside `:optional` and `:default`, as well as inside vectors, `:map-of`, and `:set`. `c/->malli` converts them to `[:and schema [:fn {:error/message msg} pred]]`.

## Typing DSL

If you prefer editor completion and symbol checks over raw keywords, use `conao3.clantic.typing`:

```clojure
(require '[conao3.clantic :as c]
         '[conao3.clantic.typing :as ct])

(c/validate {:name ct/str
             :age (ct/default ct/int 0)
             :ids (ct/seq ct/int)
             :tags (ct/set-of ct/keyword)
             :headers (ct/map-of ct/keyword ct/str)
             :id (ct/union ct/int ct/str)
             :status (ct/enum "active" "inactive")
             :nickname (ct/optional ct/str)}
            {:name "Alice"
             :ids ["1" "2"]
             :tags #{"admin"}
             :headers {"x-req" "1"}
             :id "42"
             :status "active"})
```

| Symbol | Returns | Description |
| --- | --- | --- |
| `ct/str` | `:string` | String type |
| `ct/int` | `:int` | Integer type |
| `ct/double` | `:double` | Floating-point type |
| `ct/bool` | `:boolean` | Boolean type |
| `ct/keyword` | `:keyword` | Keyword type |
| `ct/symbol` | `:symbol` | Symbol type |
| `ct/uuid` | `:uuid` | UUID type |
| `(ct/str opts)` | `[:string opts]` | Constrained string, e.g., `{:min 1}` |
| `(ct/int opts)` | `[:int opts]` | Constrained integer, e.g., `{:min 0 :max 120}` |
| `(ct/double opts)` | `[:double opts]` | Constrained floating-point number |
| `(ct/bool opts)` | `[:boolean opts]` | Constrained boolean |
| `(ct/keyword opts)` | `[:keyword opts]` | Constrained keyword |
| `(ct/symbol opts)` | `[:symbol opts]` | Constrained symbol |
| `(ct/uuid opts)` | `[:uuid opts]` | Constrained UUID |
| `(ct/re pattern)` | `[:re pattern]` | String matching a regex |
| `ct/nil-type` | `:nil` | Nil only |
| `ct/any` | `:any` | Any value |
| `ct/local-date` | `:local-date` | `java.time.LocalDate` |
| `ct/local-time` | `:local-time` | `java.time.LocalTime` |
| `ct/local-date-time` | `:local-date-time` | `java.time.LocalDateTime` |
| `ct/offset-date-time` | `:offset-date-time` | `java.time.OffsetDateTime` |
| `(ct/seq schema)` | `[schema]` | Vector of values |
| `(ct/seq schema opts)` | `[:vector opts schema]` | Constrained vector, e.g., `{:min 1}` |
| `(ct/set-of schema)` | `[:set schema]` | Set of values |
| `(ct/set-of schema opts)` | `[:set opts schema]` | Constrained set |
| `(ct/map-of k v)` | `[:map-of k v]` | Map with typed keys and values |
| `(ct/map-of k v opts)` | `[:map-of opts k v]` | Constrained typed map |
| `(ct/union s & more)` | `[:or ...]` | Union type (one or more branches) |
| `(ct/enum v & more)` | `[:enum ...]` | Enum type (one or more values) |
| `(ct/optional schema)` | `[:optional schema]` | Optional field |
| `(ct/nullable schema)` | `[:nullable schema]` | Nil or a value; the key stays required |
| `(ct/default schema v)` | `[:default schema v]` | Field with default value |
| `(ct/validate schema pred)` | `[:validate schema pred]` | Custom validator |
| `(ct/validate schema pred msg)` | `[:validate schema pred msg]` | Custom validator with error message |

## Development

Run the shared suite with `make test-bb` (Babashka and Clojure CLI) or `make test-cljs` (Node.js and Clojure CLI). The JVM suite includes the same tests.

```bash
nix develop --command make check   # Format check, clj-kondo, and tests
nix develop --command make jar     # Build jar and pom.xml under target/
nix develop --command make repl    # Start nREPL with CIDER middleware

# Run the tests on another JDK (17, 21, 25) and Clojure (1.11, 1.12)
nix develop .#jdk17 --command make test-clojure-1.11
```

## License

Apache-2.0. See [LICENSE](LICENSE).
