(ns conao3.clantic-test
  (:require
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :as t]
   [conao3.clantic :as c]
   [conao3.clantic.typing :as ct]
   [malli.core :as m]
   [malli.json-schema :as mj]
   [malli.transform :as mt]))

(set! *warn-on-reflection* true)

(defn- errors-of [schema value]
  (try
    (c/validate schema value)
    ::no-error
    (catch clojure.lang.ExceptionInfo e
      (t/is (= "Validation failed" (ex-message e)))
      (:errors (ex-data e)))))

(defn- compile-error [compile-schema schema]
  (try
    (compile-schema schema)
    ::no-error
    (catch clojure.lang.ExceptionInfo e
      (t/is (= "Invalid :default value" (ex-message e)))
      (ex-data e))))

(t/deftest compiled-decoder-contract-test
  (let [expansions (atom 0)
        decoder (c/compile-decoder
                 {:name (fn [] (swap! expansions inc) ct/str)
                  :score (fn [] (ct/default ct/int "0"))
                  :nickname (fn [] (ct/optional ct/str))
                  :profile {:rank [:default [:optional :int] nil]}
                  :flags [:map-of :keyword :boolean]})
        form (c/output-schema decoder)
        base {:name "Ada" :profile {:extra true} :flags {"active" "true"} :private "discard"}
        first-result (c/decode-result decoder base)
        second-result (c/decode-result decoder (assoc base :nickname nil :score "42"))]
    (t/is (= {:ok {:name "Ada" :score 0 :profile {:rank nil} :flags {:active true}}}
             first-result))
    (t/is (= {:ok (assoc (:ok first-result) :nickname nil :score 42)} second-result))
    (t/is (= 1 @expansions))
    (t/is (= [:map {:closed true}
              [:name :string]
              [:score :int]
              [:nickname {:optional true} [:maybe :string]]
              [:profile [:map {:closed true} [:rank [:maybe :int]]]]
              [:flags [:map-of :keyword :boolean]]]
             form))
    (t/is (= form (edn/read-string (pr-str form))))
    (t/is (m/validate form (:ok first-result)))
    (t/is (m/validate form (:ok second-result)))
    (t/is (not (m/validate form (dissoc (:ok first-result) :score))))
    (t/is (not (m/validate form (assoc-in (:ok first-result) [:profile :extra] true))))
    (t/is (= {:error [{:path [:score] :code :invalid-value}]}
             (c/decode-result decoder (assoc base :score nil))))))

