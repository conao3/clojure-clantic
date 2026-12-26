(ns conao3.clantic.typing
  (:refer-clojure :exclude [str int double keyword symbol seq uuid])
  (:require
   [malli.core :as m]))

#?(:clj (set! *warn-on-reflection* true))

(defn str
  "Return a string schema, or a constrained [:string opts] schema when given a Malli property map."
  ([] :string)
  ([opts] [:string opts]))
(m/=> str [:function
           [:=> [:cat] :keyword]
           [:=> [:cat :map] [:tuple [:= :string] :map]]])

(defn int
  "Return an integer schema, or a constrained [:int opts] schema when given a Malli property map."
  ([] :int)
  ([opts] [:int opts]))
(m/=> int [:function
           [:=> [:cat] :keyword]
           [:=> [:cat :map] [:tuple [:= :int] :map]]])

(defn double
  "Return a double schema, or a constrained [:double opts] schema when given a Malli property map."
  ([] :double)
  ([opts] [:double opts]))
(m/=> double [:function
              [:=> [:cat] :keyword]
              [:=> [:cat :map] [:tuple [:= :double] :map]]])

(defn bool
  "Return a boolean schema, or a constrained [:boolean opts] schema when given a Malli property map."
  ([] :boolean)
  ([opts] [:boolean opts]))
(m/=> bool [:function
            [:=> [:cat] :keyword]
            [:=> [:cat :map] [:tuple [:= :boolean] :map]]])

(defn keyword
  "Return a keyword schema, or a constrained [:keyword opts] schema when given a Malli property map."
  ([] :keyword)
  ([opts] [:keyword opts]))
(m/=> keyword [:function
               [:=> [:cat] :keyword]
               [:=> [:cat :map] [:tuple [:= :keyword] :map]]])

(defn symbol
  "Return a symbol schema, or a constrained [:symbol opts] schema when given a Malli property map."
  ([] :symbol)
  ([opts] [:symbol opts]))
(m/=> symbol [:function
              [:=> [:cat] :keyword]
              [:=> [:cat :map] [:tuple [:= :symbol] :map]]])

(defn uuid
  "Return a UUID schema, or a constrained [:uuid opts] schema when given a Malli property map."
  ([] :uuid)
  ([opts] [:uuid opts]))
(m/=> uuid [:function
            [:=> [:cat] :keyword]
            [:=> [:cat :map] [:tuple [:= :uuid] :map]]])

(defn nil-type
  "Return a schema that accepts only nil."
  []
  :nil)
(m/=> nil-type [:=> [:cat] :keyword])

(defn any
  "Return a schema that accepts every value unchanged."
  []
  :any)
(m/=> any [:=> [:cat] :keyword])

(defn local-date
  "Return a java.time.LocalDate schema."
  []
  :local-date)
(m/=> local-date [:=> [:cat] :keyword])

(defn local-time
  "Return a java.time.LocalTime schema."
  []
  :local-time)
(m/=> local-time [:=> [:cat] :keyword])

(defn local-date-time
  "Return a java.time.LocalDateTime schema."
  []
  :local-date-time)
(m/=> local-date-time [:=> [:cat] :keyword])

(defn offset-date-time
  "Return a java.time.OffsetDateTime schema."
  []
  :offset-date-time)
(m/=> offset-date-time [:=> [:cat] :keyword])

(defn seq
  "Wrap schema-fn in a Clantic vector schema [schema-fn], or [:vector opts schema-fn]
  when given a Malli property map."
  ([schema-fn] [schema-fn])
  ([schema-fn opts] [:vector opts schema-fn]))
(m/=> seq [:function
           [:=> [:cat :any] [:vector :any]]
           [:=> [:cat :any :map] [:vector :any]]])

(defn optional
  "Mark a map field schema as optional and nilable [:optional schema-fn]."
  [schema-fn]
  [:optional schema-fn])
(m/=> optional [:=> [:cat :any] [:vector :any]])

(defn nullable
  "Accept nil in addition to schema-fn [:nullable schema-fn]. A nullable map field is still required."
  [schema-fn]
  [:nullable schema-fn])
(m/=> nullable [:=> [:cat :any] [:vector :any]])

(defn default
  "Attach a default value [:default schema-fn default-value] used when a map key is omitted."
  [schema-fn default-value]
  [:default schema-fn default-value])
(m/=> default [:=> [:cat :any :any] [:vector :any]])

(defn union
  "Build a union schema [:or schema-fn ...] from one or more branch schemas."
  [schema-fn & more]
  (into [:or schema-fn] more))
(m/=> union [:=> [:cat :any [:* :any]] [:vector :any]])

(defn dispatch
  "Select a map schema by tag. Each branch receives a required discriminator field."
  [key branches]
  [:dispatch key branches])
(m/=> dispatch [:=> [:cat :keyword :map] [:vector :any]])

(defn enum
  "Build an enum schema [:enum value ...] from one or more allowed values.
  Passing a single sequential collection expands its elements during schema conversion.
  A leading Malli property map keeps the values literal, as in (enum {} [1 2])."
  [value & more]
  (into [:enum value] more))
(m/=> enum [:=> [:cat :any [:* :any]] [:vector :any]])

(defn map-of
  "Build a typed map schema [:map-of key-schema value-schema], or
  [:map-of opts key-schema value-schema] when given a Malli property map."
  ([key-schema value-schema] [:map-of key-schema value-schema])
  ([key-schema value-schema opts] [:map-of opts key-schema value-schema]))
(m/=> map-of [:function
              [:=> [:cat :any :any] [:vector :any]]
              [:=> [:cat :any :any :map] [:vector :any]]])

(defn set-of
  "Build a typed set schema [:set schema], or [:set opts schema] when given a Malli property map."
  ([schema] [:set schema])
  ([schema opts] [:set opts schema]))
(m/=> set-of [:function
              [:=> [:cat :any] [:vector :any]]
              [:=> [:cat :any :map] [:vector :any]]])

(defn re
  "Build a regular-expression string schema [:re pattern] from a string or Pattern."
  [pattern]
  [:re pattern])
(m/=> re [:=> [:cat [:or :string [:fn #(instance? #?(:clj java.util.regex.Pattern :cljs js/RegExp) %)]]]
          [:tuple [:= :re] :any]])

(defn validate
  "Wrap schema with a custom predicate [:validate schema pred] and optional error-message."
  ([schema pred]
   [:validate schema pred])
  ([schema pred error-message]
   [:validate schema pred error-message]))
(m/=> validate [:function
                [:=> [:cat :any ifn?] [:vector :any]]
                [:=> [:cat :any ifn? :string] [:vector :any]]])
