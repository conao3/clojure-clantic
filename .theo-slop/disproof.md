# Stage 2 independent disproof

Reviewed `d08b188da7a0302bf5287e8a31af10ef08d8b735`. All three audit findings and both separate candidates survived. None were disproved or vetoed. No actions.lock change is needed.

All five JVM suites passed with dev instrumentation in a temporary copy (62 tests, 953 assertions). Both namespaces matched all 32 snapshot symbols and arglists, including ->CompiledDecoder. Preserve the opaque decoder, typing helpers, public signatures and documented results. No sleep calls were found in src or test. No proposal changes victim timing. Cache and release changes lack measured benefits and receive no credit.

## S1 Failed set members cause false collisions (survived)

`src/conao3/clantic.cljc:649-654`

With [:set {:x [:nullable :int]}] and :set-collision :error, [{} {:x nil}] gives :missing-key at [0 :x] and :value-collision at [1]. Reversing the input leaves just the missing key. Two valid {:x nil} items correctly collide. The reducer checks only the current child's success and stores failed partial values in the membership set. The false collision masks the missing key in validate. Track successful members separately while retaining failed values for humanization.

## S2 Accepted collection limit overflows (survived)

`src/conao3/clantic.cljc:621`

The option predicate at line 863 accepts Long/MAX_VALUE. For [:int], both [] and [1] yield :decoder-exception at [] and validate wraps ArithmeticException (long overflow). Both succeed one below the limit. Checked inc runs before bounded-count in the shared vector, set and typed-map path. Preserve the accepted range and the infinite sequence guard tested at clantic_test.clj:1409.

## T1 Mixed error assertion passes on success (survived)

`test/conao3/clantic_test.clj:1431-1432`

For [1 "1" "x"], validate throws with :errors {:ids ["multiple input items resolve to the same value"]}. A normal {:ids #{1}} return also satisfies some?. The adjacent exact checks cover decode-result and a different two-item input. Require the exception and check its payload. Preserve the compact check for both issues. This is a concrete false positive in the test.

## CI1 Duplicate JVM suite (survived)

`.github/workflows/ci.yml`

make -n check test-clojure-1.12 confirms two Cognitect runs with :dev. flake.nix:42-45 selects the same JDK 25 shell and deps.edn:4,16 selects 1.12.8 with or without the override. Keep all six matrix cells. In the check job alone use make format-check lint and retain the JAR and production smoke steps. This removes one suite invocation. The baseline median of 7.060 seconds is a local JDK 21 proxy. Parallel wall time savings are unknown.

## 10WH1 Skip compact union failure value merging (survived)

`src/conao3/clantic.cljc:762-780`

An in-memory guard on the union update yielded a median 109.03x and minimum 81.39x for the malformed vector only. decode-result returns distinct issues on failure. Keep merge-errors, detailed merging for compile-validator and the typed-map merge at line 682. A nested union preserved missing keys at [:x :a] and [:x :b]. A third successful [:int] branch still returned [1]. Limit the change to this call site. Do not replace the shared helper.

### Union benchmark

OpenJDK 21, Clojure 1.12.8, Malli 0.20.4, fixed 256 MiB heap without dev instrumentation. Compile A before reloading compile-union-node in memory and B after changing its failure threading form from -> to cond-> with (:detailed? env) guarding only the update. Use the 10wh.md input and exact assertion for 500 calls per batch. After six warmup pairs, alternate AB and BA starting with AB. JSON records nanoseconds in A,B order. The median uses paired A/B ratios.
