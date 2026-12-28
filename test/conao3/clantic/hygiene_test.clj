(ns conao3.clantic.hygiene-test
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :as t]
   [conao3.clantic]
   [conao3.clantic.typing]
   [malli.dev :as malli.dev])
  (:import
   (clojure.lang
    LineNumberingPushbackReader)
   (java.io
    StringReader
    StringWriter)))

(set! *warn-on-reflection* true)

(t/deftest no-reflection-warnings-test
  (let [err-writer (StringWriter.)]
    (try
      (binding [*err* err-writer]
        (require 'conao3.clantic.typing :reload)
        (require 'conao3.clantic :reload))
      (finally
        (binding [*out* (StringWriter.)]
          (malli.dev/start!))))
    (let [err-output (str err-writer)]
      (t/is (not (str/includes? err-output "Reflection warning"))
            (str "Unexpected reflection warnings:\n" err-output))
      (t/is (= "" (str/trim err-output))
            (str "Unexpected stderr output during reload:\n" err-output)))))

(defn- parse-object-tag [items]
  (let [cls (first items)
        raw (str (last items))]
    (case cls
      java.time.LocalDate (java.time.LocalDate/parse raw)
      java.time.LocalTime (java.time.LocalTime/parse raw)
      java.time.LocalDateTime (java.time.LocalDateTime/parse raw)
      java.time.OffsetDateTime (java.time.OffsetDateTime/parse raw)
      items)))

(defn- extract-clojure-blocks [markdown]
  (->> (re-seq #"(?ms)^```clojure\r?\n(.*?)^```" markdown)
       (map second)
       (filter #(str/includes? % ";;=>"))))

(defn- parse-block-steps [block]
  (let [lines (vec (str/split-lines block))
        total (count lines)
        reader (LineNumberingPushbackReader. (StringReader. block))
        eof (Object.)]
    (loop [steps []]
      (let [form (read {:eof eof} reader)]
        (if (identical? eof form)
          steps
          (let [end-idx (.getLineNumber reader)
                ;; Look at immediately following comment lines starting at end-idx (0-based line after form)
                next-idx (loop [i end-idx]
                           (if (and (< i total) (str/blank? (nth lines i)))
                             (recur (inc i))
                             i))
                next-line (when (< next-idx total) (nth lines next-idx))]
            (cond
              (and next-line (str/starts-with? (str/triml next-line) ";;=>"))
              (let [first-part (str/replace-first (str/triml next-line) #"^;;=>\s?" "")
                    cont-lines (loop [i (inc next-idx)
                                      acc [first-part]]
                                 (if (< i total)
                                   (let [l (nth lines i)]
                                     (if (re-find #"^\s*;;\s{2,}\S" l)
                                       (recur (inc i) (conj acc (str/replace-first l #"^\s*;;\s+" "")))
                                       acc))
                                   acc))
                    expected-str (str/join "\n" cont-lines)
                    expected (edn/read-string {:readers {'object parse-object-tag}} expected-str)]
                (recur (conj steps {:kind :assert-eq :form form :expected expected})))

              (and next-line (str/starts-with? (str/triml next-line) ";; throws"))
              (recur (conj steps {:kind :assert-throws :form form}))

              :else
              (recur (conj steps {:kind :setup :form form})))))))))

(def ^:private documents
  ["README.md" "docs/reference.md" "docs/upgrading-to-0.4.md"])

(t/deftest document-code-examples-test
  (doseq [document documents]
    (t/is (.exists (io/file document)))
    (t/is (seq (extract-clojure-blocks (slurp document)))
          (str "Expected at least one ```clojure block with ;;=> in " document)))
  (let [blocks (mapcat (comp extract-clojure-blocks slurp) documents)
        checked (atom 0)]
    (doseq [block blocks]
      (let [ns-sym (gensym "conao3.clantic.readme-doc-test-")
            temp-ns (create-ns ns-sym)]
        (try
          (binding [*ns* temp-ns]
            (clojure.core/refer-clojure)
            (require '[conao3.clantic :as c]
                     '[conao3.clantic.typing :as ct])
            (doseq [{:keys [kind form expected]} (parse-block-steps block)]
              (case kind
                :setup (eval form)
                :assert-eq (do
                             (swap! checked inc)
                             (t/is (= expected (eval form))
                                   (str "Document example mismatch for form: " (pr-str form))))
                :assert-throws (do
                                 (swap! checked inc)
                                 (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Validation failed"
                                         (eval form))
                                       (str "Document throwing example did not throw Validation failed: "
                                            (pr-str form)))))))
          (finally
            (remove-ns ns-sym)))))
    (t/is (>= @checked 20)
          (str "Expected at least 20 verified document examples, got " @checked))))
