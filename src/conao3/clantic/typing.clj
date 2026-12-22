(ns conao3.clantic.typing
  (:refer-clojure :exclude [str int double keyword symbol seq])
  (:require
   [malli.core :as m]))

(defn str
  ([] :string)
  ([opts] [:string opts]))
(m/=> str [:function
           [:=> [:cat] :keyword]
           [:=> [:cat :map] [:tuple [:= :string] :map]]])

(defn int
  ([] :int)
  ([opts] [:int opts]))
(m/=> int [:function
           [:=> [:cat] :keyword]
           [:=> [:cat :map] [:tuple [:= :int] :map]]])

(defn double
  ([] :double)
  ([opts] [:double opts]))
(m/=> double [:function
              [:=> [:cat] :keyword]
              [:=> [:cat :map] [:tuple [:= :double] :map]]])

(defn bool [] :boolean)
(m/=> bool [:=> [:cat] :keyword])

(defn keyword [] :keyword)
(m/=> keyword [:=> [:cat] :keyword])

(defn symbol [] :symbol)
(m/=> symbol [:=> [:cat] :keyword])

(defn uuid [] :uuid)
(m/=> uuid [:=> [:cat] :keyword])

(defn local-date [] :local-date)
(m/=> local-date [:=> [:cat] :keyword])

(defn local-time [] :local-time)
(m/=> local-time [:=> [:cat] :keyword])

(defn local-date-time [] :local-date-time)
(m/=> local-date-time [:=> [:cat] :keyword])

(defn offset-date-time [] :offset-date-time)
(m/=> offset-date-time [:=> [:cat] :keyword])

(defn seq [schema-fn]
  [schema-fn])
(m/=> seq [:=> [:cat :any] [:vector :any]])

(defn optional [schema-fn]
  [:optional schema-fn])
(m/=> optional [:=> [:cat :any] [:vector :any]])

(defn default [schema-fn default-value]
  [:default schema-fn default-value])
(m/=> default [:=> [:cat :any :any] [:vector :any]])

(defn union [schema-fn & more]
  (into [:or schema-fn] more))
(m/=> union [:=> [:cat :any [:* :any]] [:vector :any]])

(defn enum [value & more]
  (into [:enum value] more))
(m/=> enum [:=> [:cat :any [:* :any]] [:vector :any]])

(defn map-of [key-schema value-schema]
  [:map-of key-schema value-schema])
(m/=> map-of [:=> [:cat :any :any] [:vector :any]])

(defn set-of [schema]
  [:set schema])
(m/=> set-of [:=> [:cat :any] [:vector :any]])

(defn re [pattern]
  [:re pattern])
(m/=> re [:=> [:cat [:or :string [:fn #(instance? java.util.regex.Pattern %)]]]
          [:tuple [:= :re] :any]])

(defn validate
  ([schema pred]
   [:validate schema pred])
  ([schema pred error-message]
   [:validate schema pred error-message]))
(m/=> validate [:function
                [:=> [:cat :any ifn?] [:vector :any]]
                [:=> [:cat :any ifn? :string] [:vector :any]]])
