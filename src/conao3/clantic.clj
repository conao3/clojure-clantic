(ns conao3.clantic
  (:require
   [malli.core :as m]
   [malli.error :as me]))

(set! *warn-on-reflection* true)

(defn- vector-schema? [v]
  (and (vector? v) (= 1 (count v)) (not= :optional (first v))))
(m/=> vector-schema? [:=> [:cat :any] :boolean])

(defn- optional-schema? [v]
  (and (vector? v) (= 2 (count v)) (= :optional (first v))))
(m/=> optional-schema? [:=> [:cat :any] :boolean])

(defn- default-schema? [v]
  (and (vector? v) (= 3 (count v)) (= :default (first v))))
(m/=> default-schema? [:=> [:cat :any] :boolean])

(defn- union-schema? [v]
  (and (vector? v) (>= (count v) 2) (= :or (first v))))
(m/=> union-schema? [:=> [:cat :any] :boolean])

(defn- enum-schema? [v]
  (and (vector? v) (>= (count v) 2) (= :enum (first v))))
(m/=> enum-schema? [:=> [:cat :any] :boolean])

(defn- map-of-schema? [v]
  (and (vector? v) (= 3 (count v)) (= :map-of (first v))))
(m/=> map-of-schema? [:=> [:cat :any] :boolean])

(defn- set-schema? [v]
  (and (vector? v) (= 2 (count v)) (= :set (first v))))
(m/=> set-schema? [:=> [:cat :any] :boolean])

