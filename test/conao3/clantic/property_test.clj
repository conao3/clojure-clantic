(ns conao3.clantic.property-test
  (:require
   [clojure.edn :as edn]
   [clojure.test :as t]
   [clojure.test.check :as tc]
   [clojure.test.check.generators :as gen]
   [clojure.test.check.properties :as prop]
   [conao3.clantic :as c]
   [conao3.clantic.typing :as ct]
   [malli.core :as m]))

(set! *warn-on-reflection* true)

(def ^:private valid-issue-codes
  #{:missing-key :invalid-value :predicate-failed :key-collision :value-collision
    :too-many-items :max-depth-exceeded :decoder-exception})

(defn- nan-safe= [a b]
  (cond
    (and (double? a) (Double/isNaN ^double a)
         (double? b) (Double/isNaN ^double b))
    true

    (and (map? a) (map? b))
    (and (= (count a) (count b))
         (every? (fn [[k va]]
                   (and (contains? b k)
                        (nan-safe= va (get b k))))
                 a))

    (and (sequential? a) (sequential? b))
    (and (= (count a) (count b))
         (every? true? (map nan-safe= a b)))

    (and (set? a) (set? b))
    (= a b)

    :else
    (= a b)))

(def ^:private field-key-gen
  (gen/elements [:a :b :c :d :id :name :items :score :tag]))

