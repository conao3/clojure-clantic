(ns conao3.clantic
  (:require
   [clojure.string :as str]
   [malli.core :as m]
   [malli.error :as me]
   [malli.json-schema :as json]))

#?(:clj (set! *warn-on-reflection* true))

;; Schema parsing: every entry point reads a Clantic schema through parse-schema,
;; and Malli forms and decoders are both derived from the resulting node tree.

(def ^:private reserved-vector-tags
  #{:optional :nullable :default :dispatch :or :enum :vector :set :map-of :validate :map :tuple :re :and :fn})

(def ^:private constrainable-types
  #{:string :int :double :boolean :keyword :symbol :uuid})

#?(:cljs
   (defn- iso-date? [s]
     (and (string? s)
          (boolean (re-matches #"[0-9]{4}-[0-9]{2}-[0-9]{2}" s))
          (let [date (js/Date. s)]
            (and (js/Number.isFinite (.getTime date))
                 (= s (subs (.toISOString date) 0 10)))))))
#?(:cljs (m/=> iso-date? [:=> [:cat :any] :boolean]))

#?(:cljs
   (defn- iso-time? [s]
     (and (string? s)
          (boolean (re-matches #"(?:[01][0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9](?:\.[0-9]{1,9})?)?" s)))))
#?(:cljs (m/=> iso-time? [:=> [:cat :any] :boolean]))

#?(:cljs
   (defn- iso-date-time? [s offset?]
     (boolean
      (when (string? s)
        (when-let [[_ date time zone] (re-matches #"(.+)T([^Z+-]+)(Z|[+-](?:(?:0[0-9]|1[0-7]):[0-5][0-9]|18:00))?" s)]
          (and (iso-date? date) (iso-time? time) (= offset? (some? zone))))))))
#?(:cljs (m/=> iso-date-time? [:=> [:cat :any :boolean] :boolean]))

(def ^:private temporal-forms
  {:local-date [:fn {:error/message "should be a LocalDate"
                     :json-schema {:type "string" :format "date"}}
                #?(:clj #(instance? java.time.LocalDate %) :cljs iso-date?)]
   :local-time [:fn {:error/message "should be a LocalTime"
                     :json-schema {:type "string" :format "time"}}
                #?(:clj #(instance? java.time.LocalTime %) :cljs iso-time?)]
   :local-date-time [:fn {:error/message "should be a LocalDateTime"
                          :json-schema {:type "string" :format "date-time"}}
                     #?(:clj #(instance? java.time.LocalDateTime %) :cljs #(iso-date-time? % false))]
   :offset-date-time [:fn {:error/message "should be an OffsetDateTime"
                           :json-schema {:type "string" :format "date-time"}}
                      #?(:clj #(instance? java.time.OffsetDateTime %) :cljs #(iso-date-time? % true))]})

(def ^:private property-namespaces
  #{"error" "gen" "json-schema" "swagger" "openapi" "decode" "encode"})

(defn- union-properties? [x]
  ;; Clantic map schemas are also legal union branches, so only maps made
  ;; entirely of Malli property keys count as a property map.
  (and (map? x)
       (boolean (seq x))
       (every? #(and (qualified-keyword? %) (contains? property-namespaces (namespace %))) (keys x))))
(m/=> union-properties? [:=> [:cat :any] :boolean])

(defn- split-properties [[tag & args :as form]]
  (let [props? (case tag
                 (:vector :set) (= 3 (count form))
                 :map-of (= 4 (count form))
                 :enum (map? (first args))
                 :or (union-properties? (first args)))]
    (if props?
      [(first args) (vec (rest args))]
      [nil (vec args)])))
(m/=> split-properties [:=> [:cat [:vector :any]] [:tuple [:maybe :map] [:vector :any]]])

(defn- validate-reserved-form! [v]
  (when (and (vector? v) (seq v))
    (let [tag (first v)
          n (count v)
          invalid? (case tag
                     (:optional :nullable) (not= n 2)
                     :default (not= n 3)
                     :validate (not (contains? #{3 4} n))
                     (:or :enum) (or (< n 2) (empty? (second (split-properties v))))
                     (:vector :set) (not (or (= n 2) (and (= n 3) (map? (second v)))))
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

(defn- thunk? [x]
  (and (fn? x) (not (contains? malli-predicate-schemas x))))
(m/=> thunk? [:=> [:cat :any] :boolean])

(defn- expand-thunk [thunk {:keys [expansions]}]
  (if-let [entry (find @expansions thunk)]
    (val entry)
    (let [schema (try
                   (thunk)
                   (catch #?(:clj clojure.lang.ArityException :cljs :default) e
                     (throw (ex-info "Schema function must be a 0-arity thunk or registered Malli predicate; wrap custom predicates in [:fn pred] or [:validate schema pred]"
                                     {:schema thunk}
                                     e))))]
      (vswap! expansions assoc thunk schema)
      schema)))
(m/=> expand-thunk [:=> [:cat fn? :map] :any])

(defn- circular-schema! [schema]
  (throw (ex-info "Circular schema thunk detected" {:schema schema})))
(m/=> circular-schema! [:=> [:cat :any] :nil])

(defn- misplaced-default! [schema]
  (throw (ex-info ":default is only supported as a map field schema" {:schema schema})))
(m/=> misplaced-default! [:=> [:cat :any] :nil])

(defn- resolve-thunks [schema ctx]
  (loop [schema schema
         seen #{}]
    (cond
      (not (thunk? schema)) schema
      (contains? seen schema) (circular-schema! schema)
      (>= (count seen) max-schema-depth)
      (throw (ex-info "Maximum schema nesting depth exceeded" {:schema schema :max-depth max-schema-depth}))
      :else (recur (expand-thunk schema ctx) (conj seen schema)))))
(m/=> resolve-thunks [:=> [:cat :any :map] :any])

(defn- field-presence [schema ctx]
  ;; Only thunks and validators may stand between a field and its presence marker.
  (loop [schema schema
         seen #{}]
    (cond
      (contains? seen schema) (circular-schema! schema)
      (>= (count seen) max-schema-depth)
      (throw (ex-info "Maximum schema nesting depth exceeded" {:schema schema :max-depth max-schema-depth}))
      (thunk? schema) (recur (expand-thunk schema ctx) (conj seen schema))
      :else
      (do
        (validate-reserved-form! schema)
        (case (when (vector? schema) (first schema))
          :validate (recur (second schema) seen)
          :optional {:presence :optional}
          :default {:presence :default :default (nth schema 2)}
          {:presence :required})))))
(m/=> field-presence [:=> [:cat :any :map] :map])

(declare parse-node)

(defn- parse-child [schema ctx]
  ;; Input values shrink on entering a container, so every thunk that is open at
  ;; this point may be referenced recursively from inside it.
  (parse-node schema (assoc ctx :guarded (set (keys (:active ctx)))) false))
(m/=> parse-child [:=> [:cat :any :map] :map])

(defn- parse-field [[key schema] ctx]
  (merge (field-presence schema ctx)
         {:key key
          :child (parse-node schema (assoc ctx :guarded (set (keys (:active ctx)))) true)}))
(m/=> parse-field [:=> [:cat [:tuple :any :any] :map] :map])

(defn- parse-enum [schema]
  (let [[props members] (split-properties schema)
        ;; A property map marks the members as literal: [:enum {} [1 2]].
        members (if (and (nil? props) (= 1 (count members)) (sequential? (first members)))
                  (vec (first members))
                  members)]
    {:op :leaf
     :form (into (if props [:enum props] [:enum]) members)
     :target :enum
     :names (into {} (comp (filter keyword?) (map (juxt #(subs (str %) 1) identity))) members)
     :members (set members)}))
(m/=> parse-enum [:=> [:cat [:vector :any]] :map])

(defn- json-name [tag]
  (if (keyword? tag) (subs (str tag) 1) (str tag)))
(m/=> json-name [:=> [:cat :any] :string])

(defn- parse-dispatch [[_ key branches :as schema] ctx]
  (when-not (and (= 3 (count schema)) (keyword? key)
                 (map? branches) (seq branches)
                 (every? #(or (keyword? %) (string? %)) (keys branches))
                 (apply distinct? (map json-name (keys branches))))
    (throw (ex-info "Invalid :dispatch schema form" {:schema schema})))
  {:op :dispatch
   :key key
   :branches
   (into {}
         (map (fn [[tag branch]]
                (let [node (parse-node branch ctx false)]
                  (when-not (and (= :map (:op node))
                                 (not-any? #(= key (:key %)) (:fields node)))
                    (throw (ex-info "Dispatch branch must be a map without the discriminator field"
                                    {:key key :tag tag :schema branch})))
                  [tag (update node :fields conj
                               {:key key :presence :required :child (parse-enum [:enum tag])})])))
         branches)})
(m/=> parse-dispatch [:=> [:cat [:vector :any] :map] :map])

(defn- parse-vector [[tag :as schema] ctx field?]
  (let [constrained (when (and (= 2 (count schema)) (map? (second schema)))
                      (let [type (resolve-thunks tag ctx)]
                        (when (contains? constrainable-types type) type)))]
    (cond
      constrained {:op :leaf :form [constrained (second schema)] :target constrained}

      (= :validate tag)
      (let [[_ inner pred error-message] schema]
        (validate-validator-args! schema)
        {:op :validate :child (parse-node inner ctx field?) :pred pred :message error-message})

      (= :default tag)
      (if field? (parse-node (second schema) ctx false) (misplaced-default! schema))

      (contains? #{:optional :nullable} tag)
      {:op :maybe :child (parse-node (second schema) ctx false)}

      (= :dispatch tag) (parse-dispatch schema ctx)

      (= :or tag)
      (let [[props branches] (split-properties schema)]
        {:op :or :props props :children (mapv #(parse-node % ctx false) branches)})

      (= :enum tag) (parse-enum schema)

      (contains? #{:vector :set :map-of} tag)
      (let [[props children] (split-properties schema)]
        {:op tag :props props :children (mapv #(parse-child % ctx) children)})

      (and (= 1 (count schema)) (not (contains? reserved-vector-tags tag)))
      {:op :vector :props nil :children [(parse-child tag ctx)]}

      :else {:op :leaf :form schema})))
(m/=> parse-vector [:=> [:cat [:vector :any] :map :boolean] :map])

(defn- parse-thunk [thunk ctx field?]
  (if-let [id (get-in ctx [:active thunk])]
    (do
      (when-not (contains? (:guarded ctx) thunk)
        (circular-schema! thunk))
      (when (and (not field?) (= :default (:presence (field-presence thunk ctx))))
        (misplaced-default! thunk))
      (when-not @id
        (vreset! id (keyword "conao3.clantic" (str "ref-" (vswap! (:ref-count ctx) inc)))))
      {:op :ref :id @id})
    (let [id (volatile! nil)
          child (parse-node (expand-thunk thunk ctx) (assoc-in ctx [:active thunk] id) field?)]
      (if @id
        {:op :rec :id @id :child child}
        child))))
(m/=> parse-thunk [:=> [:cat fn? :map :boolean] :map])

(defn- parse-node [schema {:keys [depth] :as ctx} field?]
  (when (>= depth max-schema-depth)
    (throw (ex-info "Maximum schema nesting depth exceeded" {:schema schema :max-depth max-schema-depth})))
  (validate-reserved-form! schema)
  (let [ctx (update ctx :depth inc)]
    (cond
      (thunk? schema) (parse-thunk schema ctx field?)
      (nil? schema) {:op :leaf :form :nil :target :nil}
      (map? schema) {:op :map :fields (mapv #(parse-field % ctx) schema)}
      (and (vector? schema) (seq schema)) (parse-vector schema ctx field?)
      (contains? temporal-forms schema) {:op :leaf :form (temporal-forms schema) :target schema}
      (keyword? schema) {:op :leaf :form schema :target schema}
      :else {:op :leaf :form schema})))
(m/=> parse-node [:=> [:cat :any :map :boolean] :map])

(defn- parse-schema [schema]
  (parse-node schema
              {:depth 0
               :active {}
               :guarded #{}
               :expansions (volatile! {})
               :ref-count (volatile! 0)}
              false))
(m/=> parse-schema [:=> [:cat :any] :map])

;; Malli conversion

(defn- emit-malli [node {:keys [mode closed] :as opts}]
  (let [emit #(emit-malli % opts)
        with-props (fn [{:keys [op props children]}]
                     (into (if props [op props] [op]) (map emit) children))]
    (case (:op node)
      :leaf (:form node)
      :map (into (if closed [:map {:closed true}] [:map])
                 (map (fn [{:keys [key presence child]}]
                        (if (or (= :optional presence)
                                (and (= :default presence) (= :input mode)))
                          [key {:optional true} (emit child)]
                          [key (emit child)])))
                 (:fields node))
      :dispatch (into [:multi {:dispatch (:key node)}]
                      (map (fn [[tag branch]] [tag (emit branch)]))
                      (:branches node))
      (:or :vector :set :map-of) (with-props node)
      :maybe (if (:json? opts)
               [:or (emit (:child node)) :nil]
               [:maybe (emit (:child node))])
      :validate (if (or (:json? opts) (= :output mode))
                  (emit (:child node))
                  [:and
                   (emit (:child node))
                   (if-let [message (:message node)]
                     [:fn {:error/message message} (:pred node)]
                     [:fn (:pred node)])])
      :rec [:schema {:registry {(:id node) (emit (:child node))}} [:ref (:id node)]]
      :ref [:ref (:id node)])))
(m/=> emit-malli [:=> [:cat :map :map] :any])

(defn- model-form [schema opts json?]
  (let [mode (:mode opts :input)]
    (when-not (contains? #{:input :output} mode)
      (throw (ex-info "Invalid :mode option" {:mode mode :allowed #{:input :output}})))
    (emit-malli (parse-schema schema)
                {:mode mode :json? json?
                 :closed (boolean (:closed opts (= :output mode)))})))
(m/=> model-form [:=> [:cat :any [:maybe :map] :boolean] :any])

(defn ->malli
  "Convert a Clantic schema into a standard Malli schema.
  {:mode :input} (default) describes the accepted input keys: defaulted map
  fields are {:optional true}, maps are open, and validators become :fn schemas.
  {:mode :output} describes successful decoded values, exactly like
  output-schema: defaulted fields are required, maps are closed, and validators
  contribute their underlying shape.
  :closed overrides whether map schemas are closed in either mode.
  Recursive schemas are emitted as a local registry with :ref schemas."
  ([schema]
   (->malli schema {}))
  ([schema opts]
   (model-form schema opts false)))
(m/=> ->malli [:function
               [:=> [:cat :any] :any]
               [:=> [:cat :any [:maybe :map]] :any]])

;; JSON Schema export

(defn- json-value [x]
  (cond
    (or (keyword? x) (symbol? x) (uuid? x)) (json-name x)
    (map? x) (reduce-kv (fn [result k v]
                          (let [key (json-name k)]
                            (when (contains? result key)
                              (throw (ex-info "Duplicate JSON property name" {:key key})))
                            (assoc result key (json-value v))))
                        {} x)
    (coll? x) (mapv json-value x)
    (instance? #?(:clj java.util.regex.Pattern :cljs js/RegExp) x)
    #?(:clj (str x) :cljs (.-source x))
    :else x))
(m/=> json-value [:=> [:cat :any] :any])

(defn ->json-schema
  "Return a Draft 2020-12 JSON Schema map with string keys. Accepts the same
  :mode and :closed options as ->malli. Predicates contribute their base shape."
  ([schema] (->json-schema schema {}))
  ([schema opts]
   (let [form (model-form schema opts true)
         result (json/transform form {::json/definitions-path "#/$defs/"})]
     (json-value
      (cond-> (assoc result :$schema "https://json-schema.org/draft/2020-12/schema")
        (:definitions result) (-> (assoc :$defs (:definitions result)) (dissoc :definitions)))))))
(m/=> ->json-schema [:function
                     [:=> [:cat :any] :map]
                     [:=> [:cat :any [:maybe :map]] :map]])

;; String coercion

(def ^:private uuid-pattern
  #"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

(defn- unicode-pattern [source]
  #?(:clj (re-pattern source)
     :cljs (js/RegExp. source "u")))
(m/=> unicode-pattern [:=> [:cat :string] :any])

(def ^:private identifier-segment-pattern
  (unicode-pattern "[\\p{L}*!_?$%&=<>+\\-.][\\p{L}\\p{M}\\p{N}*!_?$%&=<>+\\-.#':]*"))

(def ^:private numeric-keyword-pattern
  (unicode-pattern "[0-9][\\p{L}\\p{M}\\p{N}*!_?$%&=<>+\\-.#':]*"))

(def ^:private signed-number-pattern
  (unicode-pattern "^[+\\-.]\\p{Nd}"))

(defn- identifier-segment? [s]
  (and (some? (re-matches identifier-segment-pattern s))
       (not (re-find signed-number-pattern s))
       (not (str/includes? s "::"))
       (not (str/ends-with? s ":"))))
(m/=> identifier-segment? [:=> [:cat :string] :boolean])

(defn- identifier? [s]
  (let [index (str/index-of s "/")]
    (if index
      (and (identifier-segment? (subs s 0 index))
           (identifier-segment? (subs s (inc index))))
      (identifier-segment? s))))
(m/=> identifier? [:=> [:cat :string] :boolean])

(defn- string->keyword [s]
  (if (or (identifier? s)
          (and (re-matches numeric-keyword-pattern s)
               (not (str/includes? s "::"))
               (not (str/ends-with? s ":"))))
    (keyword s)
    s))
(m/=> string->keyword [:=> [:cat :string] :any])

(defn- string->symbol [s]
  (if (or (= "/" s)
          (and (identifier? s) (not (contains? #{"nil" "true" "false"} s))))
    (symbol s)
    s))
(m/=> string->symbol [:=> [:cat :string] :any])

(defn- non-finite? [v]
  (and (double? v) (or (NaN? v) (infinite? v))))
(m/=> non-finite? [:=> [:cat :any] :boolean])

(defn- string->double [s allow-non-finite?]
  (or (when allow-non-finite?
        (get {"NaN" ##NaN "Infinity" ##Inf "-Infinity" ##-Inf} s))
      (when (re-matches #"[+-]?[0-9]+(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?" s)
        (let [n (parse-double s)]
          (when-not (non-finite? n) n)))
      s))
(m/=> string->double [:=> [:cat :string :boolean] :any])

(defn- coerce-string [target s {:keys [allow-non-finite?]}]
  (try
    (case target
      :int (if (re-matches #"[+-]?[0-9]+" s) (or (parse-long s) s) s)
      :double (string->double s allow-non-finite?)
      :boolean (case s "true" true "false" false s)
      :keyword (string->keyword s)
      :symbol (string->symbol s)
      :uuid (if (re-matches uuid-pattern s) (parse-uuid s) s)
      #?@(:clj [:local-date (java.time.LocalDate/parse ^CharSequence s)
                :local-time (java.time.LocalTime/parse ^CharSequence s)
                :local-date-time (java.time.LocalDateTime/parse ^CharSequence s)
                :offset-date-time (java.time.OffsetDateTime/parse ^CharSequence s)])
      s)
    (catch #?(:clj java.time.format.DateTimeParseException :cljs :default) _ s)))
(m/=> coerce-string [:=> [:cat :keyword :string :map] :any])

(defn- coerce-leaf [{:keys [target names members]} v env]
  (cond
    (= :enum target) (if (and (string? v) (not (contains? members v))) (get names v v) v)
    (and (string? v) target) (coerce-string target v env)
    (and (= :double target) (int? v)) (double v)
    :else v))
(m/=> coerce-leaf [:=> [:cat :map :any :map] :any])

;; Opaque runtime decoder representation returned by compile-decoder.
(deftype CompiledDecoder [decode form])

(def ^:private Decoder [:fn #(instance? CompiledDecoder %)])
(def ^:private Issue [:map {:closed true} [:path [:vector :any]] [:code :keyword]])
(def ^:private DecodeResult
  [:or [:map {:closed true} [:ok :any]]
   [:map {:closed true} [:error [:vector {:min 1} Issue]]]])

;; Only the throwing API collects Malli errors, which may contain input values.
;; The compiled decoder API exposes only declared paths, indices and issue codes.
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
                  [(if (= ::collision (:type error)) 1 0)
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

(def ^:private failure-messages
  {:unknown-discriminator "unknown discriminator value"
   :key-collision "multiple input keys resolve to the same key"
   :value-collision "multiple input items resolve to the same value"
   :too-many-items "should have fewer items"
   :max-depth-exceeded "exceeds the maximum nesting depth"
   :decoder-exception "decoder raised an exception"})

(defn- structural-failure
  ([value path code env]
   (structural-failure value path code env nil))
  ([value path code env props]
   (if (:detailed? env)
     (let [message (get failure-messages code)
           props (if message {:error/message message} (or props {}))
           type (case code
                  :invalid-value ::m/invalid-type
                  :missing-key ::m/missing-key
                  (:key-collision :value-collision) ::collision
                  nil)]
       (failure value path code
                [{:in [] :path [] :value value :schema (m/schema [:any props]) :type type}]))
     (failure value path code))))
(m/=> structural-failure [:function
                          [:=> [:cat :any [:vector :any] :keyword :map] :map]
                          [:=> [:cat :any [:vector :any] :keyword :map [:maybe :map]] :map]])

(defn- prefix-errors [result k]
  (if (:errors result)
    (update result :errors (fn [errors] (mapv #(update % :in (fn [path] (into [k] path))) errors)))
    result))
(m/=> prefix-errors [:=> [:cat :map :any] :map])

(defn- merge-errors [result child]
  (cond-> result
    (:issues child) (update :issues (fnil into []) (:issues child))
    (:errors child) (update :errors (fnil into []) (:errors child))
    (and (:cause child) (not (:cause result))) (assoc :cause (:cause child))))
(m/=> merge-errors [:=> [:cat :map :map] :map])

(defn- collect-results [target results]
  (reduce (fn [result child]
            (merge-errors (update result :value conj (:value child)) child))
          {:value target}
          results))
(m/=> collect-results [:=> [:cat coll? [:sequential :map]] :map])

(declare compile-node)

(def ^:private max-input-depth 256)

(defn- accepts-container? [type value {:keys [lax?]}]
  (case type
    :map #?(:clj (if lax? (instance? java.util.Map value) (map? value))
            :cljs (map? value))
    :vector (or (sequential? value)
                #?(:clj (and lax? (instance? java.util.List value)) :cljs false))
    :set (or (set? value)
             (and lax? (or (sequential? value)
                           #?(:clj (or (instance? java.util.Set value)
                                       (instance? java.util.List value))
                              :cljs false))))))
(m/=> accepts-container? [:=> [:cat :keyword :any :map] :boolean])

(defn- compile-container [type {:keys [op props children]} env decode-items]
  ;; Shared guards around the item loop of vectors, sets and typed maps.
  (let [{:keys [detailed? max-items]} env
        schema (when props (m/schema (into [op props] (repeat (count children) :any))))
        explain (when (and schema detailed?) (m/explainer schema))
        valid? (when (and schema (not detailed?)) (m/validator schema))]
    (fn [value path]
      (cond
        (not (accepts-container? type value env))
        (structural-failure value path :invalid-value env props)

        (and max-items (> (bounded-count (#?(:clj inc' :cljs inc) max-items) value) max-items))
        ;; The rejected input may be unbounded, so it never reaches the error data.
        (structural-failure nil path :too-many-items env)

        :else
        (let [{decoded :value :as result} (decode-items value path)]
          (cond
            (or (nil? schema) (:issues result)) result
            detailed? (if-let [explanation (explain decoded)]
                        (failure decoded path :invalid-value (:errors explanation))
                        result)
            (valid? decoded) result
            :else (failure decoded path :invalid-value)))))))
(m/=> compile-container [:=> [:cat :keyword :map :map ifn?] ifn?])

(defn- compile-sequence-node [{:keys [op children] :as node} env]
  (let [decode (compile-node (first children) env)
        set-target? (= :set op)
        detect-collisions? (and set-target? (= :error (:set-collision env)))]
    (compile-container
     op node env
     (fn [value path]
       (let [results (map-indexed
                      (fn [index item]
                        (let [result (decode item (conj path index))]
                          (prefix-errors result (if set-target? (:value result) index))))
                      value)]
         (if detect-collisions?
           (->
            (reduce (fn [result [index child]]
                      (let [item (:value child)]
                        (cond
                          (:issues child) (merge-errors (update result :value conj item) child)
                          (contains? (:seen result) item)
                          (merge-errors result (structural-failure value (conj path index) :value-collision env))
                          :else (-> result (update :value conj item) (update :seen conj item)))))
                    {:value #{} :seen #{}}
                    (map-indexed vector results))
            (dissoc :seen))
           (collect-results (if set-target? #{} []) results)))))))
(m/=> compile-sequence-node [:=> [:cat :map :map] ifn?])

(defn- compile-map-of-node [{:keys [children] :as node} env]
  (let [[decode-key decode-value] (mapv #(compile-node % env) children)]
    (compile-container
     :map node env
     (fn [value path]
       (->
        (reduce (fn [result [index [key item]]]
                  (let [entry-path (conj path index)
                        key-path (conj entry-path :key)
                        key-result (decode-key key key-path)
                        key-failed? (boolean (seq (:issues key-result)))
                        decoded-key (:value key-result)
                        error-key (if key-failed? key decoded-key)
                        key-result (if (:detailed? env) (collapse-key-errors key-result error-key) key-result)
                        item-result (decode-value item (conj entry-path :value))
                        collision? (and (not key-failed?) (contains? (:seen result) decoded-key))]
                    (cond-> (-> result
                                (merge-errors (prefix-errors key-result error-key))
                                (merge-errors (prefix-errors item-result error-key)))
                      collision? (merge-errors (structural-failure value key-path :key-collision env))
                      (not collision?) (update :value
                                               (fn [m]
                                                 (if (contains? m error-key)
                                                   (update m error-key merge-failure-values (:value item-result))
                                                   (assoc m error-key (:value item-result)))))
                      (not key-failed?) (update :seen conj decoded-key))))
                {:value {} :seen #{}}
                (map-indexed vector value))
        (dissoc :seen))))))
(m/=> compile-map-of-node [:=> [:cat :map :map] ifn?])

(defn- compile-default [{:keys [key child default]} decode env]
  ;; Defaults are decoded once, after the whole schema is compiled, because a
  ;; default may reach recursive references. They use declared keys, not :key-fn.
  (let [decode (if (:key-fn env)
                 (compile-node child (assoc env :key-fn nil :cells (volatile! {})))
                 decode)
        state (volatile! nil)
        resolve-default
        (fn []
          (when (= ::running @state)
            (throw (ex-info "Circular :default value" {:key key :default default})))
          (when-not @state
            (vreset! state ::running)
            (let [{:keys [value issues cause]} (decode default [])]
              (when (seq issues)
                (throw (ex-info "Invalid :default value"
                                {:key key :default default :issues (into [] (distinct) issues)}
                                cause)))
              (vreset! state {:value value})))
          @state)]
    (vswap! (:defaults env) conj resolve-default)
    resolve-default))
(m/=> compile-default [:=> [:cat :map ifn? :map] ifn?])

(defn- compile-map-node [{:keys [fields]} env]
  (let [key-fn (or (:key-fn env) identity)
        fields (mapv (fn [{:keys [key presence child] :as field}]
                       (let [decode (compile-node child env)]
                         {:key key
                          :input-key (key-fn key)
                          :presence presence
                          :decode decode
                          :default (when (= :default presence) (compile-default field decode env))}))
                     fields)]
    (when-not (or (empty? fields) (apply distinct? (map :input-key fields)))
      (throw (ex-info ":key-fn maps several fields to the same input key"
                      {:input-keys (mapv (juxt :key :input-key) fields)})))
    (fn [value path]
      (if (accepts-container? :map value env)
        (collect-results
         {}
         (keep (fn [{:keys [key input-key presence default decode]}]
                 (let [field-path (conj path key)
                       result (cond
                                (contains? value input-key) (decode (get value input-key) field-path)
                                (= :default presence) (default)
                                (= :optional presence) nil
                                :else (structural-failure nil field-path :missing-key env))]
                   (when result
                     (-> result (update :value #(vector key %)) (prefix-errors key)))))
               fields))
        (structural-failure value path :invalid-value env)))))
(m/=> compile-map-node [:=> [:cat :map :map] ifn?])

(defn- compile-dispatch-node [{:keys [key branches]} env]
  (let [input-key ((or (:key-fn env) identity) key)
        table (reduce-kv (fn [table tag branch]
                           (let [decode (compile-node branch env)]
                             (cond-> (assoc table tag decode)
                               (:lax? env) (assoc (json-name tag) decode))))
                         {} branches)]
    (fn [value path]
      (if-not (accepts-container? :map value env)
        (structural-failure value path :invalid-value env)
        (if-let [decode (get table (get value input-key))]
          (decode value path)
          (let [code (if (contains? value input-key) :unknown-discriminator :missing-key)]
            (-> (structural-failure (get value input-key) (conj path key) code env)
                (assoc :value value)
                (prefix-errors key))))))))
(m/=> compile-dispatch-node [:=> [:cat :map :map] ifn?])

(defn- compile-union-node [{:keys [props children]} env]
  (let [branches (mapv #(compile-node % env) children)
        message-schema (when (and (:detailed? env) (or (:error/message props) (:error/fn props)))
                         (m/schema [:any props]))]
    (fn [value path]
      (loop [[decode & remaining] branches
             failed nil]
        (let [result (decode value path)]
          (if (:issues result)
            (let [failed (if failed
                           (cond-> (merge-errors failed result)
                             (:detailed? env) (update :value merge-failure-values (:value result)))
                           result)]
              (cond
                (seq remaining) (recur remaining failed)
                message-schema (assoc failed :errors [{:in [] :path [] :value value :schema message-schema}])
                :else failed))
            result))))))
(m/=> compile-union-node [:=> [:cat :map :map] ifn?])

(defn- compile-validator-node [{:keys [child pred message]} {:keys [detailed?] :as env}]
  (let [predicate-schema (when detailed?
                           (m/schema (if message [:fn {:error/message message} pred] [:fn pred])))
        decode (compile-node child env)]
    (fn [value path]
      (let [result (decode value path)
            decoded (:value result)]
        (cond
          (:issues result) result
          (pred decoded) result
          detailed? (failure decoded path :predicate-failed
                             [{:in [] :path [] :value decoded :schema predicate-schema}])
          :else (failure decoded path :predicate-failed))))))
(m/=> compile-validator-node [:=> [:cat :map :map] ifn?])

(defn- compile-leaf-node [{:keys [form target] :as node} {:keys [detailed? lax? allow-non-finite? transformer] :as env}]
  (let [schema (m/schema form)
        explain (when detailed? (m/explainer schema))
        valid? (when-not detailed? (m/validator schema))
        transform (when transformer (m/decoder schema transformer))
        finite-only? (and (= :double target) (not allow-non-finite?))
        finite-schema (when finite-only? (m/schema [:any {:error/message "should be a finite double"}]))]
    (fn [value path]
      (let [transformed (if transform (transform value) value)
            coerced (if lax? (coerce-leaf node transformed env) transformed)]
        (cond
          (and finite-only? (non-finite? coerced))
          (if detailed?
            (failure coerced path :invalid-value [{:in [] :path [] :value coerced :schema finite-schema}])
            (failure coerced path :invalid-value))

          detailed? (if-let [explanation (explain coerced)]
                      (failure coerced path :invalid-value (:errors explanation))
                      {:value coerced})
          (valid? coerced) {:value coerced}
          :else (failure coerced path :invalid-value))))))
(m/=> compile-leaf-node [:=> [:cat :map :map] ifn?])

(defn- compile-ref-node [{:keys [id]} {:keys [cells recursions] :as env}]
  (let [cell (or (get @cells id)
                 (let [cell (volatile! nil)]
                   (vswap! cells assoc id cell)
                   (vreset! cell (compile-node (get @recursions id) env))
                   cell))]
    (fn [value path]
      (if (> (count path) max-input-depth)
        (structural-failure nil path :max-depth-exceeded env)
        (@cell value path)))))
(m/=> compile-ref-node [:=> [:cat :map :map] ifn?])

(defn- compile-node [{:keys [op] :as node} env]
  (let [decode (case op
                 :leaf (compile-leaf-node node env)
                 :map (compile-map-node node env)
                 (:vector :set) (compile-sequence-node node env)
                 :map-of (compile-map-of-node node env)
                 :dispatch (compile-dispatch-node node env)
                 :or (compile-union-node node env)
                 :validate (compile-validator-node node env)
                 :maybe (let [decode (compile-node (:child node) env)]
                          (fn [value path]
                            (if (nil? value) {:value nil} (decode value path))))
                 :rec (do
                        (vswap! (:recursions env) assoc (:id node) (:child node))
                        (compile-ref-node node env))
                 :ref (compile-ref-node node env))]
    (fn [value path]
      (try
        (decode value path)
        #?(:clj (catch InterruptedException e
                  (.interrupt (Thread/currentThread))
                  (throw e)))
        #?(:clj (catch AssertionError e
                  (assoc (structural-failure value path :decoder-exception env) :cause e)))
        (catch #?(:clj Exception :cljs :default) e
          (assoc (structural-failure value path :decoder-exception env) :cause e))))))
(m/=> compile-node [:=> [:cat :map :map] ifn?])

(def ^:private option-checks
  {:coercion [#{:lax :strict} ":lax or :strict"]
   :set-collision [#{:dedupe :error} ":dedupe or :error"]
   :max-items [nat-int? "a non-negative integer"]
   :key-fn [ifn? "a function"]})

(defn- validate-options! [opts]
  (doseq [[option [valid? expected]] option-checks
          :let [value (get opts option)]]
    (when-not (or (nil? value) (valid? value))
      (throw (ex-info (str "Invalid " option " option: expected " expected) {option value})))))
(m/=> validate-options! [:=> [:cat [:maybe :map]] :nil])

(defn- compile-schema [schema opts detailed?]
  (validate-options! opts)
  (let [node (parse-schema schema)
        form (m/form (m/schema (emit-malli node {:mode :output :closed true})))
        defaults (volatile! [])
        decode (compile-node node
                             {:detailed? detailed?
                              :lax? (not= :strict (:coercion opts))
                              :allow-non-finite? (boolean (:allow-non-finite? opts))
                              :transformer (:transformer opts)
                              :key-fn (:key-fn opts)
                              :max-items (:max-items opts)
                              :set-collision (:set-collision opts)
                              :cells (volatile! {})
                              :recursions (volatile! {})
                              :defaults defaults})]
    (run! #(%) @defaults)
    {:decode decode :form form}))
(m/=> compile-schema [:=> [:cat :any [:maybe :map] :boolean] [:map [:decode ifn?] [:form :any]]])

(defn compile-validator
  "Compile a Clantic schema once into a function that behaves like validate:
  it returns the cleaned value or throws ExceptionInfo (\"Validation failed\")
  with humanized :errors in ex-data. Accepts the options of validate.
  Schema compilation errors, including invalid :default values, are raised here."
  ([schema] (compile-validator schema {}))
  ([schema opts]
   (let [{:keys [decode]} (compile-schema schema opts true)
         include-value? (:include-value? opts)]
     (fn [value]
       (let [result (decode value [])]
         (if (:issues result)
           (let [humanized (-> result
                               (update :value normalize-humanize-value)
                               (update :errors sort-errors)
                               me/humanize)]
             (throw (ex-info "Validation failed"
                             (cond-> {:errors humanized :schema schema}
                               include-value? (assoc :value value))
                             (:cause result))))
           (:value result)))))))
(m/=> compile-validator [:function
                         [:=> [:cat :any] ifn?]
                         [:=> [:cat :any [:maybe :map]] ifn?]])

(defn validate
  "Coerce value with any Clantic schema.
  Return the cleaned value or throw ExceptionInfo (\"Validation failed\") with
  humanized :errors and the :schema in ex-data. When a predicate, transformer or
  input operation raised, the first such exception is the ex-cause.
  Humanized :errors can contain input map keys, and a cause can contain input
  values; use compile-decoder and decode-result when error data must never
  retain input.
  Options:
  :transformer        Malli transformer applied to leaves before built-in coercion
  :coercion           :lax (default) or :strict, which disables built-in coercion
  :allow-non-finite?  accept NaN and infinities for :double
  :key-fn             function from a declared field key to its input key
  :max-items          largest accepted size of each vector, set and typed map
  :set-collision      :dedupe (default) or :error when set items become equal
  :include-value?     add the raw input to ex-data as :value (throwing API only)
  Use compile-validator to reuse a schema."
  ([schema value] (validate schema value {}))
  ([schema value opts] ((compile-validator schema opts) value)))
(m/=> validate [:function
                [:=> [:cat :any :any] :any]
                [:=> [:cat :any :any [:maybe :map]] :any]])

(defn compile-decoder
  "Compile a Clantic schema once for reuse with decode-result and output-schema.
  Returns an opaque CompiledDecoder value. Accepts the coercion options of
  validate.
  Schema compilation errors, including invalid :default values, are raised here."
  ([schema] (compile-decoder schema {}))
  ([schema opts]
   (let [{:keys [decode form]} (compile-schema schema opts false)]
     (CompiledDecoder. decode form))))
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
