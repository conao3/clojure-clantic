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
