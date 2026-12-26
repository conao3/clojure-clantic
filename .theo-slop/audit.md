# Stage 1 evidence

All ten fresh JVMs passed 62 tests and 953 assertions each. No flakes observed.
See baseline.json for timings and api-surface.before.txt for both public namespaces.

The two decoder probes ran against the pinned source with conao3.clantic aliased as c.
The test finding follows from the assertion's truth table. Stage 2 can replay the
probes in audit.json before changing any code.

## S1  Failed set items participate in collision detection

`src/conao3/clantic.cljc:649-654`

Missing key at [0 :x] and value collision at [1]. Detailed validation reports only the collision. The first failed map contributes {:x nil} to the same set used for membership checks. Track successful values separately, as typed maps do.

## S2  Largest accepted JVM limit breaks nonempty and empty collections

`src/conao3/clantic.cljc:621`

:decoder-exception at []. Calling validate gives ArithmeticException (long overflow) as the cause. nat-int? accepts this limit. The checked inc overflows before bounded-count sees the input. Test the upper boundary alongside the infinite sequence case.

## T1  Mixed set error test accepts success

`test/conao3/clantic_test.clj:1431-1432`

some? accepts both the returned map and any non-nil :errors payload. The preceding assertion tests a collision without an invalid item. Keep the mixed input and make the catch path mandatory.

## Review coverage

Reviewed the parser, schema emission, typing helpers, coercion and decoder paths
and the unit, portable, property and hygiene suites. The redundant union work
is measured separately in 10wh.md. No other dead code or duplicate test justified
removal. Portable cases also exercise other runtimes. No sleep calls in src or test,
including victim processes. No purge or implementation change in this stage.
