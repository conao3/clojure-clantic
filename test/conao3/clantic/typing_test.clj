(ns conao3.clantic.typing-test
  (:require
   [clojure.test :as t]
   [conao3.clantic :as c]
   [conao3.clantic.typing :as ct]))

(set! *warn-on-reflection* true)

(t/deftest primitive-types-test
  (t/testing "str returns :string"
    (t/is (= :string (ct/str))))

  (t/testing "int returns :int"
    (t/is (= :int (ct/int))))

  (t/testing "double returns :double"
    (t/is (= :double (ct/double))))

  (t/testing "bool returns :boolean"
    (t/is (= :boolean (ct/bool))))

  (t/testing "keyword returns :keyword"
    (t/is (= :keyword (ct/keyword))))

  (t/testing "symbol returns :symbol"
    (t/is (= :symbol (ct/symbol))))

  (t/testing "uuid returns :uuid"
    (t/is (= :uuid (ct/uuid))))

  (t/testing "datetime typing helpers return their keywords"
    (t/is (= :local-date (ct/local-date)))
    (t/is (= :local-time (ct/local-time)))
    (t/is (= :local-date-time (ct/local-date-time)))
    (t/is (= :offset-date-time (ct/offset-date-time))))

  (t/testing "nil-type and any return their keywords"
    (t/is (= :nil (ct/nil-type)))
    (t/is (= :any (ct/any)))
    (t/is (= {:n nil :x "raw"} (c/validate {:n ct/nil-type :x ct/any} {:n nil :x "raw"}))))

  (t/testing "nil can be used directly"
    (t/is (= {:v nil}
             (c/validate {:v nil} {:v nil})))))