(t/deftest compiled-decoder-issues-test
  (t/testing "nested field names and vector indices"
    (let [decoder (c/compile-decoder {:users [{:name :string :score [:int {:min 0}]}]})]
      (t/is (= {:error [{:path [:users 1 :score] :code :invalid-value}
                        {:path [:users 2 :name] :code :missing-key}]}
               (c/decode-result decoder {:users [{:name "Ada" :score "1"}
                                                 {:name "Ben" :score "-1"}
                                                 {:score "2"}]})))
      (t/is (= {:error [{:path [] :code :invalid-value}]}
               (c/decode-result decoder nil)))))

  (t/testing "dynamic keys and set members do not appear in errors"
    (let [decoder (c/compile-decoder {:users [:map-of :int {:score :int}]
                                      :tags [:set :int]})]
      (t/is (= {:error [{:path [:users 0 :key] :code :invalid-value}
                        {:path [:users 0 :value :score] :code :invalid-value}
                        {:path [:tags 0] :code :invalid-value}]}
               (c/decode-result decoder {:users {"private-key" {:score "private-score"}}
                                         :tags #{"private-tag"}})))))

  (t/testing "default values are decoded and checked"
    (let [decoder (c/compile-decoder {:score [:default [:int {:min 0}] "1"]
                                      :label [:default :boolean false]})]
      (t/is (= {:ok {:score 1 :label false}}
               (c/decode-result decoder {})))
      (t/is (= {:ok {:score 7 :label false}}
               (c/decode-result decoder {:score "7"})))))

  (t/testing "a missing required nullable field differs from an explicit nil"
    (let [decoder (c/compile-decoder {:value [:or :nil :int]})]
      (t/is (= {:error [{:path [:value] :code :missing-key}]} (c/decode-result decoder {})))
      (t/is (= {:ok {:value nil}} (c/decode-result decoder {:value nil}))))))

(t/deftest compiled-decoder-predicates-test
  (let [seen (atom [])
        decoder (c/compile-decoder
                 {:range [:validate {:min :int :max [:default :int 10]}
                          (fn [{:keys [min max] :as value}]
                            (swap! seen conj value)
                            (when (= min 99)
                              (throw (ex-info "secret exception" {:value value})))
                            (<= min max))
                          "secret error message"]})]
    (t/is (= {:ok {:range {:min 1 :max 10}}}
             (c/decode-result decoder {:range {:min "1" :private true}})))
    (t/is (= {:error [{:path [:range :min] :code :invalid-value}]}
             (c/decode-result decoder {:range {:min "secret"}})))
    (t/is (= {:error [{:path [:range] :code :predicate-failed}]}
             (c/decode-result decoder {:range {:min 11}})))
    (t/is (= {:error [{:path [:range] :code :decoder-exception}]}
             (c/decode-result decoder {:range {:min 99}})))
    (t/is (= [{:min 1 :max 10} {:min 11 :max 10} {:min 99 :max 10}] @seen))
    (t/is (= [:map {:closed true} [:range [:map {:closed true} [:min :int] [:max :int]]]]
             (c/output-schema decoder)))))

(t/deftest compiled-decoder-union-test
  (let [decoder (c/compile-decoder
                 [:or [:validate {:score [:default :int 0]} #(pos? (:score %))]
                  {:label :string}])]
    (t/is (= {:ok {:score 2}}
             (c/decode-result decoder {:score "2" :label "alternative"})))
    (t/is (= {:ok {:label "alternative"}}
             (c/decode-result decoder {:score "-2" :label "alternative"})))
    (t/is (= {:error [{:path [:score] :code :invalid-value}
                      {:path [:label] :code :missing-key}]}
             (c/decode-result decoder {:score "private"})))
    (t/is (= {:error [{:path [] :code :invalid-value}]}
             (c/decode-result decoder [])))))

(t/deftest compiled-decoder-malli-passthrough-test
  (let [schema [:map [:score :int]]
        decoder (c/compile-decoder schema)]
    (t/is (= schema (c/output-schema decoder)))
    (t/is (= {:ok {:score 1 :additional true}}
             (c/decode-result decoder {:score 1 :additional true})))
    (t/is (= {:error [{:path [] :code :invalid-value}]}
             (c/decode-result decoder {:score "1"})))))

(t/deftest compiled-decoder-coercions-test
  (let [decoder (c/compile-decoder {:date :local-date
                                    :roles [:set :keyword]
                                    :ratios [:double]
                                    :kind [:enum ["fast" "slow"]]})
        date (java.time.LocalDate/of 2026 1 15)
        result (c/decode-result decoder {:date "2026-01-15"
                                         :roles #{"reader" "writer"}
                                         :ratios '("1.5" 2)
                                         :kind "fast"})]
    (t/is (= {:ok {:date date :roles #{:reader :writer} :ratios [1.5 2.0] :kind "fast"}}
             result))
    (t/is (m/validate (c/output-schema decoder) (:ok result))))

  (t/testing "schema errors surface during compilation"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"invalid-schema"
            (c/compile-decoder {:unknown :invalid-schema-type})))))

(t/deftest validate-test
  (t/testing "returns value for valid data"
    (t/is (= {:name "Alice" :age 30}
             (c/validate {:name :string :age :int}
                         {:name "Alice" :age 30}))))

  (t/testing "throws for invalid data"
    (t/is (= {:age ["should be an integer"]}
             (errors-of {:name :string :age :int}
                        {:name "Alice" :age "not-a-number"}))))

  (t/testing "missing keys"
    (t/is (= {:age ["missing required key"]}
             (errors-of {:name :string :age :int}
                        {:name "Alice"}))))

  (t/testing "more keys"
    (t/is (= {:a 42}
             (c/validate {:a :int} {:a 42 :b 2})))))

(t/deftest model-validate-types-test
  (t/testing ":string"
    (t/is (= {:v "hello"} (c/validate {:v :string} {:v "hello"})))
    (t/is (= {:v ["should be a string"]}
             (errors-of {:v :string} {:v 123}))))

  (t/testing ":int"
    (t/is (= {:v 42} (c/validate {:v :int} {:v 42})))
    (t/is (= {:v 42} (c/validate {:v :int} {:v "42"})))
    (t/is (= {:v ["should be an integer"]}
             (errors-of {:v :int} {:v "not-a-number"}))))

  (t/testing ":double"
    (t/is (= {:v 3.14} (c/validate {:v :double} {:v 3.14})))
    (t/is (= {:v 3.14} (c/validate {:v :double} {:v "3.14"})))
    (t/is (= {:v ["should be a double"]}
             (errors-of {:v :double} {:v "not-a-number"}))))

  (t/testing ":boolean"
    (t/is (= {:v true} (c/validate {:v :boolean} {:v true})))
    (t/is (= {:v false} (c/validate {:v :boolean} {:v false})))
    (t/is (= {:v true} (c/validate {:v :boolean} {:v "true"})))
    (t/is (= {:v ["should be a boolean"]}
             (errors-of {:v :boolean} {:v "yes"}))))

  (t/testing ":keyword"
    (t/is (= {:v :foo} (c/validate {:v :keyword} {:v :foo})))
    (t/is (= {:v :foo} (c/validate {:v :keyword} {:v "foo"})))
    (t/is (= {:v ["should be a keyword"]}
             (errors-of {:v :keyword} {:v nil}))))

  (t/testing ":symbol"
    (t/is (= {:v 'foo} (c/validate {:v :symbol} {:v 'foo})))
    (t/is (= {:v 'foo} (c/validate {:v :symbol} {:v "foo"})))
    (t/is (= {:v ["should be a symbol"]}
             (errors-of {:v :symbol} {:v nil}))))

  (t/testing ":uuid"
    (let [uuid (random-uuid)]
      (t/is (= {:v uuid} (c/validate {:v :uuid} {:v uuid})))
      (t/is (= {:v uuid} (c/validate {:v :uuid} {:v (str uuid)}))))
    (t/is (= {:v ["should be a uuid"]}
             (errors-of {:v :uuid} {:v "not-a-uuid"}))))

  (t/testing ":nil"
    (t/is (= {:v nil} (c/validate {:v :nil} {:v nil})))
    (t/is (= {:v ["should be nil"]}
             (errors-of {:v :nil} {:v "nil"})))))

(t/deftest validate-nested-test
  (t/testing "nested map"
    (t/is (= {:user {:name "Alice" :age 30}}
             (c/validate {:user {:name :string :age :int}}
                         {:user {:name "Alice" :age 30}}))))

  (t/testing "nested map with extra keys removed"
    (t/is (= {:user {:name "Alice"}}
             (c/validate {:user {:name :string}}
                         {:user {:name "Alice" :age 30}}))))

  (t/testing "nested map with coercion"
    (t/is (= {:user {:name "Alice" :age 30}}
             (c/validate {:user {:name :string :age :int}}
                         {:user {:name "Alice" :age "30"}}))))

  (t/testing "deeply nested map"
    (t/is (= {:a {:b {:c 42}}}
             (c/validate {:a {:b {:c :int}}}
                         {:a {:b {:c 42}}})))))

(t/deftest validate-vector-test
  (t/testing "vector of primitives"
    (t/is (= {:ids [1 2 3]}
             (c/validate {:ids [:int]}
                         {:ids [1 2 3]}))))

  (t/testing "empty vector"
    (t/is (= {:ids []}
             (c/validate {:ids [:int]}
                         {:ids []}))))

  (t/testing "vector validation error"
    (t/is (= {:ids [nil ["should be an integer"]]}
             (errors-of {:ids [:int]}
                        {:ids [1 "two" 3]}))))

  (t/testing "vector of maps"
    (t/is (= {:users [{:name "Alice"} {:name "Bob"}]}
             (c/validate {:users [{:name :string}]}
                         {:users [{:name "Alice"} {:name "Bob"}]}))))

  (t/testing "vector of maps with extra keys removed"
    (t/is (= {:users [{:name "Alice"} {:name "Bob"}]}
             (c/validate {:users [{:name :string}]}
                         {:users [{:name "Alice" :age 30} {:name "Bob" :extra "data"}]}))))

  (t/testing "vector of maps with coercion"
    (t/is (= {:users [{:name "Alice" :age 30}]}
             (c/validate {:users [{:name :string :age :int}]}
                         {:users [{:name "Alice" :age "30"}]}))))

  (t/testing "nested vector"
    (t/is (= {:matrix [[1 2] [3 4]]}
             (c/validate {:matrix [[:int]]}
                         {:matrix [[1 2] [3 4]]})))))

(t/deftest validate-optional-test
  (t/testing "optional field present"
    (t/is (= {:name "Alice" :age 30}
             (c/validate {:name :string :age [:optional :int]}
                         {:name "Alice" :age 30}))))

  (t/testing "optional field missing"
    (t/is (= {:name "Alice"}
             (c/validate {:name :string :age [:optional :int]}
                         {:name "Alice"}))))

  (t/testing "optional field with nil value"
    (t/is (= {:name "Alice" :age nil}
             (c/validate {:name :string :age [:optional :int]}
                         {:name "Alice" :age nil}))))

  (t/testing "optional field with coercion"
    (t/is (= {:name "Alice" :age 30}
             (c/validate {:name :string :age [:optional :int]}
                         {:name "Alice" :age "30"}))))

  (t/testing "optional nested map"
    (t/is (= {:user {:name "Alice"}}
             (c/validate {:user [:optional {:name :string}]}
                         {:user {:name "Alice"}}))))

  (t/testing "optional nested map missing"
    (t/is (= {}
             (c/validate {:user [:optional {:name :string}]}
                         {}))))

  (t/testing "optional vector"
    (t/is (= {:ids [1 2 3]}
             (c/validate {:ids [:optional [:int]]}
                         {:ids [1 2 3]}))))

  (t/testing "optional vector missing"
    (t/is (= {}
             (c/validate {:ids [:optional [:int]]}
                         {})))))

(t/deftest validate-default-test
  (t/testing "default field present"
    (t/is (= {:name "Alice" :age 30}
             (c/validate {:name :string :age [:default :int 0]}
                         {:name "Alice" :age 30}))))

  (t/testing "default field missing"
    (t/is (= {:name "Alice" :age 0}
             (c/validate {:name :string :age [:default :int 0]}
                         {:name "Alice"}))))

  (t/testing "default field with coercion"
    (t/is (= {:name "Alice" :age 30}
             (c/validate {:name :string :age [:default :int 0]}
                         {:name "Alice" :age "30"}))))

  (t/testing "default with string"
    (t/is (= {:name "Anonymous"}
             (c/validate {:name [:default :string "Anonymous"]}
                         {}))))

  (t/testing "default with nested map"
    (t/is (= {:config {:enabled true}}
             (c/validate {:config [:default {:enabled :boolean} {:enabled false}]}
                         {:config {:enabled true}}))))

  (t/testing "default nested map missing"
    (t/is (= {:config {:enabled false}}
             (c/validate {:config [:default {:enabled :boolean} {:enabled false}]}
                         {}))))

  (t/testing "default with vector"
    (t/is (= {:ids []}
             (c/validate {:ids [:default [:int] []]}
                         {}))))

  (t/testing "default with vector present"
    (t/is (= {:ids [1 2 3]}
             (c/validate {:ids [:default [:int] []]}
                         {:ids [1 2 3]})))))

(t/deftest validate-coerce-test
  (t/testing "coerce string to int"
    (t/is (= {:age 30}
             (c/validate {:age :int}
                         {:age "30"}))))

  (t/testing "coerce int stays int"
    (t/is (= {:age 30}
             (c/validate {:age :int}
                         {:age 30}))))

  (t/testing "coerce string to double"
    (t/is (= {:price 3.14}
             (c/validate {:price :double}
                         {:price "3.14"}))))

  (t/testing "coerce int to double"
    (t/is (= {:price 3.0}
             (c/validate {:price :double}
                         {:price 3}))))

  (t/testing "coerce string to boolean"
    (t/is (= {:enabled true}
             (c/validate {:enabled :boolean}
                         {:enabled "true"})))
    (t/is (= {:enabled false}
             (c/validate {:enabled :boolean}
                         {:enabled "false"}))))

  (t/testing "coerce string to keyword"
    (t/is (= {:status :active}
             (c/validate {:status :keyword}
                         {:status "active"}))))

  (t/testing "coerce string to symbol"
    (t/is (= {:name 'foo}
             (c/validate {:name :symbol}
                         {:name "foo"}))))

  (t/testing "coerce string to uuid"
    (let [uuid (random-uuid)]
      (t/is (= {:id uuid}
               (c/validate {:id :uuid}
                           {:id (str uuid)})))))

  (t/testing "coerce invalid string to int throws"
    (t/is (= {:age ["should be an integer"]}
             (errors-of {:age :int}
                        {:age "not-a-number"}))))

  (t/testing "coerce with optional"
    (t/is (= {:name "Alice"}
             (c/validate {:name :string :age [:optional :int]}
                         {:name "Alice"}))))

  (t/testing "coerce with default"
    (t/is (= {:age 0}
             (c/validate {:age [:default :int 0]}
                         {}))))

  (t/testing "coerce in vector"
    (t/is (= {:ids [1 2 3]}
             (c/validate {:ids [:int]}
                         {:ids ["1" "2" "3"]})))))

(t/deftest validate-union-test
  (t/testing "union with string"
    (t/is (= {:v "hello"}
             (c/validate {:v [:or :string :int]}
                         {:v "hello"}))))

  (t/testing "union with int"
    (t/is (= {:v 42}
             (c/validate {:v [:or :string :int]}
                         {:v 42}))))

  (t/testing "union first match wins"
    (t/is (= {:v "42"}
             (c/validate {:v [:or :string :int]}
                         {:v "42"}))))

  (t/testing "union with coercion (int first)"
    (t/is (= {:v 42}
             (c/validate {:v [:or :int :string]}
                         {:v "42"}))))

  (t/testing "union validation error"
    (t/is (= {:v ["should be a string" "should be an integer"]}
             (errors-of {:v [:or :string :int]}
                        {:v :keyword}))))

  (t/testing "union with nil"
    (t/is (= {:v nil}
             (c/validate {:v [:or :nil :string]}
                         {:v nil}))))

  (t/testing "union in optional"
    (t/is (= {:name "Alice"}
             (c/validate {:name :string :id [:optional [:or :string :int]]}
                         {:name "Alice"}))))

  (t/testing "union in vector"
    (t/is (= {:values ["a" 1 "b" 2]}
             (c/validate {:values [[:or :string :int]]}
                         {:values ["a" 1 "b" 2]})))))

(t/deftest validate-enum-test
  (t/testing "enum with valid string"
    (t/is (= {:status "active"}
             (c/validate {:status [:enum "active" "inactive" "pending"]}
                         {:status "active"}))))

  (t/testing "enum with another valid value"
    (t/is (= {:status "pending"}
             (c/validate {:status [:enum "active" "inactive" "pending"]}
                         {:status "pending"}))))

  (t/testing "enum validation error"
    (t/is (= {:status ["should be either \"active\" or \"inactive\""]}
             (errors-of {:status [:enum "active" "inactive"]}
                        {:status "unknown"}))))

  (t/testing "enum with keywords"
    (t/is (= {:type :admin}
             (c/validate {:type [:enum :admin :user :guest]}
                         {:type :admin}))))

  (t/testing "enum with integers"
    (t/is (= {:level 1}
             (c/validate {:level [:enum 1 2 3]}
                         {:level 1}))))

  (t/testing "enum in optional"
    (t/is (= {:name "Alice"}
             (c/validate {:name :string :role [:optional [:enum :admin :user]]}
                         {:name "Alice"}))))

  (t/testing "enum in vector"
    (t/is (= {:statuses ["active" "pending"]}
             (c/validate {:statuses [[:enum "active" "inactive" "pending"]]}
                         {:statuses ["active" "pending"]}))))

  (t/testing "enum with predefined values"
    (let [StatusEnum ["active" "inactive" "pending"]]
      (t/is (= {:status "active"}
               (c/validate {:status [:enum StatusEnum]}
                           {:status "active"})))))

  (t/testing "enum with predefined keyword values"
    (let [RoleEnum [:admin :user :guest]]
      (t/is (= {:role :admin}
               (c/validate {:role [:enum RoleEnum]}
                           {:role :admin}))))))

(t/deftest validate-datetime-test
  (t/testing ":local-date with LocalDate"
    (let [date (java.time.LocalDate/of 2024 1 15)]
      (t/is (= {:d date}
               (c/validate {:d :local-date}
                           {:d date})))))

  (t/testing ":local-date with string coercion"
    (let [date-str "2024-01-15"
          date (java.time.LocalDate/parse date-str)]
      (t/is (= {:d date}
               (c/validate {:d :local-date}
                           {:d date-str})))))

  (t/testing ":local-time with LocalTime"
    (let [time (java.time.LocalTime/of 10 30 0)]
      (t/is (= {:t time}
               (c/validate {:t :local-time}
                           {:t time})))))

  (t/testing ":local-time with string coercion"
    (let [time-str "10:30:00"
          time (java.time.LocalTime/parse time-str)]
      (t/is (= {:t time}
               (c/validate {:t :local-time}
                           {:t time-str})))))

  (t/testing ":local-date-time with LocalDateTime"
    (let [dt (java.time.LocalDateTime/of 2024 1 15 10 30 0)]
      (t/is (= {:dt dt}
               (c/validate {:dt :local-date-time}
                           {:dt dt})))))

  (t/testing ":local-date-time with string coercion"
    (let [dt-str "2024-01-15T10:30:00"
          dt (java.time.LocalDateTime/parse dt-str)]
      (t/is (= {:dt dt}
               (c/validate {:dt :local-date-time}
                           {:dt dt-str})))))

  (t/testing ":offset-date-time with OffsetDateTime"
    (let [odt (java.time.OffsetDateTime/of 2024 1 15 10 30 0 0 java.time.ZoneOffset/UTC)]
      (t/is (= {:odt odt}
               (c/validate {:odt :offset-date-time}
                           {:odt odt})))))

  (t/testing ":offset-date-time with string coercion"
    (let [odt-str "2024-01-15T10:30:00+09:00"
          odt (java.time.OffsetDateTime/parse odt-str)]
      (t/is (= {:odt odt}
               (c/validate {:odt :offset-date-time}
                           {:odt odt-str})))))

  (t/testing "datetime validation errors"
    (t/is (= {:d ["should be a LocalDate"]}
             (errors-of {:d :local-date} {:d "not-a-date"})))
    (t/is (= {:t ["should be a LocalTime"]}
             (errors-of {:t :local-time} {:t "not-a-time"})))
    (t/is (= {:dt ["should be a LocalDateTime"]}
             (errors-of {:dt :local-date-time} {:dt "not-a-datetime"})))
    (t/is (= {:odt ["should be an OffsetDateTime"]}
             (errors-of {:odt :offset-date-time} {:odt "not-an-offset-datetime"})))))

(t/deftest validate-map-of-test
  (t/testing "map-of keyword to string"
    (t/is (= {:headers {:content-type "application/json" :accept "text/html"}}
             (c/validate {:headers [:map-of :keyword :string]}
                         {:headers {:content-type "application/json" :accept "text/html"}}))))

  (t/testing "map-of string to int"
    (t/is (= {:scores {"alice" 100 "bob" 85}}
             (c/validate {:scores [:map-of :string :int]}
                         {:scores {"alice" 100 "bob" 85}}))))

  (t/testing "map-of with coercion on values"
    (t/is (= {:scores {"alice" 100 "bob" 85}}
             (c/validate {:scores [:map-of :string :int]}
                         {:scores {"alice" "100" "bob" "85"}}))))

  (t/testing "map-of empty map"
    (t/is (= {:data {}}
             (c/validate {:data [:map-of :keyword :string]}
                         {:data {}}))))

  (t/testing "map-of with string key coercion to keyword"
    (t/is (= {:data {:string-key "value"}}
             (c/validate {:data [:map-of :keyword :string]}
                         {:data {"string-key" "value"}}))))

  (t/testing "map-of validation error on key"
    (t/is (= {:data {123 ["should be a keyword"]}}
             (errors-of {:data [:map-of :keyword :string]}
                        {:data {123 "value"}}))))

  (t/testing "map-of validation error on value"
    (t/is (= {:data {:a ["should be an integer"]}}
             (errors-of {:data [:map-of :keyword :int]}
                        {:data {:a "not-a-number"}}))))

  (t/testing "map-of in optional"
    (t/is (= {:name "test"}
             (c/validate {:name :string :meta [:optional [:map-of :keyword :string]]}
                         {:name "test"}))))

  (t/testing "map-of with nested map values"
    (t/is (= {:users {:alice {:age 30} :bob {:age 25}}}
             (c/validate {:users [:map-of :keyword {:age :int}]}
                         {:users {:alice {:age 30} :bob {:age 25}}})))))

(t/deftest validate-set-test
  (t/testing "set of integers"
    (t/is (= {:ids #{1 2 3}}
             (c/validate {:ids [:set :int]}
                         {:ids #{1 2 3}}))))

  (t/testing "set of strings"
    (t/is (= {:tags #{"a" "b" "c"}}
             (c/validate {:tags [:set :string]}
                         {:tags #{"a" "b" "c"}}))))

  (t/testing "set with coercion"
    (t/is (= {:ids #{1 2 3}}
             (c/validate {:ids [:set :int]}
                         {:ids #{"1" "2" "3"}}))))

  (t/testing "empty set"
    (t/is (= {:ids #{}}
             (c/validate {:ids [:set :int]}
                         {:ids #{}}))))

  (t/testing "set validation error"
    (t/is (= {:ids #{["should be an integer"]}}
             (errors-of {:ids [:set :int]}
                        {:ids #{"not-a-number"}}))))

  (t/testing "set of keywords"
    (t/is (= {:roles #{:admin :user}}
             (c/validate {:roles [:set :keyword]}
                         {:roles #{:admin :user}}))))

  (t/testing "set in optional"
    (t/is (= {:name "test"}
             (c/validate {:name :string :tags [:optional [:set :string]]}
                         {:name "test"})))))

(t/deftest edge-cases-test
  (t/testing "optional nested map preserves nil"
    (t/is (= {:user nil}
             (c/validate {:user [:optional {:name :string}]}
                         {:user nil}))))

  (t/testing "optional vector preserves nil"
    (t/is (= {:ids nil}
             (c/validate {:ids [:optional [:int]]}
                         {:ids nil}))))

  (t/testing "non-map for nested map throws Validation failed"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Validation failed"
            (c/validate {:user {:name :string}}
                        {:user "not-a-map"}))))

  (t/testing "non-vector for vector schema throws Validation failed"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Validation failed"
            (c/validate {:ids [:int]}
                        {:ids 123}))))

  (t/testing "non-set for set schema throws Validation failed"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Validation failed"
            (c/validate {:tags [:set :string]}
                        {:tags "a"}))))

  (t/testing "non-map for map-of schema throws Validation failed"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Validation failed"
            (c/validate {:headers [:map-of :keyword :string]}
                        {:headers "not-a-map"}))))

  (t/testing "defaults applied inside map-of nested maps"
    (t/is (= {:users {:alice {:name "Alice" :role :user}}}
             (c/validate {:users [:map-of :keyword {:name :string :role [:default :keyword :user]}]}
                         {:users {:alice {:name "Alice" :extra 1}}}))))

  (t/testing "defaults applied inside set of maps"
    (t/is (= {:items #{{:name "a" :count 0}}}
             (c/validate {:items [:set {:name :string :count [:default :int 0]}]}
                         {:items #{{:name "a"}}})))))

(t/deftest to-malli-test
  (t/testing "converts map schema to Malli map"
    (t/is (= [:map
              [:name :string]
              [:age {:optional true} [:maybe :int]]
              [:role {:optional true} :keyword]
              [:tags [:set :keyword]]]
             (c/->malli {:name :string
                         :age [:optional :int]
                         :role [:default :keyword :user]
                         :tags [:set :keyword]}))))

  (t/testing "converts nested maps with {:closed true}"
    (t/is (= [:map {:closed true}
              [:user [:map {:closed true}
                      [:name :string]]]]
             (c/->malli {:user {:name :string}} {:closed true})))))

(t/deftest constrained-types-test
  (t/testing "constrained :int coerces and enforces bounds"
    (t/is (= {:age 30} (c/validate {:age [:int {:min 0 :max 120}]} {:age "30"})))
    (t/is (= {:age 0} (c/validate {:age [:int {:min 0 :max 120}]} {:age 0})))
    (t/is (= {:age ["should be at least 0"]}
             (errors-of {:age [:int {:min 0 :max 120}]} {:age -1})))
    (t/is (= {:age ["should be at most 120"]}
             (errors-of {:age [:int {:min 0 :max 120}]} {:age "121"})))
    (t/is (= {:age ["should be an integer"]}
             (errors-of {:age [:int {:min 0 :max 120}]} {:age "abc"}))))

  (t/testing "constrained :double coerces and enforces bounds"
    (t/is (= {:ratio 0.5} (c/validate {:ratio [:double {:min 0.0 :max 1.0}]} {:ratio "0.5"})))
    (t/is (= {:ratio 1.0} (c/validate {:ratio [:double {:min 0.0 :max 1.0}]} {:ratio 1})))
    (t/is (= {:ratio ["should be at most 1.0"]}
             (errors-of {:ratio [:double {:min 0.0 :max 1.0}]} {:ratio "1.5"}))))

  (t/testing "constrained :string enforces length"
    (t/is (= {:name "Alice"} (c/validate {:name [:string {:min 1 :max 100}]} {:name "Alice"})))
    (t/is (= {:name ["should be at least 1 character"]}
             (errors-of {:name [:string {:min 1 :max 100}]} {:name ""})))
    (t/is (= {:name ["should be at most 3 characters"]}
             (errors-of {:name [:string {:min 1 :max 3}]} {:name "abcd"}))))

  (t/testing "regex schema"
    (t/is (= {:slug "abc"} (c/validate {:slug [:re #"^[a-z]+$"]} {:slug "abc"})))
    (t/is (= {:slug ["should match regex"]}
             (errors-of {:slug [:re #"^[a-z]+$"]} {:slug "ab1"})))
    (t/is (= {:slug ["should match regex"]}
             (errors-of {:slug [:re #"^[a-z]+$"]} {:slug 42}))))

  (t/testing "constrained types inside containers"
    (t/is (= {:scores [1 2] :maybe nil :tags #{"a"} :m {:x 3}}
             (c/validate {:scores [[:int {:min 0}]]
                          :maybe [:optional [:int {:min 1}]]
                          :tags [:set [:re #"^[a-z]$"]]
                          :m [:map-of :keyword [:int {:max 10}]]}
                         {:scores ["1" "2"] :maybe nil :tags #{"a"} :m {"x" "3"}})))
    (t/is (= {:scores [nil ["should be at least 0"]]}
             (errors-of {:scores [[:int {:min 0}]]} {:scores ["1" "-2"]}))))

  (t/testing "constrained types in unions and defaults"
    (t/is (= {:id 5} (c/validate {:id [:or [:int {:min 0}] :string]} {:id "5"})))
    (t/is (= {:id "-5"} (c/validate {:id [:or [:int {:min 0}] :string]} {:id "-5"})))
    (t/is (= {:n 1} (c/validate {:n [:default [:int {:min 1}] 1]} {})))))

(def ^:private Range
  [:validate {:min :int :max :int} #(<= (:min %) (:max %)) "min must be <= max"])

(t/deftest field-validator-test
  (t/testing "field-level validator with message"
    (t/is (= {:age 4} (c/validate {:age [:validate :int even? "must be even"]} {:age "4"})))
    (t/is (= {:age ["must be even"]}
             (errors-of {:age [:validate :int even? "must be even"]} {:age "3"}))))

  (t/testing "field-level validator without message"
    (t/is (= {:age 4} (c/validate {:age [:validate :int even?]} {:age 4})))
    (t/is (= {:age ["unknown error"]}
             (errors-of {:age [:validate :int even?]} {:age 3}))))

  (t/testing "type error is reported instead of predicate error"
    (t/is (= {:age ["should be an integer"]}
             (errors-of {:age [:validate :int even? "must be even"]} {:age "x"}))))

  (t/testing "validator over constrained type"
    (t/is (= {:age ["should be at least 0"]}
             (errors-of {:age [:validate [:int {:min 0}] even? "must be even"]} {:age -3})))
    (t/is (= {:age ["must be even"]}
             (errors-of {:age [:validate [:int {:min 0}] even? "must be even"]} {:age 3}))))

  (t/testing "validator inside optional, default, vector, map-of, and set"
    (let [schema {:o [:optional [:validate :int even? "even"]]
                  :d [:default [:validate :int even? "even"] 2]
                  :v [[:validate :int even? "even"]]
                  :m [:map-of :keyword [:validate :int even? "even"]]
                  :s [:set [:validate :int even? "even"]]}]
      (t/is (= {:o nil :d 2 :v [2 4] :m {:a 6} :s #{8}}
               (c/validate schema {:o nil :v ["2" "4"] :m {"a" "6"} :s #{"8"}})))
      (t/is (= {:o ["even"] :d ["even"] :v [nil ["even"]] :m {:a ["even"]} :s #{["even"]}}
               (errors-of schema {:o 1 :d 3 :v [2 5] :m {:a 7} :s #{9}}))))))

(t/deftest model-validator-test
  (t/testing "top-level cross-field validator"
    (t/is (= {:min 1 :max 5}
             (c/validate Range {:min "1" :max "5" :extra true})))
    (t/is (= ["min must be <= max"]
             (errors-of Range {:min "10" :max "5"})))
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Validation failed"
            (c/validate Range {:min "10" :max "5"}))))

  (t/testing "ex-data holds the schema, and the raw value only on request"
    (let [data-of (fn [opts]
                    (try (c/validate Range {:min "10" :max "5"} opts)
                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
      (t/is (= {:errors ["min must be <= max"] :schema Range} (data-of {})))
      (t/is (= {:errors ["min must be <= max"] :schema Range :value {:min "10" :max "5"}}
               (data-of {:include-value? true})))))

  (t/testing "field errors are reported without running the predicate"
    (t/is (= {:max ["missing required key"]}
             (errors-of Range {:min 1})))
    (t/is (= {:min ["should be an integer"]}
             (errors-of Range {:min "a" :max 2}))))

  (t/testing "nested cross-field validator"
    (t/is (= {:range {:min 1 :max 2}}
             (c/validate {:range Range} {:range {:min "1" :max "2" :extra 0}})))
    (t/is (= {:range ["min must be <= max"]}
             (errors-of {:range Range} {:range {:min 10 :max 5}}))))

  (t/testing "nested validator inside vector and optional"
    (t/is (= {:ranges [{:min 1 :max 2}] :maybe nil}
             (c/validate {:ranges [Range] :maybe [:optional Range]}
                         {:ranges [{:min "1" :max "2"}] :maybe nil})))
    (t/is (= {:ranges [nil ["min must be <= max"]]}
             (errors-of {:ranges [Range]} {:ranges [{:min 1 :max 2} {:min 3 :max 1}]}))))

  (t/testing "chained validators"
    (let [schema [:validate Range #(< (- (:max %) (:min %)) 10) "span too wide"]]
      (t/is (= {:min 1 :max 5} (c/validate schema {:min 1 :max 5})))
      (t/is (= ["span too wide"] (errors-of schema {:min 1 :max 50})))
      (t/is (= ["min must be <= max"] (errors-of schema {:min 9 :max 5})))))

  (t/testing "defaults are applied before the cross-field predicate"
    (let [schema [:validate {:min :int :max [:default :int 10]}
                  #(<= (:min %) (:max %)) "min must be <= max"]]
      (t/is (= {:min 5 :max 10} (c/validate schema {:min "5"})))
      (t/is (= ["min must be <= max"] (errors-of schema {:min "11"})))
      (t/is (= {:min ["missing required key"]} (errors-of schema {})))
      (t/is (= {:min ["should be an integer"]} (errors-of schema {:min "x"})))))

  (t/testing "nested defaults are applied before a nested cross-field predicate"
    (let [schema {:range [:validate {:min [:default :int 0] :max :int}
                          #(<= (:min %) (:max %)) "min must be <= max"]}]
      (t/is (= {:range {:min 0 :max 3}} (c/validate schema {:range {:max "3"}})))
      (t/is (= {:range ["min must be <= max"]} (errors-of schema {:range {:max -1}})))))

  (t/testing "predicate sees stripped map"
    (let [schema [:validate {:a :int} #(= #{:a} (set (keys %))) "extra keys"]]
      (t/is (= {:a 1} (c/validate schema {:a "1" :b 2}))))))

(t/deftest to-malli-constraints-test
  (t/testing "constrained primitives are kept as-is"
    (t/is (= [:map [:age [:int {:min 0 :max 120}]] [:ratio [:double {:min 0.0 :max 1.0}]] [:name [:string {:min 1}]]]
             (c/->malli {:age [:int {:min 0 :max 120}]
                         :ratio [:double {:min 0.0 :max 1.0}]
                         :name [:string {:min 1}]}))))

  (t/testing "regex schema converts to Malli :re"
    (let [pattern #"^[a-z]+$"]
      (t/is (= [:map [:slug [:re pattern]]]
               (c/->malli {:slug [:re pattern]})))))

  (t/testing ":validate converts to :and with :fn"
    (t/is (= [:and :int [:fn even?]]
             (c/->malli [:validate :int even?])))
    (t/is (= [:and :int [:fn {:error/message "must be even"} even?]]
             (c/->malli [:validate :int even? "must be even"]))))

  (t/testing "cross-field validator with {:closed true}"
    (let [pred #(<= (:min %) (:max %))]
      (t/is (= [:map {:closed true}
                [:range [:and
                         [:map {:closed true} [:min :int] [:max :int]]
                         [:fn {:error/message "bad"} pred]]]]
               (c/->malli {:range [:validate {:min :int :max :int} pred "bad"]} {:closed true}))))))

(t/deftest shared-default-and-presence-test
  (let [schema {:settings (fn [] (ct/default
                                  {:limits [ct/int]
                                   :mode [:default :keyword "safe"]
                                   :note (fn [] (ct/optional ct/str))}
                                  {:limits '("2" "3") :unused true}))
                :required [:or :nil :int]}
        decoder (c/compile-decoder schema)
        cleaned {:settings {:limits [2 3] :mode :safe} :required nil}]
    (t/is (= cleaned (c/validate schema {:required nil})))
    (t/is (= {:ok cleaned} (c/decode-result decoder {:required nil})))
    (t/is (= {:required ["missing required key"]} (errors-of schema {})))
    (t/is (= {:settings ["invalid type"]} (errors-of schema {:settings nil :required nil})))
    (t/is (= [:map
              [:mode {:optional true} :keyword]
              [:note {:optional true} [:maybe :string]]]
             (c/->malli {:mode (fn [] (ct/default ct/keyword "safe"))
                         :note (fn [] (ct/optional ct/str))})))
    (t/is (m/validate (c/output-schema decoder) cleaned)))

  (t/testing "invalid defaults are compile errors that locate the bad value"
    (let [schema {:settings [:default {:ports [[:int {:min 1}]]} {:ports ["0"]}]}]
      (doseq [compile-schema [c/compile-decoder c/compile-validator]]
        (t/is (= {:key :settings
                  :default {:ports ["0"]}
                  :issues [{:path [:ports 0] :code :invalid-value}]}
                 (compile-error compile-schema schema)))))
    (t/is (= "bad default"
             (try (c/compile-decoder {:a [:default [:validate :int (fn [_] (throw (Exception. "bad default")))] 1]})
                  (catch clojure.lang.ExceptionInfo e (ex-message (ex-cause e)))))))

  (t/testing "defaults are decoded once at compile time"
    (let [calls (atom 0)
          decoder (c/compile-decoder {:a [:default [:validate :int (fn [_] (swap! calls inc))] "1"]})]
      (dotimes [_ 3] (t/is (= {:ok {:a 1}} (c/decode-result decoder {}))))
      (t/is (= 1 @calls))))

  (t/testing ":default outside a map field is rejected"
    (doseq [schema [[:default :int 0]
                    (fn [] (ct/default ct/int 0))
                    {:a [[:default :int 0]]}
                    {:a [:set [:default :int 0]]}
                    {:a [:map-of :keyword [:default :int 0]]}
                    {:a [:or [:default :int 0] :string]}
                    {:a [:optional [:default :int 0]]}
                    {:a [:default [:default :int 0] 1]}]
            convert [c/compile-decoder c/->malli]]
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"only supported as a map field" (convert schema))))))

(t/deftest shared-validator-order-test
  (let [seen (atom [])
        schema {:entry [:or [:validate {:level [:default :int "2"]}
                             (fn [entry] (swap! seen conj [:level entry]) (even? (:level entry)))]
                        [:validate {:label :string}
                         (fn [entry] (swap! seen conj [:label entry]) true)]]}
        decoder (c/compile-decoder schema)]
    (doseq [run [(fn [value] (c/validate schema value))
                 (fn [value] (:ok (c/decode-result decoder value)))]]
      (reset! seen [])
      (t/is (= {:entry {:level 2}} (run {:entry {:label "later" :unknown 1}})))
      (t/is (= [[:level {:level 2}]] @seen))
      (reset! seen [])
      (t/is (= {:entry {:label "later"}} (run {:entry {:level "1" :label "later"}})))
      (t/is (= [[:level {:level 1}] [:label {:label "later"}]] @seen))
      (reset! seen [])
      (t/is (= {:entry {:label "later"}} (run {:entry {:level "invalid" :label "later"}})))
      (t/is (= [[:label {:label "later"}]] @seen)))))

(t/deftest typed-map-collision-test
  (let [schema {:scores [:map-of :keyword :int]}
        raw {:scores (array-map "ready" "1" :ready "2" :different "3")}
        decoder (c/compile-decoder schema)]
    (t/is (= {:error [{:path [:scores 1 :key] :code :key-collision}]}
             (c/decode-result decoder raw)))
    (t/is (= {:scores ["multiple input keys resolve to the same key"]} (errors-of schema raw)))
    (t/is (= {:error [{:path [:scores 1 :key] :code :key-collision}
                      {:path [:scores 2 :value] :code :invalid-value}]}
             (c/decode-result decoder (assoc-in raw [:scores :different] "invalid"))))
    (t/is (= {:scores {:different ["should be an integer"]
                       :malli/error ["multiple input keys resolve to the same key"]}}
             (errors-of schema (assoc-in raw [:scores :different] "invalid"))))
    (t/is (= {:ok {:scores {:ready 1 :different 3}}}
             (c/decode-result decoder (update raw :scores dissoc :ready)))))
  (t/testing "keys can also collide after nested map cleaning"
    (let [decoder (c/compile-decoder [:map-of {:id :int} :boolean])
          values (array-map {:id "1" :other true} true {:id 1} false)]
      (t/is (= {:error [{:path [1 :key] :code :key-collision}]}
               (c/decode-result decoder values)))))
  (t/testing "sets retain their normal deduplication behavior"
    (t/is (= {:ids #{1}} (c/validate {:ids [:set :int]} {:ids #{"1" 1}})))))

(t/deftest path-local-decoder-exception-test
  (let [called (atom 0)
        schema {:rows [{:score [:validate :int (fn [_]
                                                 (swap! called inc)
                                                 (throw (ex-info "not a public message" {})))]}]}
        decoder (c/compile-decoder schema)]
    (t/is (= {:error [{:path [:rows 0 :score] :code :decoder-exception}
                      {:path [:rows 1 :score] :code :invalid-value}]}
             (c/decode-result decoder {:rows [{:score 2} {:score "wrong"}]})))
    (t/is (= {:rows [{:score ["decoder raised an exception"]}
                     {:score ["should be an integer"]}]}
             (errors-of schema {:rows [{:score 2} {:score "wrong"}]})))
    (t/is (= 2 @called))
    (t/is (= {:error [{:path [:rows] :code :decoder-exception}]}
             (c/decode-result decoder {:rows (lazy-seq (throw (AssertionError. "synthetic")))})))
    (t/is (= {:error [{:path [] :code :invalid-value}]} (c/decode-result decoder [])))
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Validation failed" (c/validate schema [])))))

(t/deftest malli-transformers-test
  (let [schema {:score [:validate [:int {:min 1}] even? "must be even"]
                :fallback [:default :int "points:6"]
                :maybe [:optional :int]
                :raw [:map {:closed true} [:count :int]]}
        transformer (mt/transformer
                     {:decoders {:int (fn [value]
                                        (if (and (string? value) (.startsWith ^String value "points:"))
                                          (parse-long (subs value 7))
                                          value))}})
        opts {:transformer transformer}
        decoder (c/compile-decoder schema opts)
        raw {:score "points:4" :maybe nil :raw {:count "points:2"} :ignored 1}
        expected {:score 4 :fallback 6 :maybe nil :raw {:count 2}}]
    (t/is (= expected (c/validate schema raw opts)))
    (t/is (= {:ok expected} (c/decode-result decoder raw)))
    (t/is (= {:ok (assoc expected :score 8)} (c/decode-result decoder (assoc raw :score "8"))))
    (t/is (m/validate (c/output-schema decoder) expected))
    (t/is (= {:error [{:path [:score] :code :invalid-value}
                      {:path [:fallback] :code :invalid-value}
                      {:path [:raw] :code :invalid-value}]}
             (c/decode-result (c/compile-decoder (assoc schema :fallback :int))
                              (assoc raw :fallback "points:6"))))
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid :default value"
            (c/compile-decoder schema)))
    (t/is (= {:error [{:path [:score] :code :invalid-value}]}
             (c/decode-result decoder (assoc raw :score "points:0"))))
    (t/is (= {:error [{:path [:score] :code :predicate-failed}]}
             (c/decode-result decoder (assoc raw :score "points:3"))))
    (t/is (= {:error [{:path [:raw] :code :invalid-value}]}
             (c/decode-result decoder (assoc-in raw [:raw :extra] 1))))
    (t/is (= {:raw {:count ["should be an integer"]}}
             (try
               (c/validate schema (assoc-in raw [:raw :count] "invalid") opts)
               (catch clojure.lang.ExceptionInfo e (:errors (ex-data e)))))))

  (t/testing "exceptions from a custom transformer stay at its leaf"
    (let [transformer (mt/transformer
                       {:decoders {:int (fn [_] (throw (Exception. "not a public message")))}})
          decoder (c/compile-decoder {:attrs {:count :int}} {:transformer transformer})]
      (t/is (= {:error [{:path [:attrs :count] :code :decoder-exception}]}
               (c/decode-result decoder {:attrs {:count 2}}))))))

(t/deftest union-error-humanization-test
  (t/is (= {:v {:a ["should be a string"] :malli/error ["should be an integer"]}}
           (errors-of {:v [:or :int {:a :string}]} {:v {:a 123}})))
  (t/is (= {:v {:a ["should be a string"] :malli/error ["invalid type"]}}
           (errors-of {:v [:or [:int] {:a :string}]} {:v {:a 123}})))
  (t/is (= {:v [["should be an integer"]]}
           (errors-of {:v [:or :int [:int]]} {:v ["bad"]})))
  (t/is (= {:v [nil nil ["should be an integer"]]}
           (errors-of {:v [:or :int [:int]]} {:v [1 2 "bad"]})))
  (t/is (= {:v [nil nil ["should be an integer"]]}
           (errors-of {:v [:or {:a :string} [:int]]} {:v [1 2 "bad"]})))
  (t/is (= {:v {:x ["missing required key"] :items [nil ["should be an integer"]]}}
           (errors-of {:v [:or {:x :int} {:items [:int]}]} {:v {:items [1 "bad"]}})))
  (t/is (= {:v {"a" ["should be an integer"] :malli/error ["should be an integer"]}}
           (errors-of {:v [:or :int [:map-of :string :int]]} {:v (sorted-map "a" "bad")}))))

(t/deftest map-of-key-error-isolation-test
  (let [schema {:m [:map-of {:id :int} [:string]]}
        input {:m {{:id "bad"} ["a" "b"]}}]
    (t/is (= {:m {{:id "bad"} ["invalid key: {:id [\"should be an integer\"]}"]}}
             (errors-of schema input)))
    (t/is (= {:error [{:path [:m 0 :key :id] :code :invalid-value}]}
             (c/decode-result (c/compile-decoder schema) input))))
  (t/is (= {:m {{:id "bad"} {:id ["should be a string"]
                             :malli/error ["invalid key: {:id [\"should be an integer\"]}"]}}}
           (errors-of {:m [:map-of {:id :int} {:id :string}]}
                      {:m {{:id "bad"} {:id 123}}})))
  (t/is (= {:m {"1" [nil nil ["should be an integer"]]
                1 ["should be at least 10"]}}
           (errors-of {:m [:map-of [:int {:min 10}] [:int]]}
                      {:m (array-map "1" [1 2 "bad"] 1 [1])}))))

(t/deftest uuid-coercion-fallback-test
  (t/is (= {:m {"bad-uuid" ["should be a uuid" "should be an integer"]}}
           (errors-of {:m [:map-of :uuid :int]} {:m {"bad-uuid" "bad-int"}})))
  (t/is (= {:s #{["should be a uuid"]}}
           (errors-of {:s [:set :uuid]} {:s #{"bad-1" "bad-2"}}))))

(t/deftest schema-resolution-and-predicate-test
  (t/testing "circular and excessively deep thunks fail fast with ex-info"
    (let [calls (atom 0)
          loop-fn (fn loop-fn []
                    (when (> (swap! calls inc) 1000)
                      (throw (IllegalStateException. "unbounded thunk loop")))
                    loop-fn)]
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Circular"
              (c/compile-decoder {:a loop-fn})))
      (t/is (<= @calls 2)))
    (doseq [wrap [ct/optional ct/nullable #(ct/union ct/int %) #(ct/validate % any?)]]
      (let [unproductive (fn unproductive [] (wrap unproductive))]
        (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Circular"
                (c/compile-decoder unproductive)))
        (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Circular"
                (c/->malli {:a unproductive})))))
    (let [calls (atom 0)
          inf-fn (fn inf-fn [n]
                   (fn []
                     (when (> (swap! calls inc) 1000)
                       (throw (IllegalStateException. "unbounded schema depth")))
                     {:next (inf-fn (inc n))}))]
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"depth"
              (c/compile-decoder (inf-fn 0))))
      (t/is (< @calls 200)))
    (let [shared (fn [] (ct/optional ct/int))]
      (t/is (= {:a 1} (c/validate {:a shared :b shared} {:a "1"})))))

  (t/testing "Malli built-in predicate schemas work as leaves while unknown non-0-arity fns give clear ex-info"
    (t/is (= {:age 1} (c/validate {:age int?} {:age 1})))
    (t/is (= [:map [:name string?]] (c/->malli {:name string?})))
    (let [decoder (c/compile-decoder {:x pos-int?})]
      (t/is (= {:ok {:x 5}} (c/decode-result decoder {:x 5})))
      (t/is (= {:error [{:path [:x] :code :invalid-value}]}
               (c/decode-result decoder {:x 0}))))
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"0-arity thunk or registered Malli predicate"
            (c/compile-decoder {:x even?})))))

(t/deftest compile-time-validator-and-reserved-form-check-test
  (t/testing "compile-decoder validates [:validate ...] arguments at compile time"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"predicate"
            (c/compile-decoder {:a [:validate :int 123]})))
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"error message"
            (c/compile-decoder {:a [:validate :int even? 999]})))
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"predicate"
            (c/->malli {:a [:validate :int 123]}))))

  (t/testing "malformed reserved forms are rejected and 1-element Malli forms are preserved"
    (doseq [bad [[:or] [:enum] [:set] [:map-of] [:map-of :keyword]
                 [:optional] [:default] [:default :int] [:validate] [:validate :int]
                 [:re] [:and] [:fn] [:nullable] [:vector] [:vector :int :int]
                 [:enum {}] [:or {:error/message "x"}]]]
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid .* schema form"
              (c/compile-decoder {:x bad})))
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid .* schema form"
              (c/->malli {:x bad}))))
    (t/is (= [:map [:m [:map]] [:t [:tuple]]]
             (c/->malli {:m [:map] :t [:tuple]})))
    (let [decoder (c/compile-decoder {:m [:map] :t [:tuple]})]
      (t/is (= {:ok {:m {:any 1} :t []}}
               (c/decode-result decoder {:m {:any 1} :t []}))))))

(t/deftest decoder-interrupted-exception-test
  (let [decoder (c/compile-decoder
                 {:a [:validate :int (fn [_] (throw (InterruptedException. "stop")))]})
        outcome (try
                  (c/decode-result decoder {:a 1})
                  {:thrown? false :interrupted? false}
                  (catch InterruptedException _
                    {:thrown? true
                     :interrupted? (.isInterrupted (Thread/currentThread))})
                  (finally
                    (Thread/interrupted)))]
    (t/is (= {:thrown? true :interrupted? true} outcome))))

(t/deftest composite-presence-and-constrained-fn-test
  (t/testing "outer :validate preserves :default and :optional field presence"
    (let [default-schema {:age [:validate [:default :int 0] even? "must be even"]}
          default-decoder (c/compile-decoder default-schema)
          optional-schema {:age [:validate [:optional :int] #(or (nil? %) (even? %)) "must be even"]}
          optional-decoder (c/compile-decoder optional-schema)]
      (t/is (= {:age 0} (c/validate default-schema {})))
      (t/is (= {:ok {:age 0}} (c/decode-result default-decoder {})))
      (t/is (= {:key :age :default 1 :issues [{:path [] :code :predicate-failed}]}
               (compile-error c/compile-decoder {:age [:validate [:default :int 1] even? "must be even"]})))
      (t/is (= {} (c/validate optional-schema {})))
      (t/is (= {:ok {}} (c/decode-result optional-decoder {})))
      (t/is (= {:age nil} (c/validate optional-schema {:age nil})))
      (t/is (= {:age 4} (c/validate optional-schema {:age "4"})))
      (t/is (= [:map {:closed true} [:age :int]]
               (c/output-schema default-decoder)))
      (t/is (= [:map {:closed true} [:age {:optional true} [:maybe :int]]]
               (c/output-schema optional-decoder)))
      (t/is (m/validate (c/->malli default-schema) {}))
      (t/is (m/validate (c/->malli optional-schema) {}))))

  (t/testing "constrained schema resolves 0-arity typing functions in position 0"
    (let [schema {:age [ct/int {:min 0 :max 120}]
                  :name [ct/str {:min 1}]}
          decoder (c/compile-decoder schema)]
      (t/is (= {:age 10 :name "Ada"}
               (c/validate schema {:age "10" :name "Ada"})))
      (t/is (= {:ok {:age 10 :name "Ada"}}
               (c/decode-result decoder {:age "10" :name "Ada"})))
      (t/is (= {:age ["should be at least 0"]}
               (errors-of schema {:age "-1" :name "Ada"})))
      (t/is (= [:map [:age [:int {:min 0 :max 120}]] [:name [:string {:min 1}]]]
               (c/->malli schema))))))

(t/deftest datetime-diagnostics-and-json-schema-test
  (let [schema {:d :local-date
                :t :local-time
                :dt :local-date-time
                :odt :offset-date-time}]
    (t/is (= {:d ["should be a LocalDate"]
              :t ["should be a LocalTime"]
              :dt ["should be a LocalDateTime"]
              :odt ["should be an OffsetDateTime"]}
             (errors-of schema {:d "bad" :t "bad" :dt "bad" :odt "bad"})))
    (t/is (= {:type "object"
              :properties {:d {:type "string" :format "date"}
                           :t {:type "string" :format "time"}
                           :dt {:type "string" :format "date-time"}
                           :odt {:type "string" :format "date-time"}}
              :required [:d :t :dt :odt]}
             (mj/transform (c/->malli schema))))))

(t/deftest nil-opts-and-validator-contract-test
  (let [decoder (c/compile-decoder {:a :int} nil)]
    (t/is (= {:ok {:a 1}} (c/decode-result decoder {:a "1"}))))
  (t/is (= [:map [:a :int]] (c/->malli {:a :int} nil)))
  (t/is (= {:a 1} (c/validate {:a :int} {:a "1"} nil)))
  (t/is (= {:a 1} (c/validate [:validate {:a :int} map? nil] {:a "1"}))))

(t/deftest strict-numeric-and-uuid-strings-test
  (t/testing ":int accepts ASCII decimal digits only"
    (doseq [[s n] {"0" 0 "+7" 7 "-007" -7 "9223372036854775807" Long/MAX_VALUE}]
      (t/is (= n (c/validate :int s))))
    (doseq [s ["" " 1" "1 " "1\n" "0x10" "1.0" "9223372036854775808" "\uff11\uff12"]]
      (t/is (= ["should be an integer"] (errors-of :int s)) (pr-str s))))

  (t/testing ":double accepts finite decimal notation only"
    (doseq [[s n] {"1" 1.0 "-1.50" -1.5 "+2.5e3" 2500.0 "1E-2" 0.01}]
      (t/is (= n (c/validate :double s))))
    (doseq [s ["" "NaN" "Infinity" "-Infinity" "1e999" "-1e999" "\u00001.5" " 1.5" "1.5\n"
               "1.5f" "1d" "0x1.0p3" "\uff11.\uff15"]]
      (t/is (= ["should be a double"] (errors-of :double s)) (pr-str s))))

  (t/testing "non-finite numbers need an opt-in"
    (doseq [schema [:double [:double {:max 10.0}]]
            n [##NaN ##-Inf]]
      (t/is (= ["should be a finite double"] (errors-of schema n)))
      (t/is (= {:error [{:path [] :code :invalid-value}]}
               (c/decode-result (c/compile-decoder schema) n))))
    (let [decoder (c/compile-decoder [:double] {:allow-non-finite? true})]
      (t/is (= {:ok [##Inf ##-Inf ##Inf]}
               (c/decode-result decoder ["Infinity" "-Infinity" ##Inf])))
      (t/is (NaN? (first (:ok (c/decode-result decoder ["NaN"])))))
      (t/is (contains? (c/decode-result decoder ["1e999"]) :error))))

  (t/testing ":uuid accepts the 36-character form only"
    (t/is (= #uuid "550e8400-e29b-41d4-a716-446655440000"
             (c/validate :uuid "550E8400-E29B-41D4-A716-446655440000")))
    (doseq [s ["1-1-1-1-1" "550e8400e29b41d4a716446655440000"
               "550e8400-e29b-41d4-a716-446655440000\n"]]
      (t/is (= ["should be a uuid"] (errors-of :uuid s)) (pr-str s)))))

(t/deftest edn-safe-identifier-coercion-test
  (t/testing "identifiers that survive an EDN round trip are converted"
    (doseq [s ["foo" "foo-bar?" "a.b/c" "x-req" "->x" "a:b" "foo'" "\u540d\u524d" "nil" "123" "2xx"]]
      (t/is (= (keyword s) (c/validate :keyword s))))
    (doseq [s ["foo" "a.b/c" "+" "-" "/" "a/nil"]]
      (t/is (= (symbol s) (c/validate :symbol s)))))

  (t/testing "other strings stay strings and are rejected"
    (doseq [s ["" "user :admin true" "/foo" "foo/" "a/b/c" ":admin" "a::b" "a:" "a:/b" "a/1" "a\n"
               "a,b" "a;b" "a\"b" "(a)" "[a]" "{a}" "#a" "@a" "^a" "\\a" "a\u0000"]]
      (t/is (= ["should be a keyword"] (errors-of :keyword s)) (pr-str s))
      (t/is (= ["should be a symbol"] (errors-of :symbol s)) (pr-str s)))
    (doseq [s ["nil" "true" "false" "123" "+1" "-1x" "\uff11"]]
      (t/is (= ["should be a symbol"] (errors-of :symbol s)) (pr-str s))))

  (t/testing "long input is handled without exhausting the stack"
    (let [s (str/join (repeat 100000 "a:"))]
      (t/is (= ["should be a keyword"] (errors-of :keyword s)))
      (t/is (keyword? (c/validate :keyword (str s "a")))))))

(t/deftest malli-mode-test
  (let [pred #(pos? (:n %))
        schema {:a [:default :int 0]
                :b [:optional :string]
                :c [:validate {:n :int} pred "positive"]
                :d [:nullable [:vector {:min 1} :int]]}]
    (t/is (= [:map
              [:a {:optional true} :int]
              [:b {:optional true} [:maybe :string]]
              [:c [:and [:map [:n :int]] [:fn {:error/message "positive"} pred]]]
              [:d [:maybe [:vector {:min 1} :int]]]]
             (c/->malli schema)
             (c/->malli schema {:mode :input})))
    (t/is (= [:map {:closed true}
              [:a :int]
              [:b {:optional true} [:maybe :string]]
              [:c [:map {:closed true} [:n :int]]]
              [:d [:maybe [:vector {:min 1} :int]]]]
             (c/->malli schema {:mode :output})
             (c/output-schema (c/compile-decoder schema))))
    (t/is (= [:map [:a :int]]
             (c/->malli {:a [:default :int 0]} {:mode :output :closed false})))
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid :mode"
            (c/->malli schema {:mode :other})))))

(t/deftest top-level-schema-test
  (t/is (= 1 (c/validate ct/int "1")))
  (t/is (= [1 2] (c/validate [:int] ["1" 2])))
  (t/is (= {:a 1} (c/validate [:map-of :keyword :int] {"a" "1"})))
  (t/is (= "x" (c/validate [:or :int :string] "x")))
  (t/is (= {:a 1} (c/validate (fn [] {:a :int}) {:a "1" :b 2})))
  (t/is (nil? (c/validate [:nullable :int] nil)))
  (t/is (= ["should be an integer"] (errors-of :int "x"))))

(t/deftest collection-properties-test
  (t/testing "properties keep coercion and constrain the decoded collection"
    (doseq [[schema good expected bad message]
            [[[:vector {:min 2} :int] ["1" "2"] [1 2] ["1"] "should have at least 2 elements"]
             [[:set {:min 2} :keyword] #{"a" "b"} #{:a :b} #{"a" :a} "should have at least 2 elements"]
             [[:map-of {:max 1} :keyword :int] {"a" "1"} {:a 1} {"a" "1" "b" "2"} "should have at most 1 elements"]]]
      (t/is (= expected (c/validate schema good)))
      (t/is (= [message] (errors-of schema bad)))
      (t/is (= {:error [{:path [] :code :invalid-value}]}
               (c/decode-result (c/compile-decoder schema) bad)))))
  (t/is (= {:v [nil ["should be an integer"]]} (errors-of {:v [:vector {:min 5} :int]} {:v [1 "x"]})))
  (t/is (= ["ids please"] (errors-of [:vector {:error/message "ids please"} :int] 1)))
  (t/is (= [1 2] (c/validate [:vector :int] ["1" "2"])))

  (t/testing "union properties are recognized by their namespaced keys"
    (let [schema [:or {:error/message "id please"} :int :uuid]]
      (t/is (= 1 (c/validate schema "1")))
      (t/is (= ["id please"] (errors-of schema "x")))
      (t/is (= schema (c/->malli schema))))
    (t/is (= {:message "x"} (c/validate [:or {:message :string} :int] {:message "x"})))
    (t/is (= {:user/name "x"} (c/validate [:or {:user/name :string} :int] {:user/name "x"}))))

  (t/testing "an enum property map keeps a sequential value literal"
    (t/is (= [:enum 1 2] (c/->malli (ct/enum [1 2]))))
    (t/is (= [:enum {} [1 2]] (c/->malli (ct/enum {} [1 2]))))
    (t/is (= [1 2] (c/validate (ct/enum {} [1 2]) [1 2])))
    (t/is (contains? (c/decode-result (c/compile-decoder (ct/enum {} [1 2])) 1) :error))))

(t/deftest compiled-validator-test
  (let [expansions (atom 0)
        check (c/compile-validator {:age (fn [] (swap! expansions inc) ct/int)})]
    (t/is (= {:age 1} (check {:age "1" :extra 1})))
    (dotimes [_ 2]
      (t/is (= {:age ["should be an integer"]}
               (try (check {:age "x"})
                    (catch clojure.lang.ExceptionInfo e (:errors (ex-data e)))))))
    (t/is (= 1 @expansions))))

(t/deftest exception-cause-test
  (let [boom (ex-info "boom" {})
        cause-of (fn [schema value]
                   (try (c/validate schema value)
                        (catch clojure.lang.ExceptionInfo e (ex-cause e))))
        throwing [:validate :int (fn [_] (throw boom))]]
    (t/is (identical? boom (cause-of {:rows [{:n throwing}]} {:rows [{:n 1}]})))
    (t/is (identical? boom (cause-of [:or throwing :string] 1)))
    (t/is (nil? (cause-of {:n :int} {:n "x"})))
    (t/is (= {:error [{:path [] :code :decoder-exception}]}
             (c/decode-result (c/compile-decoder throwing) 1)))))

(t/deftest json-boundary-test
  (t/testing ":nullable requires the key and accepts nil"
    (let [decoder (c/compile-decoder {:a (ct/nullable ct/int)})]
      (t/is (= {:ok {:a nil}} (c/decode-result decoder {:a nil})))
      (t/is (= {:ok {:a 1}} (c/decode-result decoder {:a "1"})))
      (t/is (= {:error [{:path [:a] :code :missing-key}]} (c/decode-result decoder {})))))

  (t/testing "sequential input is accepted for :set"
    (t/is (= #{:a :b} (c/validate [:set :keyword] ["a" "b" "a"])))
    (t/is (= #{["should be an integer"]} (errors-of [:set :int] [1 "x"]))))

  (t/testing "strings match keyword enum members without creating keywords"
    (t/is (= :active (c/validate [:enum :active :inactive] "active")))
    (t/is (= :a/b (c/validate [:enum :a/b] "a/b")))
    (t/is (= "active" (c/validate [:enum "active" :active] "active")))
    (t/is (= {:status ["should be either :active or :inactive"]}
             (errors-of {:status [:enum :active :inactive]} {:status "other"}))))

  (t/testing ":key-fn finds input keys while output and issues use declared keys"
    (let [schema {:user-id :int
                  :profile {:nick-name [:optional :string]}
                  :settings [:default {:max-size [:default :int 1]} {:max-size 3}]}
          opts {:key-fn #(str/replace (name %) "-" "_")}
          decoder (c/compile-decoder schema opts)]
      (t/is (= {:ok {:user-id 1 :profile {:nick-name "Ada"} :settings {:max-size 3}}}
               (c/decode-result decoder {"user_id" "1" "profile" {"nick_name" "Ada"}})))
      (t/is (= {:ok {:user-id 1 :profile {} :settings {:max-size 1}}}
               (c/decode-result decoder {"user_id" "1" "profile" {} "settings" {}})))
      (t/is (= {:error [{:path [:user-id] :code :missing-key}]}
               (c/decode-result decoder {:user-id 1 "profile" {}})))
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"same input key"
              (c/compile-decoder {:a/x :int :b/x :int} {:key-fn name}))))))

(defn- java-map [^java.util.Map m] (java.util.HashMap. m))
(defn- java-list [^java.util.Collection items] (java.util.ArrayList. items))
(defn- java-set [^java.util.Collection items] (java.util.HashSet. items))

(t/deftest coercion-mode-and-guards-test
  (t/testing ":strict disables built-in coercion"
    (let [opts {:coercion :strict}]
      (doseq [[schema value] [[:int "1"] [:double 1] [:boolean "true"] [:keyword "a"] [:local-date "2026-01-15"]
                              [[:enum :a] "a"] [[:set :int] [1]] [[:int] (java-list [1])]
                              [{:a :int} (java-map {:a 1})]]]
        (t/is (contains? (c/decode-result (c/compile-decoder schema) value) :ok) (pr-str schema))
        (t/is (contains? (c/decode-result (c/compile-decoder schema opts) value) :error) (pr-str schema)))
      (t/is (= {:a 1 :b [2]} (c/validate {:a :int :b [:int]} {:a 1 :b '(2) :c 3} opts)))))

  (t/testing "Java collections decode to Clojure collections"
    (let [input (java-map {:ids (java-list ["1" "2"])
                           :tags (java-set ["a"])
                           :scores (java-map {"x" "1"})})
          schema {:ids [:int] :tags [:set :keyword] :scores [:map-of :keyword :int]}
          result (c/validate schema input)]
      (t/is (= {:ids [1 2] :tags #{:a} :scores {:x 1}} result))
      (t/is (every? coll? (cons result (vals result))))
      (t/is (= {:ids [["should be an integer"]]}
               (errors-of {:ids [:int]} {:ids (java-list ["x"])})))))

  (t/testing ":max-items bounds every collection, including infinite sequences"
    (let [opts {:max-items 2}
          decoder (c/compile-decoder {:v [:optional [:int]] :s [:optional [:set :int]]
                                      :m [:optional [:map-of :int :int]]}
                                     opts)]
      (t/is (= {:ok {:v [1 2]}} (c/decode-result decoder {:v [1 2]})))
      (doseq [[k value] {:v (range) :s #{1 2 3} :m {1 1 2 2 3 3}}]
        (t/is (= {:error [{:path [k] :code :too-many-items}]} (c/decode-result decoder {k value}))))
      (t/is (= ["should have fewer items"]
               (try (c/validate [:int] (range) opts)
                    (catch clojure.lang.ExceptionInfo e (:errors (ex-data e))))))))

  (t/testing ":max-items accepts the largest long"
    (let [opts {:max-items Long/MAX_VALUE}]
      (doseq [[schema value] [[[:int] []] [[:int] [1]] [[:set :int] #{1}] [[:map-of :int :int] {1 2}]]]
        (t/is (= {:ok value} (c/decode-result (c/compile-decoder schema opts) value)))
        (t/is (= value (c/validate schema value opts))))))

  (t/testing "only successfully decoded set members can collide"
    (let [decoder (c/compile-decoder [:set {:x [:nullable :int]}] {:set-collision :error})]
      (t/is (= {:error [{:path [0 :x] :code :missing-key}]}
               (c/decode-result decoder [{} {:x nil}])))
      (t/is (= {:error [{:path [1 :x] :code :missing-key}]}
               (c/decode-result decoder [{:x nil} {}])))
      (t/is (= {:error [{:path [1] :code :value-collision}]}
               (c/decode-result decoder [{:x nil} {:x nil}])))))

  (t/testing ":set-collision :error reports items that become equal"
    (let [opts {:set-collision :error}
          decoder (c/compile-decoder {:ids [:set :int]} opts)]
      (t/is (= {:ok {:ids #{1 2}}} (c/decode-result decoder {:ids ["1" 2]})))
      (t/is (= {:error [{:path [:ids 1] :code :value-collision}
                        {:path [:ids 2] :code :invalid-value}]}
               (c/decode-result decoder {:ids ["1" 1 "x"]})))
      (doseq [ids [[1 "1"] [1 "1" "x"]]]
        (let [e (t/is (thrown? clojure.lang.ExceptionInfo
                        (c/validate {:ids [:set :int]} {:ids ids} opts)))]
          (t/is (= {:ids ["multiple input items resolve to the same value"]}
                   (:errors (ex-data e))))))))

  (t/testing "invalid options are rejected"
    (doseq [opts [{:coercion :loose} {:max-items -1} {:key-fn 1} {:set-collision true}]]
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid .* option" (c/compile-decoder :int opts))))))

(defn- tree-schema []
  {:value :int
   :children (ct/default (ct/seq tree-schema) [])})

(defn- optional-chain []
  (ct/optional {:next optional-chain}))

(declare expression-schema)

(defn- operation-schema []
  {:op [:enum :add :mul] :args [:vector {:min 1} expression-schema]})

(defn- expression-schema []
  (ct/union ct/int operation-schema))

(t/deftest recursive-schema-test
  (t/testing "self references"
    (let [decoder (c/compile-decoder tree-schema)
          input {:value "1" :children [{:value "2" :extra 1} {:value 3 :children []}]}
          expected {:value 1 :children [{:value 2 :children []} {:value 3 :children []}]}]
      (t/is (= {:ok expected} (c/decode-result decoder input)))
      (t/is (= {:error [{:path [:children 0 :children 0 :value] :code :invalid-value}]}
               (c/decode-result decoder {:value 1 :children [{:value 1 :children [{:value "x"}]}]})))
      (t/is (= {:children [{:value ["missing required key"]}]}
               (errors-of tree-schema {:value 1 :children [{}]})))
      (t/is (= [:schema {:registry {::c/ref-1 [:map {:closed true}
                                               [:value :int]
                                               [:children [:vector [:ref ::c/ref-1]]]]}}
                [:ref ::c/ref-1]]
               (c/output-schema decoder)))
      (t/is (m/validate (c/output-schema decoder) expected))
      (t/is (not (m/validate (c/output-schema decoder) {:value 1})))
      (t/is (m/validate (c/->malli tree-schema) {:value 1 :children [{:value 2}]}))
      (t/is (map? (mj/transform (c/->malli tree-schema))))))

  (t/testing "a reference in field position keeps the presence of its schema"
    (t/is (= {:next {:next nil}} (c/validate optional-chain {:next {:next nil}})))
    (t/is (= {:next {}} (c/validate {:next optional-chain} {:next {}}))))

  (t/testing "mutual references nested in another schema"
    (let [schema {:left expression-schema :right expression-schema}
          input {:left {:op "add" :args ["1" {:op "mul" :args [2]}]} :right "3"}
          expected {:left {:op :add :args [1 {:op :mul :args [2]}]} :right 3}]
      (t/is (= expected (c/validate schema input)))
      (t/is (m/validate (c/->malli schema {:mode :output}) expected))))

  (t/testing "options and defaults reach recursive references"
    (let [node (fn node []
                 {:id :int :child [:default [:nullable node] {:id "7" :child nil}]})]
      (t/is (= {:id 1 :child {:id 7 :child nil}} (c/validate node {"id" 1} {:key-fn name})))
      (t/is (= {:id 1 :child {:id 2 :child nil}}
               (c/validate node {"id" 1 "child" {"id" 2 "child" nil}} {:key-fn name})))))

  (t/testing "defaults that expand forever are compile errors"
    (let [node (fn node [] {:child [:default node {}]})]
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid :default value"
              (c/compile-decoder node)))))

  (t/testing "input nesting is bounded"
    (let [nested (fn [depth] (nth (iterate (fn [v] {:next v}) nil) depth))
          decoder (c/compile-decoder optional-chain)]
      (t/is (= {:ok (nested 200)} (c/decode-result decoder (nested 200))))
      (t/is (= [:max-depth-exceeded]
               (mapv :code (:error (c/decode-result decoder (nested 20000))))))
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Validation failed"
              (c/validate optional-chain (nested 20000)))))))
