(ns groundwork-browser-build.compat-data
  "MDN's browser-compat-data: which browser version first had each
   JavaScript feature and browser API. browser-build pins its version and
   the sha256 of its data.json (pinned), as it pins lightningcss; it is
   fetched once from npm's registry into the cache folder
   (<cache-folder>/compat-data/<version>/data.json, groundwork-browser-build.registry)
   and checked every time it is read. Upgrading it is a browser-build
   release."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [groundwork-browser-build.browsers :as browsers]
   [groundwork-browser-build.registry :as registry]
   [jsonista.core :as json]))

(def pinned
  "The browser-compat-data browser-build reads: its version and the sha256
   of its data.json."
  {:version "8.1.13"
   :sha256  "33763b653985fca76f8058703357642a8b0c02fa573aa3bf01752744fff045eb"})

(defonce ^:private read-data (memoize (fn [file] (json/read-value (io/file file)))))

(defn load-data!
  "The data, a map of text keys as data.json has them: from the cache
   folder, or fetched into it first within download-timeout-ms. Stops,
   named, on a download that fails or runs past its time, or a data.json
   whose sha256 isn't the pinned one."
  [cache-folder download-timeout-ms {:keys [version sha256]}]
  (read-data (str (registry/find-file! "compat-data"
                                       {:package    "@mdn/browser-compat-data"
                                        :version    version
                                        :entry      "package/data.json"
                                        :sha256     sha256
                                        :folder     (io/file cache-folder "compat-data" version)
                                        :file-name  "data.json"
                                        :timeout-ms download-timeout-ms}))))

(defn- version-parts [v]
  (mapv #(Long/parseLong %) (str/split (str/replace (str v) #"^≤" "") #"\.")))

(defn- at-most?
  "Whether version a is no newer than b (\"16\" and \"16.4\" compare by part)."
  [a b]
  (let [x (version-parts a) y (version-parts b) n (max (count x) (count y))
        pad #(into % (repeat (- n (count %)) 0))]
    (<= (compare (pad x) (pad y)) 0)))

(defn- has-it?
  "Whether a browser's support statement says the feature is there at
   version: added at or before it, not removed by then; a prefixed, renamed
   or flagged entry doesn't count, one only partly there does (as caniuse's
   \"partial\" does)."
  [statement version]
  (boolean
   (some (fn [{:strs [version_added version_removed prefix alternative_name flags]}]
           (and (not prefix) (not alternative_name) (not flags)
                (cond (true? version_added) true
                      (or (not version_added) (= "preview" version_added)) false
                      :else (and (at-most? version_added version)
                                 (not (and version_removed (at-most? version_removed version)))))))
         (if (sequential? statement) statement [statement]))))

(defn feature
  "The feature at a dotted path (\"api.Navigator.share\"), its __compat
   map, or nil when the data has none."
  [data path]
  (get (get-in data (str/split path #"\.")) "__compat"))

(defn missing-in
  "The browsers of a level (browsers/level-shape) that lack the feature at
   path, by browser-build's names (#{:safari :ios-safari}); empty when all
   have it or the data has no such feature."
  [data level path]
  (if-let [compat (feature data path)]
    (set (for [[k {:keys [compat-data]}] browsers/browsers
               :when (not (has-it? (get-in compat ["support" compat-data])
                                   (get (browsers/compat-data-versions level) compat-data)))]
           k))
    #{}))