(t/deftest composite-types-test
  (t/testing "seq wraps type in vector"
    (t/is (= [ct/int] (ct/seq ct/int))))

  (t/testing "optional wraps type"
    (t/is (= [:optional ct/int] (ct/optional ct/int))))

  (t/testing "nullable wraps type"
    (t/is (= [:nullable ct/int] (ct/nullable ct/int))))

  (t/testing "collection helpers accept a property map"
    (t/is (= [:vector {:min 1} ct/int] (ct/seq ct/int {:min 1})))
    (t/is (= [:set {:min 1} ct/int] (ct/set-of ct/int {:min 1})))
    (t/is (= [:map-of {:min 1} ct/str ct/int] (ct/map-of ct/str ct/int {:min 1}))))

  (t/testing "optional with nested map"
    (t/is (= [:optional {:name ct/str}]
             (ct/optional {:name ct/str}))))

  (t/testing "default wraps type with value"
    (t/is (= [:default ct/int 0] (ct/default ct/int 0))))

  (t/testing "union wraps types and requires at least one argument"
    (t/is (= [:or ct/str ct/int] (ct/union ct/str ct/int)))
    (t/is (= [:or ct/int] (ct/union ct/int)))
    (t/is (thrown? Exception (eval '(conao3.clantic.typing/union)))))

  (t/testing "enum wraps values and requires at least one argument"
    (t/is (= [:enum "a" "b" "c"] (ct/enum "a" "b" "c")))
    (t/is (= [:enum "a"] (ct/enum "a")))
    (t/is (thrown? Exception (eval '(conao3.clantic.typing/enum)))))

  (t/testing "map-of wraps key and value schemas"
    (t/is (= [:map-of ct/keyword ct/str] (ct/map-of ct/keyword ct/str))))

  (t/testing "set-of wraps schema"
    (t/is (= [:set ct/int] (ct/set-of ct/int)))))

(t/deftest integration-test
  (t/testing "schema with typing functions"
    (t/is (= {:name "Alice" :age 30}
             (c/validate {:name ct/str :age ct/int}
                         {:name "Alice" :age 30}))))

  (t/testing "schema with optional"
    (t/is (= {:name "Alice"}
             (c/validate {:name ct/str :age (ct/optional ct/int)}
                         {:name "Alice"}))))

  (t/testing "schema with seq"
    (t/is (= {:ids [1 2 3]}
             (c/validate {:ids (ct/seq ct/int)}
                         {:ids [1 2 3]}))))

  (t/testing "schema with seq of maps"
    (t/is (= {:users [{:name "Alice"} {:name "Bob"}]}
             (c/validate {:users (ct/seq {:name ct/str})}
                         {:users [{:name "Alice" :age 30} {:name "Bob"}]}))))

  (t/testing "schema with default"
    (t/is (= {:name "Alice" :age 0}
             (c/validate {:name ct/str :age (ct/default ct/int 0)}
                         {:name "Alice"}))))

  (t/testing "schema with union"
    (t/is (= {:id "abc"}
             (c/validate {:id (ct/union ct/str ct/int)}
                         {:id "abc"})))
    (t/is (= {:id 123}
             (c/validate {:id (ct/union ct/str ct/int)}
                         {:id 123}))))

  (t/testing "schema with enum"
    (t/is (= {:status "active"}
             (c/validate {:status (ct/enum "active" "inactive")}
                         {:status "active"}))))

  (t/testing "schema with map-of"
    (t/is (= {:headers {:content-type "json"}}
             (c/validate {:headers (ct/map-of ct/keyword ct/str)}
                         {:headers {:content-type "json"}}))))

  (t/testing "schema with set-of"
    (t/is (= {:ids #{1 2 3}}
             (c/validate {:ids (ct/set-of ct/int)}
                         {:ids #{1 2 3}}))))

  (t/testing "schema with datetime typing helpers"
    (let [schema {:d ct/local-date
                  :t ct/local-time
                  :dt ct/local-date-time
                  :odt ct/offset-date-time}
          raw {:d "2026-01-15"
               :t "10:30:00"
               :dt "2026-01-15T10:30:00"
               :odt "2026-01-15T10:30:00+09:00"}
          expected {:d (java.time.LocalDate/parse "2026-01-15")
                    :t (java.time.LocalTime/parse "10:30:00")
                    :dt (java.time.LocalDateTime/parse "2026-01-15T10:30:00")
                    :odt (java.time.OffsetDateTime/parse "2026-01-15T10:30:00+09:00")}
          decoder (c/compile-decoder schema)]
      (t/is (= expected (c/validate schema raw)))
      (t/is (= {:ok expected} (c/decode-result decoder raw))))))

(t/deftest constrained-typing-test
  (t/testing "0-arity stays backwards compatible"
    (t/is (= :string (ct/str)))
    (t/is (= :int (ct/int)))
    (t/is (= :double (ct/double)))
    (t/is (= :boolean (ct/bool)))
    (t/is (= :keyword (ct/keyword)))
    (t/is (= :symbol (ct/symbol)))
    (t/is (= :uuid (ct/uuid))))

  (t/testing "1-arity returns constrained schema for all constrainable types"
    (t/is (= [:string {:min 1 :max 100}] (ct/str {:min 1 :max 100})))
    (t/is (= [:int {:min 0 :max 120}] (ct/int {:min 0 :max 120})))
    (t/is (= [:double {:min 0.0 :max 1.0}] (ct/double {:min 0.0 :max 1.0})))
    (t/is (= [:boolean {:description "flag"}] (ct/bool {:description "flag"})))
    (t/is (= [:keyword {:description "role"}] (ct/keyword {:description "role"})))
    (t/is (= [:symbol {:description "sym"}] (ct/symbol {:description "sym"})))
    (t/is (= [:uuid {:description "id"}] (ct/uuid {:description "id"}))))

  (t/testing "all public typing vars have docstrings"
    (doseq [[sym v] (ns-publics 'conao3.clantic.typing)]
      (t/is (string? (:doc (meta v))) (str "missing docstring on " sym))
      (t/is (seq (:doc (meta v))) (str "empty docstring on " sym))))

  (t/testing "re returns regex schema"
    (let [pattern #"^[a-z]+$"]
      (t/is (= [:re pattern] (ct/re pattern)))))

  (t/testing "validate returns validator schema"
    (t/is (= [:validate ct/int even?] (ct/validate ct/int even?)))
    (t/is (= [:validate ct/int even? "must be even"]
             (ct/validate ct/int even? "must be even"))))

  (t/testing "integration"
    (let [user-range (ct/validate {:min ct/int :max (ct/default ct/int 10)}
                                  #(<= (:min %) (:max %))
                                  "min must be <= max")
          uid (random-uuid)
          schema {:name (ct/str {:min 1})
                  :age (ct/int {:min 0 :max 120})
                  :ratio (ct/double {:min 0.0 :max 1.0})
                  :active (ct/bool {:description "active"})
                  :role (ct/keyword {:description "role"})
                  :sym (ct/symbol {:description "sym"})
                  :id (ct/uuid {:description "id"})
                  :slug (ct/re #"^[a-z]+$")
                  :even (ct/validate ct/int even? "must be even")
                  :range user-range}]
      (t/is (= {:name "Alice" :age 30 :ratio 0.5 :active true :role :admin :sym 'ok :id uid
                :slug "abc" :even 2 :range {:min 3 :max 10}}
               (c/validate schema {:name "Alice" :age "30" :ratio "0.5"
                                   :active "true" :role "admin" :sym "ok" :id (str uid)
                                   :slug "abc" :even "2" :range {:min "3"}})))
      (t/is (= ["min must be <= max"]
               (try (c/validate user-range {:min 11})
                    (catch clojure.lang.ExceptionInfo e (:errors (ex-data e)))))))))
