(ns build
  (:require
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.tools.build.api :as b]
   [deps-deploy.deps-deploy :as dd]))

(def project (get-in (edn/read-string (slurp "deps.edn")) [:aliases :build :build/project]))

(def lib (:lib project))
(def version (:version project))
(def url (:url project))

(def src-dirs ["src"])
(def class-dir "target/classes")
(def jar-file (format "target/%s-%s.jar" (name lib) version))

(def basis (delay (b/create-basis {:project "deps.edn"})))

(defn clean
  [_]
  (b/delete {:path "target"}))

(defn jar
  [_]
  (clean nil)
  (b/write-pom {:class-dir class-dir
                :lib lib
                :version version
                :basis @basis
                :src-dirs src-dirs
                :scm {:url url
                      :connection (str "scm:git:" url ".git")
                      :tag (str "v" version)}
                :pom-data [[:description (:description project)]
                           [:url url]
                           [:licenses
                            [:license
                             [:name (:license project)]
                             [:url "https://www.apache.org/licenses/LICENSE-2.0"]]]]})
  (b/copy-dir {:src-dirs src-dirs
               :target-dir class-dir})
  (b/copy-file {:src "LICENSE"
                :target (str class-dir "/LICENSE")})
  (b/jar {:class-dir class-dir
          :jar-file jar-file}))

(defn deploy
  [_]
  (jar nil)
  (dd/deploy {:installer :remote
              :artifact jar-file
              :pom-file (b/pom-path {:lib lib :class-dir class-dir})}))

(def ^:private allowed-bump-parts
  #{:major :minor :patch})

(def ^:private version-sites
  "Files holding the version, with a pattern whose group 2 is the version and expected match count."
  [["deps.edn" #"(:version \")([0-9]+\.[0-9]+\.[0-9]+)(\")" 1]
   ["README.md" #"(io\.github\.conao3/clantic \{:mvn/version \")([0-9]+\.[0-9]+\.[0-9]+)(\"\})" 2]])

(defn- parse-bump-part
  [part]
  (let [normalized (when (or (keyword? part) (symbol? part) (string? part))
                     (keyword (name part)))]
    (when-not (contains? allowed-bump-parts normalized)
      (throw (ex-info "build: :part must be patch, minor, or major"
                      {:part part :allowed allowed-bump-parts})))
    normalized))

(defn- next-version
  [v part]
  (let [part-kw (parse-bump-part part)
        parts (mapv parse-long (str/split v #"\."))]
    (when-not (and (= 3 (count parts)) (every? some? parts))
      (throw (ex-info (str "build: invalid semantic version " v) {:version v})))
    (let [[major minor patch] parts]
      (case part-kw
        :major (str (inc major) ".0.0")
        :minor (str major "." (inc minor) ".0")
        :patch (str major "." minor "." (inc patch))))))

(defn- prepare-version-updates
  [sites current-version target-version]
  (mapv (fn [[f re expected-count]]
          (let [s (slurp f)
                matches (re-seq re s)
                found-count (count matches)]
            (when-not (= expected-count found-count)
              (throw (ex-info (format "build: expected %d version match(es) in %s, found %d"
                                      expected-count f found-count)
                              {:file f :pattern (str re) :expected expected-count :found found-count})))
            (when-not (every? #(= current-version (nth % 2)) matches)
              (throw (ex-info (str "build: version mismatch in " f)
                              {:file f :expected-version current-version :matches (mapv #(nth % 2) matches)})))
            [f (str/replace s re (fn [[_ pre _ post]] (str pre target-version post)))]))
        sites))

(defn bump
  "Raise the `:part` (`patch`, `minor`, or `major`) of the version in every
  file that holds it, and print the new version."
  [{:keys [part]}]
  (let [v (next-version version part)
        updates (prepare-version-updates version-sites version v)]
    (doseq [[f updated] updates]
      (spit f updated))
    (println v)))
