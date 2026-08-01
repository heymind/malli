# ClojureDart

Malli's core namespaces run on [ClojureDart](https://github.com/Tensegritics/ClojureDart),
a port of Clojure that compiles to Dart — target Flutter apps or plain Dart
CLI/server programs with the same schemas.

## Status

Verified with ClojureDart `81b5c03a` and Dart SDK 3.12:

| Namespace | Status | Notes |
| --- | --- | --- |
| `malli.core` | works | schema, validate, parse/unparse, encode/decode, ast, deref |
| `malli.transform` | works | all bundled transformers |
| `malli.util` | works | |
| `malli.registry` | works | `var-registry` degrades to never matching (no runtime vars on Dart) |
| `malli.destructure` | works | |
| `malli.dot` | works | |
| `malli.plantuml` | works | |
| `malli.sci` | degraded | sci can't run on Dart; the evaluator falls back to the designed `fail!` path |
| `malli.error` | not yet | fails Dart compilation |
| `malli.provider` | not yet | uses bare `catch _`, unsupported by the cljd compiler |
| `malli.json-schema`, `malli.swagger` | not yet | use `var?`, unavailable on cljd |
| `malli.generator` | not yet | needs a ClojureDart port of test.check |

## Getting started

Add malli to a ClojureDart project's `deps.edn` and mark it as a Dart (or
Flutter) project via `:cljd/opts`:

```clojure
{:paths ["src"]
 :deps {tensegritics/clojuredart
        {:git/url "https://github.com/tensegritics/ClojureDart.git"
         :sha "81b5c03a55cf52b21dc0be8ccfa4827b9889f488"}
        metosin/malli {:local/root ".."}} ;; or a git dep
 :aliases {:cljd {:main-opts ["-m" "cljd.build"]}}
 :cljd/opts {:kind :dart             ;; :flutter for Flutter apps
             :main my-app.main}}
```

Then:

```bash
clojure -M:cljd init        # one-time project setup
clojure -M:cljd compile     # compile :main to Dart
dart lib/main.dart          # run it
```

Schemas work as on any other host:

```clojure
(ns my-app.main
  (:require [malli.core :as m]
            [malli.transform :as mt]))

(def User [:map [:name :string] [:age {:optional true} :int]])

(defn main []
  (m/validate User {:name "kikka"})                    ;; => false
  (m/decode User {:name "kikka" :age "42"} mt/string-transformer))
```

## Running the tests

`test-cljd/` is a Dart-SDK-only ClojureDart project (`:kind :dart`, no Flutter)
that references malli via `:local/root ".."` and puts the shared `.cljc` test
suites on its classpath. The `build-cljd` job in `.github/workflows/clojure.yml`
runs it on every PR:

```bash
cd test-cljd
clojure -M:cljd init
clojure -M:cljd test \
  malli-cljd.order-probe-test \
  malli.assert-test \
  malli.destructure-test \
  malli.dot-test \
  malli.plantuml-test \
  malli.registry-test \
  malli.util-test
```

`malli-cljd.order-probe-test` is a cljd-only regression test pinning down
`:catn` unparse child order (see below).

## Porting notes

The port keeps a single source tree: all host differences are isolated behind
reader conditionals (`#?(:cljd ...)`) and the files stay readable on the JVM
and ClojureScript. Things worth knowing when hacking on malli with cljd:

- **No insertion-ordered maps.** ClojureDart hash maps do not preserve
  insertion order. Order-sensitive code iterates vectors of key/child pairs
  instead: the `:catn` unparser (scrambled children otherwise) and
  `malli.dot`'s attribute printing.
- **`Tag`/`Tags` are `deftype`s, not records.** A record field named `values`
  collides with `dart:core` `Map.values`. The deftypes implement value-based
  `ILookup`/`IEquiv`/`IHash` and cache their hash in a mutable field, following
  `cljd.core`'s own convention (`PersistentVector`, `Keyword`).
- **Exceptions are `dynamic`.** `(catch dynamic _ ...)` replaces
  `Exception`/`js/Error` catches.
- **No runtime vars.** `var?`/`resolve` don't exist; `malli.registry/var-registry`
  never matches and `-reference?` treats vars as unresolvable.
- **No sci.** `malli.sci/evaluator` returns the caller-supplied `fail!` fn.
- **`List` instead of arrays.** Entry parsing and the regex caches use
  growable/fixed `dart:core` `List`s (`List.filled`, `.sublist`) where clj/cljs
  use `object-array`. Type hints are written `^List` — the `^#/(List dynamic)`
  reader literal would make the files unreadable on JVM Clojure.
- **Hinted hot paths.** The regex drivers' stacks, `Tag`/`Tags` equality and
  the number/`DateTime` branches in transformers are type-hinted so the build
  is free of cljd *dynamic warnings* (reflection-like dynamic dispatch).
- **Def metadata is host-evaluated.** cljd resolves `def` metadata as Dart
  types, so hints like `^DateTimeFormatter` can't appear in metadata position;
  they only guarded cold date-parsing paths and were dropped.
- **Sentinels need `^:unique`.** `(Object.)` is const-folded by cljd;
  `^:unique (Object.)` keeps each sentinel its own instance.

## Performance

Benchmarks live in the `test-cljd` project:

- `malli-cljd.bench` — end-to-end operations (validate, parse, unparse, decode)
- `malli-cljd.probe` — micro-benchmarks of cljd primitives that informed the
  port's design decisions
- `malli-cljd.profile` — long-running spins for attaching Dart DevTools
  profilers

Run them with:

```bash
cd test-cljd
clojure -M:cljd compile malli-cljd.bench
dart lib/cljd-out/malli-cljd/bench.dart
```

### Results

Apple M4 Pro (arm64), Dart SDK 3.12.2 (VM/JIT), ClojureDart `81b5c03a`.
Each entry is the best of 5 runs of 200k iterations after a 50k-iteration
warmup, in nanoseconds per operation:

| Operation | ns/op |
| --- | ---: |
| create `[:map ...]` schema | 4555.3 |
| validate map (3 keys) | 200.3 |
| parse `:catn` (3 children) | 7262.0 |
| unparse `:catn` (3 children) | 6302.6 |
| `Tags` equality (parsed `:catn` values) | 185.5 |
| `Tag` hash (`:orn` parse result) | 11.1 |
| `Tag` equality | 18.8 |
| decode map with string-transformer (int + inst) | 17874.9 |

### Findings that shaped the port

- **Cache `Tag`/`Tags` hashes.** Recomputing the value hash allocates and
  hashes a 3-element vector on every call: 131.9 ns/op vs 11.1 ns/op cached
  (~12x). Parse results get hashed repeatedly when used as map keys or
  compared in sets.
- **Eliminate dynamic dispatch.** Typing the regex caches/stacks as `^List`
  and hinting `Tag`/`Tags` comparisons removed all cljd dynamic warnings;
  these sit on the hot path of every regex/schema validate and parse.
- **Prefer map literals and transients over `assoc` chains** when building
  small maps on cljd: a 3-key literal is 15.3 ns/op and the transient variant
  60.8 ns/op, vs 85.4 ns/op for a persistent `assoc` chain.
- **String decoding of `inst?` dominates** the string-transformer decode
  benchmark (Dart `DateTime.parse`); it is a cold path in most apps and
  unaffected by the port itself.

Numbers are indicative VM/JIT results, not AOT; rerun the benchmark on your
target (including `dart compile exe` or a Flutter release build) before
drawing conclusions for production.
