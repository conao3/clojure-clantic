# Upgrading from 0.3 to 0.4

Version 0.4 checks input more strictly and converts more schema forms. Schemas and callers that match a row below need a change. See [README.md](../README.md) for the full specification.

## Error data

| 0.3 | 0.4 | What to change |
| --- | --- | --- |
| `ex-data` of a failed `c/validate` always holds the raw input as `:value` | `:value` is absent unless requested | Pass `{:include-value? true}` where a handler reads `:value` |

```clojure
(try
  (c/validate {:age :int} {:age "x"} {:include-value? true})
  (catch Exception e
    (:value (ex-data e))))
;;=> {:age "x"}
```

## Input that is rejected

| Schema | Accepted by 0.3, rejected by 0.4 | What to change |
| --- | --- | --- |
| `:double` | `NaN` and infinities, as numbers or strings | Pass `{:allow-non-finite? true}` |
| `:double` | `" 1.5 "`, `"1.5f"`, `".5"`, `"5."` | Send decimal notation such as `"0.5"`, or use a `:transformer` |
| `:int` | Non-ASCII digits | Send ASCII digits, or use a `:transformer` |
| `:keyword` | `""`, `":admin"`, `"a b"` | Send an EDN identifier such as `"admin"`, or use a `:transformer` |
| `:symbol` | `"nil"` and other strings that are not EDN symbols | Send an EDN symbol name, or use a `:transformer` |
| `:uuid` | Shortened forms such as `"1-1-1-1-1"` | Send the 36-character form |

Malli's string transformer accepts the looser `:double`, `:int`, `:keyword`, and `:symbol` notations, because it runs before the built-in coercion:

```clojure
(require '[malli.transform :as mt])

(c/validate {:ratio :double}
            {:ratio " .5 "}
            {:transformer (mt/string-transformer)})
;;=> {:ratio 0.5}
```

## Input that is accepted

| Schema | Rejected by 0.3, accepted by 0.4 | What to change |
| --- | --- | --- |
| `[:set schema]` | Sequential input such as a JSON array; equal items are merged | Pass `{:set-collision :error}` to report merged items |
| Maps, vectors, and sets | `java.util.Map`, `java.util.List`, and `java.util.Set` values | None |
| `[:enum :active]` | A string naming a keyword member, such as `"active"` | None |

`{:coercion :strict}` accepts only Clojure collections of the declared kind, and also turns off string coercion.

## Schemas

| 0.3 | 0.4 | What to change |
| --- | --- | --- |
| `[:vector schema]`, `[:vector opts schema]`, `[:set opts schema]`, and `[:map-of opts k v]` pass through to Malli without coercion | The item schemas are Clantic schemas: items are coerced and extra keys are removed from map literals | Pass `{:coercion :strict}` when items must not be coerced |
| An invalid `:default` value fails when the key is omitted | It raises an error when the schema is compiled | Correct the default value |
| `:default` is ignored inside vectors, sets, typed maps, and unions | It raises an error when the schema is compiled | Keep `:default` directly on a map field, optionally inside `:validate` |

```clojure
(c/validate {:ids [:vector :int]} {:ids ["1" "2"]})
;;=> {:ids [1 2]}

(c/validate {:ids [:vector :int]} {:ids ["1" "2"]} {:coercion :strict})
;; throws, :errors {:ids [["should be an integer"] ["should be an integer"]]}
```