(def ^:private constrainable-types
  #{:string :int :double :boolean :keyword :symbol :uuid})

(defn- constrained-schema? [v]
  (and (vector? v)
       (= 2 (count v))
       (contains? constrainable-types (first v))
       (map? (second v))))
(m/=> constrained-schema? [:=> [:cat :any] :boolean])

(defn- validate-schema? [v]
  (and (vector? v)
       (contains? #{3 4} (count v))
       (= :validate (first v))))
(m/=> validate-schema? [:=> [:cat :any] :boolean])

(declare schema->malli)

(defn- convert-schema
  ([v] (convert-schema v nil))
  ([v opts]
   (cond
     (nil? v) :nil
     (fn? v) (convert-schema (v) opts)
     (validate-schema? v) (let [[_ inner pred error-message] v
                                inner-malli (convert-schema inner opts)
                                pred (if (::guard-validators opts)
                                       (let [inner-valid? (m/validator inner-malli)]
                                         (fn [x] (or (not (inner-valid? x)) (pred x))))
                                       pred)]
                            [:and
                             inner-malli
                             (if error-message
                               [:fn {:error/message error-message} pred]
                               [:fn pred])])
     (default-schema? v) (convert-schema (second v) opts)
     (optional-schema? v) [:maybe (convert-schema (second v) opts)]
     (union-schema? v) (into [:or] (map #(convert-schema % opts) (rest v)))
     (enum-schema? v) (if (and (= 2 (count v)) (sequential? (second v)))
                        (into [:enum] (second v))
                        v)
     (map-of-schema? v) [:map-of (convert-schema (nth v 1) opts) (convert-schema (nth v 2) opts)]
     (set-schema? v) [:set (convert-schema (second v) opts)]
     (vector-schema? v) [:vector (convert-schema (first v) opts)]
     (map? v) (schema->malli v opts)
     (= :local-date v) [:fn #(instance? java.time.LocalDate %)]
     (= :local-time v) [:fn #(instance? java.time.LocalTime %)]
     (= :local-date-time v) [:fn #(instance? java.time.LocalDateTime %)]
     (= :offset-date-time v) [:fn #(instance? java.time.OffsetDateTime %)]
     :else v)))
(m/=> convert-schema [:function
                      [:=> [:cat :any] :any]
                      [:=> [:cat :any [:maybe :map]] :any]])

(defn- schema->malli
  ([schema] (schema->malli schema nil))
  ([schema opts]
   (let [header (if (:closed opts) [:map {:closed true}] [:map])]
     (->> schema
          (map (fn [[k v]]
                 (cond
                   (optional-schema? v) [k {:optional true} (convert-schema v opts)]
                   (default-schema? v) [k {:optional true} (convert-schema v opts)]
                   :else [k (convert-schema v opts)])))
          (into header)))))
(m/=> schema->malli [:function
                     [:=> [:cat :map] [:vector :any]]
                     [:=> [:cat :map [:maybe :map]] [:vector :any]]])

(declare coerce-by-schema coerce-value select-value)

(defn- coerce-to-type [target-type v]
  (try
    (case target-type
      :int (cond
             (int? v) v
             (string? v) (Long/parseLong ^String v)
             :else v)
      :double (cond
                (double? v) v
                (int? v) (double v)
                (string? v) (Double/parseDouble ^String v)
                :else v)
      :boolean (cond
                 (boolean? v) v
                 (string? v) (case v
                               "true" true
                               "false" false
                               v)
                 :else v)
      :string v
      :keyword (cond
                 (keyword? v) v
                 (string? v) (keyword v)
                 :else v)
      :symbol (cond
                (symbol? v) v
                (string? v) (symbol v)
                :else v)
      :uuid (cond
              (uuid? v) v
              (string? v) (parse-uuid v)
              :else v)
      :local-date (cond
                    (instance? java.time.LocalDate v) v
                    (string? v) (java.time.LocalDate/parse ^CharSequence v)
                    :else v)
      :local-time (cond
                    (instance? java.time.LocalTime v) v
                    (string? v) (java.time.LocalTime/parse ^CharSequence v)
                    :else v)
      :local-date-time (cond
                         (instance? java.time.LocalDateTime v) v
                         (string? v) (java.time.LocalDateTime/parse ^CharSequence v)
                         :else v)
      :offset-date-time (cond
                          (instance? java.time.OffsetDateTime v) v
                          (string? v) (java.time.OffsetDateTime/parse ^CharSequence v)
                          :else v)
      v)
    (catch Exception _ v)))
(m/=> coerce-to-type [:=> [:cat :keyword :any] :any])

(defn- try-coerce-union [types v]
  (reduce
   (fn [_ schema-type]
     (let [coerced (coerce-value schema-type v)
           malli-schema (convert-schema schema-type)]
       (if (m/validate malli-schema coerced)
         (reduced coerced)
         v)))
   v
   types))
(m/=> try-coerce-union [:=> [:cat [:sequential :any] :any] :any])

(defn- coerce-value [schema-v v]
  (cond
    (fn? schema-v) (coerce-value (schema-v) v)
    (keyword? schema-v) (coerce-to-type schema-v v)
    (constrained-schema? schema-v) (coerce-to-type (first schema-v) v)
    (validate-schema? schema-v) (let [inner (second schema-v)
                                      coerced (coerce-value inner v)]
                                  (if (m/validate (convert-schema inner) coerced)
                                    (select-value inner coerced)
                                    coerced))
    (default-schema? schema-v) (coerce-value (second schema-v) v)
    (optional-schema? schema-v) (when (some? v) (coerce-value (second schema-v) v))
    (union-schema? schema-v) (try-coerce-union (rest schema-v) v)
    (map-of-schema? schema-v) (if (map? v)
                                (into {} (map (fn [[k val]]
                                                [(coerce-value (nth schema-v 1) k)
                                                 (coerce-value (nth schema-v 2) val)])
                                              v))
                                v)
    (set-schema? schema-v) (if (set? v)
                             (into #{} (map #(coerce-value (second schema-v) %) v))
                             v)
    (vector-schema? schema-v) (if (sequential? v)
                                (mapv #(coerce-value (first schema-v) %) v)
                                v)
    (map? schema-v) (if (map? v)
                      (coerce-by-schema schema-v v)
                      v)
    :else v))
(m/=> coerce-value [:=> [:cat :any :any] :any])

(defn- coerce-by-schema [schema value]
  (->> schema
       (map (fn [[k schema-v]]
              (when (contains? value k)
                [k (coerce-value schema-v (get value k))])))
       (filter some?)
       (into {})))
(m/=> coerce-by-schema [:=> [:cat :map :map] :map])

(declare select-by-schema)

(defn- select-value [schema-v v]
  (cond
    (fn? schema-v) (select-value (schema-v) v)
    (validate-schema? schema-v) (select-value (second schema-v) v)
    (default-schema? schema-v) (select-value (second schema-v) v)
    (optional-schema? schema-v) (when (some? v) (select-value (second schema-v) v))
    (map-of-schema? schema-v) (if (map? v)
                                (into {} (map (fn [[k val]]
                                                [(select-value (nth schema-v 1) k)
                                                 (select-value (nth schema-v 2) val)])
                                              v))
                                v)
    (set-schema? schema-v) (if (set? v)
                             (into #{} (map #(select-value (second schema-v) %) v))
                             v)
    (vector-schema? schema-v) (if (sequential? v)
                                (mapv #(select-value (first schema-v) %) v)
                                v)
    (map? schema-v) (if (map? v)
                      (select-by-schema schema-v v)
                      v)
    :else v))
(m/=> select-value [:=> [:cat :any :any] :any])

(defn- select-by-schema [schema value]
  (->> schema
       (map (fn [[k schema-v]]
              (cond
                (contains? value k) [k (select-value schema-v (get value k))]
                (default-schema? schema-v) [k (nth schema-v 2)]
                (optional-schema? schema-v) nil
                :else [k (get value k)])))
       (filter some?)
       (into {})))
(m/=> select-by-schema [:=> [:cat :map :map] :map])

(defn- explain-humanized [schema value]
  (some-> (m/explain schema value) me/humanize))
(m/=> explain-humanized [:=> [:cat :any :any] [:maybe [:or :map [:vector :any]]]])

(defn ->malli
  "Convert a clantic schema into a standard Malli schema.
  Pass {:closed true} to emit closed map schemas."
  ([schema]
   (convert-schema schema nil))
  ([schema opts]
   (convert-schema schema opts)))
(m/=> ->malli [:function
               [:=> [:cat :any] :any]
               [:=> [:cat :any :map] :any]])

(def ^:private Model
  [:schema {:registry {::model [:or
                                :map
                                [:and
                                 [:vector :any]
                                 [:cat [:= :validate] [:schema [:ref ::model]] [:fn ifn?] [:? :string]]]]}}
   ::model])

(defn validate
  "Coerce `value` with `schema`, validate it, and return the cleaned map.
  `schema` is a map schema or a `[:validate schema pred]` /
  `[:validate schema pred error-message]` vector wrapping one."
  [schema value]
  (let [coerced-value (coerce-value schema value)
        malli-schema (convert-schema schema {::guard-validators true})]
    (if (m/validate malli-schema coerced-value)
      (select-value schema coerced-value)
      (throw (ex-info "Validation failed" {:errors (explain-humanized malli-schema coerced-value)
                                           :value value
                                           :schema schema})))))
(m/=> validate [:=> [:cat Model :map] :map])

(deftype ^:private CompiledDecoder [decode form])

(def ^:private Decoder [:fn #(instance? CompiledDecoder %)])
(def ^:private Issue [:map {:closed true} [:path [:vector :any]] [:code :keyword]])
(def ^:private DecodeResult
  [:or [:map {:closed true} [:ok :any]]
   [:map {:closed true} [:error [:vector {:min 1} Issue]]]])

(defn- issue [path code]
  {:error [{:path path :code code}]})
(m/=> issue [:=> [:cat [:vector :any] :keyword] DecodeResult])

(defn- collect-results [target results]
  (let [[values issues]
        (reduce (fn [[values issues] result]
                  (if-let [errors (:error result)]
                    [values (into issues errors)]
                    [(conj values (:ok result)) issues]))
                [target []]
                results)]
    (if (seq issues) {:error issues} {:ok values})))
(m/=> collect-results [:=> [:cat coll? [:sequential DecodeResult]] DecodeResult])

(defn- resolve-schema [schema]
  (if (fn? schema) (recur (schema)) schema))
(m/=> resolve-schema [:=> [:cat :any] :any])

(declare compile-node)

(defn- compile-map-node [schema]
  (let [fields (mapv (fn [[key schema]]
                       (let [schema (resolve-schema schema)]
                         (assoc (compile-node schema)
                                :key key
                                :optional? (optional-schema? schema)
                                :default? (default-schema? schema)
                                :default (when (default-schema? schema) (nth schema 2)))))
                     schema)]
    {:form (into [:map {:closed true}]
                 (map (fn [{:keys [key optional? form]}]
                        (if optional? [key {:optional true} form] [key form])))
                 fields)
     :decode
     (fn [value path]
       (if (map? value)
         (collect-results
          {}
          (keep (fn [{:keys [key optional? default? default decode]}]
                  (let [field-path (conj path key)]
                    (cond
                      (or default? (contains? value key))
                      (let [result (decode (get value key default) field-path)]
                        (if (:error result) result {:ok [key (:ok result)]}))

                      optional? nil
                      :else (issue field-path :missing-key))))
                fields))
         (issue path :invalid-value)))}))
(m/=> compile-map-node [:=> [:cat :map] :map])

(defn- compile-collection-node [type accepts? target schema]
  (let [{:keys [form decode]} (compile-node schema)]
    {:form [type form]
     :decode (fn [value path]
               (if (accepts? value)
                 (collect-results target (map-indexed (fn [index item]
                                                        (decode item (conj path index)))
                                                      value))
                 (issue path :invalid-value)))}))
(m/=> compile-collection-node [:=> [:cat :keyword ifn? coll? :any] :map])

(defn- compile-map-of-node [[_ key-schema value-schema]]
  (let [{key-form :form decode-key :decode} (compile-node key-schema)
        {value-form :form decode-value :decode} (compile-node value-schema)]
    {:form [:map-of key-form value-form]
     :decode
     (fn [value path]
       (if (map? value)
         (collect-results
          {}
          (map-indexed (fn [index [key item]]
                         (let [entry-path (conj path index)
                               key-result (decode-key key (conj entry-path :key))
                               value-result (decode-value item (conj entry-path :value))]
                           (collect-results [] [key-result value-result])))
                       value))
         (issue path :invalid-value)))}))
(m/=> compile-map-of-node [:=> [:cat [:vector :any]] :map])

(defn- compile-union-node [schemas]
  (let [branches (mapv compile-node schemas)]
    {:form (into [:or] (map :form) branches)
     :decode (fn [value path]
               (loop [[branch & remaining] branches
                      issues []]
                 (if branch
                   (let [result ((:decode branch) value path)]
                     (if-let [errors (:error result)]
                       (recur remaining (into issues errors))
                       result))
                   {:error (into [] (distinct) issues)})))}))
(m/=> compile-union-node [:=> [:cat [:sequential :any]] :map])

(defn- compile-validator-node [[_ schema pred]]
  (let [{:keys [decode] :as node} (compile-node schema)]
    (assoc node :decode
           (fn [value path]
             (let [result (decode value path)]
               (if (:error result)
                 result
                 (try
                   (if (pred (:ok result)) result (issue path :predicate-failed))
                   (catch Exception _ (issue path :decoder-exception))
                   (catch AssertionError _ (issue path :decoder-exception)))))))))
(m/=> compile-validator-node [:=> [:cat [:vector :any]] :map])

(defn- compile-leaf-node [schema]
  (let [form (convert-schema schema)
        valid? (m/validator form)
        target (if (constrained-schema? schema) (first schema) schema)]
    {:form form
     :decode (fn [value path]
               (try
                 (let [coerced (if (keyword? target) (coerce-to-type target value) value)]
                   (if (valid? coerced)
                     {:ok coerced}
                     (issue path :invalid-value)))
                 (catch Exception _ (issue path :decoder-exception))
                 (catch AssertionError _ (issue path :decoder-exception))))}))
(m/=> compile-leaf-node [:=> [:cat :any] :map])

(defn- compile-node [schema]
  (let [schema (resolve-schema schema)]
    (cond
      (map? schema) (compile-map-node schema)
      (default-schema? schema) (compile-node (second schema))
      (optional-schema? schema) (let [{:keys [form decode]} (compile-node (second schema))]
                                  {:form [:maybe form]
                                   :decode (fn [value path]
                                             (if (nil? value) {:ok nil} (decode value path)))})
      (validate-schema? schema) (compile-validator-node schema)
      (union-schema? schema) (compile-union-node (rest schema))
      (map-of-schema? schema) (compile-map-of-node schema)
      (set-schema? schema) (compile-collection-node :set set? #{} (second schema))
      (vector-schema? schema) (compile-collection-node :vector sequential? [] (first schema))
      :else (compile-leaf-node schema))))
(m/=> compile-node [:=> [:cat :any] :map])

(defn compile-decoder
  "Compile a Clantic schema once for reuse with decode-result and output-schema.
  Schema compilation errors are raised here."
  [schema]
  (let [{:keys [decode form]} (compile-node schema)]
    (CompiledDecoder. decode (m/form (m/schema form)))))
(m/=> compile-decoder [:=> [:cat :any] Decoder])

(defn decode-result
  "Coerce and validate input using a compiled decoder. Returns {:ok value} or
  {:error [{:path [...] :code keyword} ...]}."
  [^CompiledDecoder decoder value]
  (try
    ((.-decode decoder) value [])
    (catch Exception _ (issue [] :decoder-exception))
    (catch AssertionError _ (issue [] :decoder-exception))))
(m/=> decode-result [:=> [:cat Decoder :any] DecodeResult])

(defn output-schema
  "Return the Malli form for successful decoded values. Clantic maps are closed
  and defaulted map entries are required. Custom validators contribute their
  underlying shape and are checked during decoding."
  [^CompiledDecoder decoder]
  (.-form decoder))
(m/=> output-schema [:=> [:cat Decoder] :any])
