(ns conao3.clantic.portable-test
  (:require
   [clojure.test :as t]
   [conao3.clantic :as c]
   [conao3.clantic.typing :as ct]
   [malli.core :as m]))

(def event
  (ct/dispatch :kind
               {:user/new {:id ct/int :active [:default :boolean true]}
                "delete" {:reason [:optional :string]}}))

(t/deftest dispatch-test
  (let [decoder (c/compile-decoder [event] {:key-fn name})
        result (c/decode-result decoder [{"kind" "user/new" "id" "42" "extra" true}
                                         {"kind" "delete"}])]
    (t/is (= {:ok [{:kind :user/new :id 42 :active true} {:kind "delete"}]} result))
    (t/is (m/validate (c/output-schema decoder) (:ok result)))
    (t/is (= {:error [{:path [0 :kind] :code :missing-key}
                      {:path [1 :kind] :code :unknown-discriminator}
                      {:path [2 :kind] :code :unknown-discriminator}
                      {:path [3 :id] :code :invalid-value}
                      {:path [4] :code :invalid-value}]}
             (c/decode-result decoder [{} {"kind" nil} {"kind" "other"}
                                       {"kind" "user/new" "id" "x"} 3]))))
  (t/is (= {:error [{:path [:kind] :code :unknown-discriminator}]}
           (c/decode-result (c/compile-decoder event {:coercion :strict}) {:kind "user/new"})))
  (t/is (= {:event {:kind ["unknown discriminator value"]}}
           (try (c/validate {:event event} {:event {:kind :other}})
                (catch #?(:clj Exception :cljs :default) e (:errors (ex-data e)))))))

(t/deftest branch-isolation-test
  (let [calls (atom [])
        branch (fn [tag] {:x [:validate :int (fn [_] (swap! calls conj tag) true)]})
        decoder (c/compile-decoder [:dispatch :type {:a (branch :a) :b (branch :b)}])]
    (t/is (= {:ok {:type :b :x 2}} (c/decode-result decoder {:type :b :x "2"})))
    (t/is (= [:b] @calls))))

(t/deftest malformed-dispatch-test
  (doseq [form [[:dispatch] [:dispatch :kind {}] [:dispatch nil {:a {}}]
                [:dispatch :kind {:a :int}] [:dispatch :kind {:a {:kind :int}}]
                [:dispatch :kind {:a {} "a" {}}]]]
    (t/is (thrown? #?(:clj Exception :cljs js/Error) (c/compile-decoder form)))))

(t/deftest export-test
  (t/is (thrown? #?(:clj Exception :cljs js/Error)
          (c/->json-schema {:id :int "id" :string})))
  (let [schema (c/->json-schema event)
        branches (get schema "oneOf")
        output (c/->json-schema event {:mode :output})]
    (t/is (= "https://json-schema.org/draft/2020-12/schema" (get schema "$schema")))
    (t/is (= #{"delete" "user/new"}
             (set (map #(get-in % ["properties" "kind" "enum" 0]) branches))))
    (t/is (every? #(some #{"kind"} (get % "required")) branches))
    (t/is (every? #(false? (get % "additionalProperties")) (get output "oneOf")))
    (t/is (not-any? #(some #{"active"} (get % "required")) branches))
    (t/is (some #(some #{"active"} (get % "required")) (get output "oneOf"))))
  (let [schema (c/->json-schema {:app/id :uuid :names [:set [:string {:min 2}]]
                                 :date :local-date :code (ct/re #"^abc")
                                 :count [:validate [:int {:min 1}] pos?]
                                 :extra [:nullable :any]})
        props (get schema "properties")]
    (t/is (= "uuid" (get-in props ["app/id" "format"])))
    (t/is (= "date" (get-in props ["date" "format"])))
    (t/is (= "^abc" (get-in props ["code" "pattern"])))
    (t/is (= 1 (get-in props ["count" "minimum"])))
    (t/is (= [{} {"type" "null"}] (get-in props ["extra" "anyOf"])))
    (t/is (= true (get-in props ["names" "uniqueItems"])))
    (t/is (= 2 (get-in props ["names" "items" "minLength"])))))

(defn tree []
  [:dispatch :type {:leaf {:n :int} :node {:children [tree]}}])

(t/deftest recursive-test
  (let [schema (c/->json-schema tree)
        ref (get schema "$ref")
        body (get-in schema ["$defs" (subs ref 8)])]
    (t/is (some #(= ref (get-in % ["properties" "children" "items" "$ref"])) (get body "oneOf")))
    (t/is (= {:type :node :children [{:type :leaf :n 3}]}
             (c/validate tree {:type "node" :children [{:type "leaf" :n "3"}]})))))

(t/deftest portable-coercion-test
  (t/is (= :café (c/validate ct/keyword "café")))
  (t/is (uuid? (c/validate ct/uuid "12345678-1234-1234-1234-123456789abc")))
  (t/is (= 1.25 (c/validate ct/double "1.25")))
  (doseq [[model good bad] [[:local-date "2024-02-29" "2023-02-29"]
                            [:local-time "12:30" "24:01"]
                            [:local-date-time "2024-02-29T12:30" "2024-02-29T12:30Z"]
                            [:offset-date-time "2024-02-29T12:30Z" "2024-02-29T12:30"]]]
    (let [decoder (c/compile-decoder model)]
      (t/is (= good (str (:ok (c/decode-result decoder good)))))
      (t/is (:error (c/decode-result decoder bad))))))

#?(:cljs
   (defmethod t/report [::t/default :end-run-tests] [result]
     (when-not (t/successful? result)
       (set! (.-exitCode js/process) 1))))

#?(:cljs
   (defn -main []
     (t/run-tests 'conao3.clantic.portable-test)))

#?(:cljs (set! *main-cli-fn* -main))
