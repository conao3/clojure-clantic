.PHONY: all
all: check

.PHONY: check
check: format-check lint test

.PHONY: format
format:
	nix fmt
	cljstyle fix src test dev build.clj

.PHONY: format-check
format-check:
	nix fmt -- --ci
	cljstyle check src test dev build.clj

.PHONY: lint
lint:
	clj-kondo --lint src test dev build.clj

.PHONY: test
test:
	clojure -M:dev -m cognitect.test-runner

.PHONY: test-clojure-1.11 test-clojure-1.12
test-clojure-1.11 test-clojure-1.12: test-clojure-%:
	clojure -M:dev:clojure-$* -m cognitect.test-runner

.PHONY: test-bb test-cljs
test-bb:
	bb -cp "$$(clojure -Spath):test" -e "(require 'conao3.clantic.portable-test) (when-not (clojure.test/successful? (clojure.test/run-tests 'conao3.clantic.portable-test)) (System/exit 1))"

test-cljs:
	clojure -M:cljs -m cljs.main -t node -d target/cljs -o target/test.js -c conao3.clantic.portable-test
	node target/test.js

.PHONY: jar
jar:
	clojure -T:build jar

.PHONY: deploy
deploy:
	clojure -T:build deploy

.PHONY: repl
repl:
	clj -M:dev:repl

.PHONY: update
update:
	clojure -Sdeps '{:deps {com.github.liquidz/antq {:mvn/version "RELEASE"}}}' -M -m antq.core --upgrade --force

.PHONY: clean
clean:
	rm -rf .cpcache target