(def ^:private leaf-schema-gen
  (gen/elements
   [:int
    :double
    :boolean
    :string
    :keyword
    :symbol
    :uuid
    :nil
    :local-date
    :local-time
    :local-date-time
    :offset-date-time
    [:int {:min -10 :max 50}]
    [ct/int {:min 0 :max 100}]
    [:double {:min -10.0 :max 10.0}]
    [:string {:min 1 :max 8}]
    [:re #"^[a-z]{1,4}$"]
    [:enum "fast" "slow"]
    [:enum :admin :user]
    ct/str
    ct/int
    pos-int?
    string?
    [:validate :int even? "must be even"]]))

(defn- map-schema-gen [child-gen]
  (gen/let [ks (gen/not-empty (gen/vector-distinct field-key-gen {:min-elements 1 :max-elements 4}))
            entries (gen/tuple
                     (gen/vector
                      (gen/frequency
                       [[5 child-gen]
                        [2 (gen/fmap (fn [s] [:optional s]) child-gen)]
                        [2 (gen/elements [[:default :int 0]
                                          [:default :string "anon"]
                                          [:default :keyword :user]
                                          [:validate [:default :int 2] even? "must be even"]
                                          [:validate [:optional :int] #(or (nil? %) (even? %)) "must be even"]])]])
                      (count ks)))]
    (zipmap ks (first entries))))

(defn- node-schema-gen [depth]
  (if (zero? depth)
    leaf-schema-gen
    (let [sub (node-schema-gen (dec depth))]
      (gen/frequency
       [[5 leaf-schema-gen]
        [2 (map-schema-gen sub)]
        [2 (gen/fmap vector sub)]
        [1 (gen/fmap (fn [s] [:set s]) leaf-schema-gen)]
        [1 (gen/fmap (fn [s] [:nullable s]) sub)]
        [1 (gen/fmap (fn [s] [:vector {:max 2} s]) sub)]
        [2 (gen/let [k (gen/elements [:keyword :string :uuid [:int {:min 10}] {:id :int}])
                     v sub]
             [:map-of k v])]
        [2 (gen/let [b1 sub
                     b2 sub]
             [:or b1 b2])]
        [1 (gen/fmap (fn [m] [:validate m #(<= (count %) 4) "too many fields"])
                     (map-schema-gen leaf-schema-gen))]]))))

(def ^:private model-schema-gen
  (gen/one-of
   [(map-schema-gen (node-schema-gen 1))
    (gen/fmap (fn [m] [:validate m map? "must be map"])
              (map-schema-gen (node-schema-gen 1)))]))

(def ^:private scalar-value-gen
  (gen/one-of
   [gen/small-integer
    (gen/double* {:infinite? false :NaN? false :min -100.0 :max 100.0})
    gen/boolean
    (gen/elements ["0" "2" "42" "-5" "3.14" "true" "false" "fast" "abc" "bad"
                   "2026-01-15" "10:30:00" "2026-01-15T10:30:00" "2026-01-15T10:30:00+09:00"
                   "550e8400-e29b-41d4-a716-446655440000" "bad-uuid"])
    (gen/elements [:admin :user :other])
    (gen/elements ['sym 'other])
    (gen/return nil)
    (gen/return (java.time.LocalDate/of 2026 1 15))
    (gen/return (java.time.LocalTime/of 10 30 0))
    (gen/return (java.time.LocalDateTime/of 2026 1 15 10 30 0))
    (gen/return (java.time.OffsetDateTime/of 2026 1 15 10 30 0 0 java.time.ZoneOffset/UTC))
    (gen/fmap (fn [_] (random-uuid)) (gen/return nil))]))

(defn- value-for-schema-gen [schema]
  (let [s (if (and (fn? schema) (not (contains? #{pos-int? string?} schema)))
            (schema)
            schema)]
    (cond
      (map? s)
      (gen/let [pairs (apply gen/tuple
                             (map (fn [[k fs]]
                                    (gen/frequency
                                     [[6 (gen/fmap (fn [v] [k v]) (value-for-schema-gen fs))]
                                      [2 (gen/return nil)]
                                      [2 (gen/fmap (fn [v] [k v]) scalar-value-gen)]]))
                                  s))
                extra? gen/boolean
                extra-val scalar-value-gen]
        (cond-> (into {} (keep identity) pairs)
          extra? (assoc :extra-unlisted extra-val)))

      (and (vector? s) (= :validate (first s)))
      (value-for-schema-gen (second s))

      (and (vector? s) (= :vector (first s)))
      (gen/vector (value-for-schema-gen (peek s)) 0 3)

      (and (vector? s) (contains? #{:optional :nullable} (first s)))
      (gen/one-of [(gen/return nil) (value-for-schema-gen (second s))])

      (and (vector? s) (= :default (first s)))
      (value-for-schema-gen (second s))

      (and (vector? s) (= :or (first s)))
      (gen/one-of (conj (mapv value-for-schema-gen (rest s)) scalar-value-gen))

      (and (vector? s) (= :set (first s)))
      (gen/one-of
       [(gen/set (value-for-schema-gen (second s)) {:max-elements 3})
        (gen/vector scalar-value-gen 0 2)])

      (and (vector? s) (= :map-of (first s)))
      (gen/one-of
       [(gen/map (value-for-schema-gen (nth s 1))
                 (value-for-schema-gen (nth s 2))
                 {:max-elements 3})
        (gen/return (array-map "1" "2" 1 "bad"))
        (gen/return (sorted-map "a" "bad"))
        scalar-value-gen])

      (and (vector? s) (= 1 (count s)))
      (gen/one-of
       [(gen/vector (value-for-schema-gen (first s)) 0 3)
        scalar-value-gen])

      :else
      (case s
        :int (gen/elements [0 2 42 "10" "-4" "bad"])
        :double (gen/elements [0.0 1.5 3 "2.5" "bad"])
        :boolean (gen/elements [true false "true" "false" "yes"])
        :string (gen/elements ["abc" "hello" "" 123])
        :keyword (gen/elements [:admin :user "admin" 123])
        :symbol (gen/elements ['foo "foo" 123])
        :uuid (gen/elements [(random-uuid) "550e8400-e29b-41d4-a716-446655440000" "bad-uuid"])
        :nil (gen/elements [nil "nil"])
        :local-date (gen/elements [(java.time.LocalDate/of 2026 1 15) "2026-01-15" "bad"])
        :local-time (gen/elements [(java.time.LocalTime/of 10 30 0) "10:30:00" "bad"])
        :local-date-time (gen/elements [(java.time.LocalDateTime/of 2026 1 15 10 30 0) "2026-01-15T10:30:00" "bad"])
        :offset-date-time (gen/elements [(java.time.OffsetDateTime/of 2026 1 15 10 30 0 0 java.time.ZoneOffset/UTC)
                                         "2026-01-15T10:30:00+09:00"
                                         "bad"])
        scalar-value-gen))))

(def ^:private schema-and-input-gen
  (gen/let [schema model-schema-gen
            input (gen/frequency
                   [[7 (value-for-schema-gen schema)]
                    [2 (gen/map field-key-gen scalar-value-gen {:max-elements 4})]
                    [1 scalar-value-gen]])]
    [schema input]))

(def ^:private identifier-candidate-gen
  (gen/one-of
   [gen/string
    (gen/fmap #(apply str %) (gen/vector (gen/elements "aZ0:/.+-#'nil\"\\ \n\u540d\uff11") 0 6))]))

(t/deftest identifier-coercion-round-trips-through-edn-property-test
  (let [decoders (mapv c/compile-decoder [:keyword :symbol])
        result (tc/quick-check
                2000
                (prop/for-all [s identifier-candidate-gen]
                              (every? (fn [decoder]
                                        (let [{:keys [ok]} (c/decode-result decoder s)]
                                          (or (nil? ok) (= [ok] (edn/read-string (pr-str [ok]))))))
                                      decoders)))]
    (t/is (:pass? result) (pr-str (select-keys result [:seed :shrunk])))))

(t/deftest decoder-and-validate-equivalence-property-test
  (let [seed (or (some-> (System/getenv "CLANTIC_PBT_SEED") parse-long)
                 (System/currentTimeMillis))
        property (prop/for-all [[schema input] schema-and-input-gen]
                               (let [decoder (c/compile-decoder schema)
                                     out-schema (c/output-schema decoder)
                                     decoded (c/decode-result decoder input)]
                                 (if (contains? decoded :ok)
                                   (let [v (:ok decoded)
                                         validated (c/validate schema input)
                                         redecoded (c/decode-result decoder v)]
                                     (and (nan-safe= v validated)
                                          (m/validate out-schema v)
                                          (= out-schema (m/form (m/schema (c/->malli schema {:mode :output}))))
                                          (contains? redecoded :ok)
                                          (nan-safe= v (:ok redecoded))))
                                   (let [issues (:error decoded)
                                         valid-issues? (and (vector? issues)
                                                            (seq issues)
                                                            (every? #(and (vector? (:path %))
                                                                          (contains? valid-issue-codes (:code %)))
                                                                    issues))
                                         validate-outcome (try
                                                            (c/validate schema input)
                                                            {:status :returned}
                                                            (catch clojure.lang.ExceptionInfo e
                                                              {:status :ex-info
                                                               :message (ex-message e)
                                                               :has-errors? (some? (:errors (ex-data e)))})
                                                            (catch Throwable t
                                                              {:status :crashed :class (class t) :msg (.getMessage t)}))]
                                     (and valid-issues?
                                          (= {:status :ex-info
                                              :message "Validation failed"
                                              :has-errors? true}
                                             validate-outcome))))))
        num-tests (or (some-> (System/getenv "CLANTIC_PBT_NUM_TESTS") parse-long)
                      100)
        result (tc/quick-check num-tests property :seed seed)]
    (t/is (:pass? result)
          (pr-str {:seed (:seed result)
                   :fail (:fail result)
                   :shrunk (get-in result [:shrunk :smallest])
                   :result-data (:result-data result)}))))
