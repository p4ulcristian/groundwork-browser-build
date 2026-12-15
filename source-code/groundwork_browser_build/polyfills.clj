(ns groundwork-browser-build.polyfills
  "Closure's own polyfills for every built-in a :boot browser lacks, put in
   the root module whether or not the build's ClojureScript calls it.
   Closure adds a polyfill where it sees the call in the code it compiles
   (:rewrite-polyfills), but npm packages are converted apart and their
   calls aren't seen: Iron Rainbow's base module called Object.hasOwn from
   an npm package, and its customizer didn't start on Safari 14
   (2026-12-15). So browser-build names them all, from Closure's table
   (polyfills.txt, in the compiler shadow-cljs brings) and MDN's
   browser-compat-data: a polyfill whose built-in some :boot browser lacks
   is forced in (shadow-cljs's :force-library-injection). Each fills the
   built-in only where the browser has none."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [groundwork-browser-build.compat-data :as compat-data]))

(def ^:private typed-arrays
  #{"Int8Array" "Uint8Array" "Uint8ClampedArray" "Int16Array" "Uint16Array" "Int32Array" "Uint32Array"
    "Float32Array" "Float64Array" "BigInt64Array" "BigUint64Array"})

(defn compat-path
  "The browser-compat-data path of a built-in as Closure's table names it:
   \"Array.prototype.at\" -> javascript.builtins.Array.at, a typed array's
   method -> javascript.builtins.TypedArray.<method>, \"Object.hasOwn\" ->
   javascript.builtins.Object.hasOwn, \"AggregateError\" ->
   javascript.builtins.AggregateError."
  [polyfill-name]
  (let [[owner & more] (str/split polyfill-name #"\.")
        member (last (remove #{"prototype"} more))
        owner  (if (and member (typed-arrays owner)) "TypedArray" owner)]
    (str "javascript.builtins." owner (when member (str "." member)))))

(defn read-table
  "Closure's polyfill table: [[name library] …], e.g. [\"Object.hasOwn\"
   \"es6/object/hasOwn\"]."
  []
  (if-let [table (io/resource "com/google/javascript/jscomp/js/polyfills.txt")]
    (vec (for [line (str/split-lines (slurp table))
               :let [[name _ _ library] (str/split (str/trim line) #"\s+")]
               :when library]
           [name library]))
    (throw (ex-info "Closure's polyfill table (com/google/javascript/jscomp/js/polyfills.txt) isn't on the classpath"
                    {:type :groundwork-browser-build/no-polyfill-table}))))

(defn libraries-for
  "The Closure polyfill libraries for every built-in some :boot browser
   lacks, sorted: shadow-cljs's :force-library-injection."
  [data boot]
  (into (sorted-set)
        (for [[name library] (read-table)
              :when (seq (compat-data/missing-in data boot (compat-path name)))]
          library)))
