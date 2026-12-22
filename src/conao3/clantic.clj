(ns conao3.clantic
  (:require
   [malli.core :as m]
   [malli.error :as me]))

(set! *warn-on-reflection* true)

(def ^:private reserved-vector-tags
  #{:optional :default :or :enum :set :map-of :validate :map :tuple :re :and :fn})

(defn- vector-schema? [v]
  (and (vector? v)
       (= 1 (count v))
       (not (contains? reserved-vector-tags (first v)))))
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

(defn- validate-schema? [v]
  (and (vector? v)
       (contains? #{3 4} (count v))
       (= :validate (first v))))
(m/=> validate-schema? [:=> [:cat :any] :boolean])

(defn- validate-reserved-form! [v]
  (when (and (vector? v) (seq v))
    (let [tag (first v)
          n (count v)
          invalid? (case tag
                     :optional (not= n 2)
                     :default (not= n 3)
                     :validate (not (contains? #{3 4} n))
                     :or (< n 2)
                     :enum (< n 2)
                     :set (not (or (= n 2) (and (= n 3) (map? (second v)))))
                     :map-of (not (or (= n 3) (and (= n 4) (map? (second v)))))
                     (:re :and :fn) (< n 2)
                     false)]
      (when invalid?
        (throw (ex-info (str "Invalid " tag " schema form") {:schema v}))))))
(m/=> validate-reserved-form! [:=> [:cat :any] :nil])

(defn- validate-validator-args! [[_ _ pred error-message :as form]]
  (when-not (ifn? pred)
    (throw (ex-info "Validator predicate must implement IFn" {:schema form :pred pred})))
  (when-not (or (nil? error-message) (string? error-message))
    (throw (ex-info "Validator error message must be a string or nil"
                    {:schema form :error-message error-message}))))
(m/=> validate-validator-args! [:=> [:cat [:vector :any]] :nil])

(def ^:private malli-predicate-schemas
  (into #{} (filter fn?) (keys (m/default-schemas))))

(def ^:private max-schema-depth 128)
(def ^:private ^:dynamic *active-thunks* #{})
(def ^:private ^:dynamic *schema-depth* 0)

(defn- malli-predicate? [x]
  (contains? malli-predicate-schemas x))
(m/=> malli-predicate? [:=> [:cat :any] :boolean])

(defn- invoke-schema-thunk [thunk]
  (try
    (thunk)
    (catch clojure.lang.ArityException e
      (throw (ex-info "Schema function must be a 0-arity thunk or registered Malli predicate; wrap custom predicates in [:fn pred] or [:validate schema pred]"
                      {:schema thunk}
                      e)))))
(m/=> invoke-schema-thunk [:=> [:cat fn?] :any])

(defn- resolve-schema-step [schema seen depth]
  (cond
    (or (not (fn? schema)) (malli-predicate? schema))
    [schema seen depth]

    (contains? seen schema)
    (throw (ex-info "Circular schema thunk detected" {:schema schema}))

    (>= depth max-schema-depth)
    (throw (ex-info "Maximum schema nesting depth exceeded" {:schema schema :max-depth max-schema-depth}))

    :else
    (recur (invoke-schema-thunk schema) (conj seen schema) (inc depth))))
(m/=> resolve-schema-step [:=> [:cat :any [:set :any] :int] [:tuple :any [:set :any] :int]])

(defn- with-resolved-schema [schema f]
  (when (>= *schema-depth* max-schema-depth)
    (throw (ex-info "Maximum schema nesting depth exceeded" {:schema schema :max-depth max-schema-depth})))
  (let [[resolved seen next-depth] (resolve-schema-step schema *active-thunks* *schema-depth*)]
    (binding [*active-thunks* seen
              *schema-depth* (inc next-depth)]
      (f resolved))))
(m/=> with-resolved-schema [:=> [:cat :any ifn?] :any])

(defn- resolve-primitive-tag [x]
  (if (and (fn? x) (not (malli-predicate? x)))
    (with-resolved-schema x identity)
    x))
(m/=> resolve-primitive-tag [:=> [:cat :any] :any])

(defn- constrained-schema? [v]
  (and (vector? v)
       (= 2 (count v))
       (map? (second v))
       (contains? constrainable-types (resolve-primitive-tag (first v)))))
(m/=> constrained-schema? [:=> [:cat :any] :boolean])

(defn- extract-field-presence [schema]
  (with-resolved-schema schema
    (fn [s]
      (validate-reserved-form! s)
      (cond
        (validate-schema? s) (do
                               (validate-validator-args! s)
                               (extract-field-presence (second s)))
        (optional-schema? s) {:optional? true :default? false :default nil}
        (default-schema? s) {:optional? false :default? true :default (nth s 2)}
        :else {:optional? false :default? false :default nil}))))
(m/=> extract-field-presence [:=> [:cat :any] :map])

(declare schema->malli)

(defn- convert-schema
  ([v] (convert-schema v nil))
  ([v opts]
   (with-resolved-schema v
     (fn [v]
       (validate-reserved-form! v)
       (cond
         (nil? v) :nil
         (validate-schema? v) (let [[_ inner pred error-message] v]
                                (validate-validator-args! v)
                                [:and
                                 (convert-schema inner opts)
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
         (constrained-schema? v) [(resolve-primitive-tag (first v)) (second v)]
         (vector-schema? v) [:vector (convert-schema (first v) opts)]
         (map? v) (schema->malli v opts)
         (= :local-date v)
         [:fn {:error/message "should be a LocalDate"
               :json-schema {:type "string" :format "date"}}
          #(instance? java.time.LocalDate %)]

         (= :local-time v)
         [:fn {:error/message "should be a LocalTime"
               :json-schema {:type "string" :format "time"}}
          #(instance? java.time.LocalTime %)]

         (= :local-date-time v)
         [:fn {:error/message "should be a LocalDateTime"
               :json-schema {:type "string" :format "date-time"}}
          #(instance? java.time.LocalDateTime %)]

         (= :offset-date-time v)
         [:fn {:error/message "should be an OffsetDateTime"
               :json-schema {:type "string" :format "date-time"}}
          #(instance? java.time.OffsetDateTime %)]

         :else v)))))
(m/=> convert-schema [:function
                      [:=> [:cat :any] :any]
                      [:=> [:cat :any [:maybe :map]] :any]])

(defn- schema->malli
  ([schema] (schema->malli schema nil))
  ([schema opts]
   (let [header (if (:closed opts) [:map {:closed true}] [:map])]
     (->> schema
          (map (fn [[k v]]
                 (with-resolved-schema v
                   (fn [v]
                     (let [{:keys [optional? default?]} (extract-field-presence v)]
                       (if (or optional? default?)
                         [k {:optional true} (convert-schema v opts)]
                         [k (convert-schema v opts)]))))))
          (into header)))))
(m/=> schema->malli [:function
                     [:=> [:cat :map] [:vector :any]]
                     [:=> [:cat :map [:maybe :map]] [:vector :any]]])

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
              (string? v) (or (parse-uuid v) v)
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

(defn ->malli
  "Convert a Clantic schema into a standard Malli schema.
  Pass {:closed true} to emit closed map schemas.
  Defaulted map fields are emitted with {:optional true} to match accepted input
  keys; use compile-decoder with output-schema for the post-decode output contract."
  ([schema]
   (convert-schema schema {}))
  ([schema opts]
   (convert-schema schema (or opts {}))))
(m/=> ->malli [:function
               [:=> [:cat :any] :any]
               [:=> [:cat :any [:maybe :map]] :any]])

(def ^:private Model
  [:schema {:registry {::model [:or
                                :map
                                [:and
                                 [:vector :any]
                                 [:cat
                                  [:= :validate]
                                  [:schema [:ref ::model]]
                                  [:fn ifn?]
                                  [:? [:maybe :string]]]]]}}
   ::model])

;; Opaque runtime decoder representation returned by compile-decoder.
(deftype CompiledDecoder [decode form])

(def ^:private Decoder [:fn #(instance? CompiledDecoder %)])
(def ^:private Issue [:map {:closed true} [:path [:vector :any]] [:code :keyword]])
(def ^:private DecodeResult
  [:or [:map {:closed true} [:ok :any]]
   [:map {:closed true} [:error [:vector {:min 1} Issue]]]])

(def ^:private collision-error
  (m/schema [:any {:error/message "multiple input keys resolve to the same key"}]))

(def ^:private exception-error
  (m/schema [:any {:error/message "decoder raised an exception"}]))

;; Only the throwing API collects Malli errors, which may contain input values.
;; The compiled API exposes only declared paths, indices and issue codes.
(defn- failure
  ([value path code]
   {:value value :issues [{:path path :code code}]})
  ([value path code errors]
   (assoc (failure value path code) :errors (vec errors))))
(m/=> failure [:function
               [:=> [:cat :any [:vector :any] :keyword] :map]
               [:=> [:cat :any [:vector :any] :keyword [:sequential :map]] :map]])

(defn- normalize-humanize-value [v]
  (cond
    (map? v) (into {} (map (fn [[k val]] [(normalize-humanize-value k) (normalize-humanize-value val)])) v)
    (set? v) (into #{} (map normalize-humanize-value) v)
    (vector? v) (mapv normalize-humanize-value v)
    :else v))
(m/=> normalize-humanize-value [:=> [:cat :any] :any])

(defn- merge-failure-values [v1 v2]
  (cond
    (nil? v1) v2
    (nil? v2) v1
    (and (map? v1) (map? v2)) (merge-with merge-failure-values (into {} v1) v2)
    (and (vector? v1) (vector? v2))
    (let [n (max (count v1) (count v2))]
      (mapv (fn [i]
              (cond
                (>= i (count v1)) (nth v2 i)
                (>= i (count v2)) (nth v1 i)
                :else (merge-failure-values (nth v1 i) (nth v2 i))))
            (range n)))
    (and (set? v1) (set? v2)) (into (into #{} v1) v2)
    (and (not (vector? v1)) (vector? v2)) v2
    (and (not (coll? v1)) (coll? v2)) v2
    :else v1))
(m/=> merge-failure-values [:=> [:cat :any :any] :any])

(defn- sort-errors [errors]
  ;; Deeper paths must be humanized before shallower container or collision errors.
  (vec (sort-by (fn [error]
                  [(if (= ::key-collision (:type error)) 1 0)
                   (- (count (me/error-path error)))])
                errors)))
(m/=> sort-errors [:=> [:cat [:sequential :map]] [:vector :map]])

(defn- collapse-key-errors [key-result error-key]
  (if-let [errors (seq (:errors key-result))]
    (if (some #(seq (me/error-path %)) errors)
      (let [humanized (me/humanize (-> key-result
                                       (update :value normalize-humanize-value)
                                       (update :errors sort-errors)))
            messages (if (and (sequential? humanized) (every? string? humanized))
                       humanized
                       [(str "invalid key: " (pr-str humanized))])]
        (assoc key-result :errors
               (mapv (fn [msg]
                       {:in []
                        :path []
                        :value error-key
                        :schema (m/schema [:any {:error/message msg}])})
                     messages)))
      key-result)
    key-result))
(m/=> collapse-key-errors [:=> [:cat :map :any] :map])

(defn- structural-failure [value path code detailed?]
  (if detailed?
    (let [[schema type] (case code
                          :invalid-value [:any ::m/invalid-type]
                          :missing-key [:any ::m/missing-key]
                          :key-collision [collision-error ::key-collision]
                          :decoder-exception [exception-error nil])]
      (failure value path code [{:in [] :path [] :value value :schema (m/schema schema) :type type}]))
    (failure value path code)))
(m/=> structural-failure [:=> [:cat :any [:vector :any] :keyword :boolean] :map])

(defn- prefix-errors [result k]
  (if (:errors result)
    (update result :errors (fn [errors] (mapv #(update % :in (fn [path] (into [k] path))) errors)))
    result))
(m/=> prefix-errors [:=> [:cat :map :any] :map])

(defn- merge-errors [result child]
  (cond-> result
    (:issues child) (update :issues (fnil into []) (:issues child))
    (:errors child) (update :errors (fnil into []) (:errors child))))
(m/=> merge-errors [:=> [:cat :map :map] :map])

(defn- collect-results [target results]
  (reduce (fn [result child]
            (merge-errors (update result :value conj (:value child)) child))
          {:value target}
          results))
(m/=> collect-results [:=> [:cat coll? [:sequential :map]] :map])

(declare compile-node)

(defn- compile-map-node [schema opts]
  (let [detailed? (::detailed? opts false)
        fields (mapv (fn [[key schema]]
                       (with-resolved-schema schema
                         (fn [schema]
                           (let [{:keys [optional? default? default]} (extract-field-presence schema)]
                             (assoc (compile-node schema opts)
                                    :key key
                                    :optional? optional?
                                    :default? default?
                                    :default default)))))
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
                  (let [field-path (conj path key)
                        result (cond
                                 (or default? (contains? value key))
                                 (decode (get value key default) field-path)

                                 optional? nil
                                 :else (structural-failure nil field-path :missing-key detailed?))]
                    (when result
                      (-> result (update :value #(vector key %)) (prefix-errors key)))))
                fields))
         (structural-failure value path :invalid-value detailed?)))}))
(m/=> compile-map-node [:=> [:cat :map :map] :map])

(defn- compile-collection-node [type accepts? target schema opts]
  (let [detailed? (::detailed? opts false)
        {:keys [form decode]} (compile-node schema opts)]
    {:form [type form]
     :decode (fn [value path]
               (if (accepts? value)
                 (collect-results
                  target
                  (map-indexed
                   (fn [index item]
                     (let [result (decode item (conj path index))]
                       (prefix-errors result (if (= type :set) (:value result) index))))
                   value))
                 (structural-failure value path :invalid-value detailed?)))}))
(m/=> compile-collection-node [:=> [:cat :keyword ifn? coll? :any :map] :map])

(defn- compile-map-of-node [[_ key-schema value-schema] opts]
  (let [detailed? (::detailed? opts false)
        {key-form :form decode-key :decode} (compile-node key-schema opts)
        {value-form :form decode-value :decode} (compile-node value-schema opts)]
    {:form [:map-of key-form value-form]
     :decode
     (fn [value path]
       (if (map? value)
         (->
          (reduce (fn [result [index [key item]]]
                    (let [entry-path (conj path index)
                          key-path (conj entry-path :key)
                          key-result (decode-key key key-path)
                          key-failed? (boolean (seq (:issues key-result)))
                          decoded-key (:value key-result)
                          error-key (if key-failed? key decoded-key)
                          key-result (if detailed? (collapse-key-errors key-result error-key) key-result)
                          item-result (decode-value item (conj entry-path :value))
                          collision? (and (not key-failed?) (contains? (:seen result) decoded-key))]
                      (cond-> (-> result
                                  (merge-errors (prefix-errors key-result error-key))
                                  (merge-errors (prefix-errors item-result error-key)))
                        collision? (merge-errors (structural-failure value key-path :key-collision detailed?))
                        (not collision?) (update :value
                                                 (fn [m]
                                                   (if (contains? m error-key)
                                                     (update m error-key merge-failure-values (:value item-result))
                                                     (assoc m error-key (:value item-result)))))
                        (not key-failed?) (update :seen conj decoded-key))))
                  {:value {} :seen #{}}
                  (map-indexed vector value))
          (dissoc :seen))
         (structural-failure value path :invalid-value detailed?)))}))
(m/=> compile-map-of-node [:=> [:cat [:vector :any] :map] :map])

(defn- compile-union-node [schemas opts]
  (let [branches (mapv #(compile-node % opts) schemas)]
    {:form (into [:or] (map :form) branches)
     :decode (fn [value path]
               (loop [[branch & remaining] branches
                      failed nil]
                 (let [result ((:decode branch) value path)]
                   (if (:issues result)
                     (let [failed (if failed
                                    (-> (merge-errors failed result)
                                        (update :value merge-failure-values (:value result)))
                                    result)]
                       (if (seq remaining) (recur remaining failed) failed))
                     result))))}))
(m/=> compile-union-node [:=> [:cat [:sequential :any] :map] :map])

(defn- compile-validator-node [[_ schema pred error-message :as form] opts]
  (validate-validator-args! form)
  (let [detailed? (::detailed? opts false)
        predicate-schema (when detailed?
                           (m/schema (if error-message [:fn {:error/message error-message} pred] [:fn pred])))
        {:keys [decode] :as node} (compile-node schema opts)]
    (assoc node :decode
           (fn [value path]
             (let [result (decode value path)
                   decoded (:value result)]
               (cond
                 (:issues result) result
                 (pred decoded) result
                 detailed? (failure decoded path :predicate-failed
                                    [{:in [] :path [] :value decoded :schema predicate-schema}])
                 :else (failure decoded path :predicate-failed)))))))
(m/=> compile-validator-node [:=> [:cat [:vector :any] :map] :map])

(defn- compile-leaf-node [schema opts]
  (let [form (convert-schema schema)
        malli-schema (m/schema form)
        detailed? (::detailed? opts false)
        explain (when detailed? (m/explainer malli-schema))
        valid? (when-not detailed? (m/validator malli-schema))
        transform (when-let [transformer (:transformer opts)] (m/decoder malli-schema transformer))
        target (if (constrained-schema? form) (first form) schema)]
    {:form form
     :decode (fn [value path]
               (let [transformed (if transform (transform value) value)
                     coerced (if (keyword? target) (coerce-to-type target transformed) transformed)]
                 (if detailed?
                   (if-let [explanation (explain coerced)]
                     (failure coerced path :invalid-value (:errors explanation))
                     {:value coerced})
                   (if (valid? coerced)
                     {:value coerced}
                     (failure coerced path :invalid-value)))))}))
(m/=> compile-leaf-node [:=> [:cat :any :map] :map])

(defn- compile-node [schema opts]
  (with-resolved-schema schema
    (fn [schema]
      (validate-reserved-form! schema)
      (let [detailed? (::detailed? opts false)
            {:keys [decode] :as node}
            (cond
              (map? schema) (compile-map-node schema opts)
              (default-schema? schema) (compile-node (second schema) opts)
              (optional-schema? schema) (let [{:keys [form decode]} (compile-node (second schema) opts)]
                                          {:form [:maybe form]
                                           :decode (fn [value path]
                                                     (if (nil? value) {:value nil} (decode value path)))})
              (validate-schema? schema) (compile-validator-node schema opts)
              (union-schema? schema) (compile-union-node (rest schema) opts)
              (map-of-schema? schema) (compile-map-of-node schema opts)
              (set-schema? schema) (compile-collection-node :set set? #{} (second schema) opts)
              (vector-schema? schema) (compile-collection-node :vector sequential? [] (first schema) opts)
              :else (compile-leaf-node schema opts))]
        (assoc node :decode
               (fn [value path]
                 (try
                   (decode value path)
                   (catch InterruptedException e
                     (.interrupt (Thread/currentThread))
                     (throw e))
                   (catch Exception _ (structural-failure value path :decoder-exception detailed?))
                   (catch AssertionError _ (structural-failure value path :decoder-exception detailed?)))))))))
(m/=> compile-node [:=> [:cat :any :map] :map])

(defn validate
  "Coerce value with a Clantic map schema (optionally wrapped in validators).
  Return the cleaned map or throw ExceptionInfo (\"Validation failed\") with
  humanized :errors in ex-data.
  Note that ex-data also retains the raw unstripped :value and :schema; expose
  only :errors in external responses or logs, or use compile-decoder and
  decode-result when error data must never retain input values.
  Pass {:transformer t} to decode Malli leaves before built-in coercion."
  ([schema value] (validate schema value {}))
  ([schema value opts]
   (let [opts (or opts {})
         {:keys [decode form]} (compile-node schema (assoc opts ::detailed? true))
         _ (m/schema form)
         result (decode value [])]
     (if (:issues result)
       (let [humanized (-> result
                           (update :value normalize-humanize-value)
                           (update :errors sort-errors)
                           me/humanize)]
         (throw (ex-info "Validation failed" {:errors humanized
                                              :value value
                                              :schema schema})))
       (:value result)))))
(m/=> validate [:function
                [:=> [:cat Model :any] :map]
                [:=> [:cat Model :any [:maybe :map]] :map]])

(defn compile-decoder
  "Compile a Clantic schema once for reuse with decode-result and output-schema.
  Returns an opaque CompiledDecoder value.
  Pass {:transformer t} to decode Malli leaves before built-in coercion.
  Schema compilation errors are raised here."
  ([schema] (compile-decoder schema {}))
  ([schema opts]
   (let [opts (or opts {})
         {:keys [decode form]} (compile-node schema (dissoc opts ::detailed?))]
     (CompiledDecoder. decode (m/form (m/schema form))))))
(m/=> compile-decoder [:function
                       [:=> [:cat :any] Decoder]
                       [:=> [:cat :any [:maybe :map]] Decoder]])

(defn decode-result
  "Coerce and validate input using a compiled decoder. Returns {:ok value} or
  {:error [{:path [...] :code keyword} ...]} without retaining input values.
  Issue indices for :map-of and :set follow input iteration order."
  [^CompiledDecoder decoder value]
  (let [{:keys [issues value]} ((.-decode decoder) value [])]
    (if (seq issues)
      {:error (into [] (distinct) issues)}
      {:ok value})))
(m/=> decode-result [:=> [:cat Decoder :any] DecodeResult])

(defn output-schema
  "Return the Malli form for successful decoded values. Clantic maps are closed
  and defaulted map entries are required. Custom validators contribute their
  underlying shape and are checked during decoding."
  [^CompiledDecoder decoder]
  (.-form decoder))
(m/=> output-schema [:=> [:cat Decoder] :any])
