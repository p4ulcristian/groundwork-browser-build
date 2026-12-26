(ns groundwork-browser-build.script-check
  "Every script a release serves, against the app's two browser levels
   (groundwork-browser-build.browsers), read by Closure's own parser and
   MDN's browser-compat-data (groundwork-browser-build.compat-data):

   - Readable at :boot. A browser that can't parse one regex or one class
     field drops the whole script: the page never starts (Iron Rainbow's
     customizer on Safari 15.5, 2026-12-15). Closure lowers syntax to the
     output feature set but leaves regexes as written, and scripts beside
     the build aren't compiled at all. So every regex feature and every
     class element a :boot browser lacks, and every script Closure can't
     parse, stops the release, each named with its file and line.
   - APIs beyond :full, counted. A browser API or built-in a :full browser
     lacks (navigator.share, Object.groupBy, OffscreenCanvas) breaks only
     where it is called unguarded; most uses are guarded (\"share\" in
     navigator). Each use is counted per feature against the app's
     baseline file: a count above it stops the release (a ratchet), so a
     new use is looked at once; a lower count passes and is said.

   What is read: the build's own modules (js/manifest.edn) and the scripts
   the app names beside them (:scripts-beside-the-build, under the files
   folder: a file, or a folder whose .js and .mjs files are read).
   Methods called on a value (`x.toSorted()`) aren't counted: a name
   doesn't say whose method it is (three.js's `box.union()` isn't
   Set's), and Closure's polyfills (on, for :boot) supply the built-ins'."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.pprint :as pprint]
   [clojure.string :as str]
   [groundwork-browser-build.browsers :as browsers]
   [groundwork-browser-build.compat-data :as compat-data]
   [jsonista.core :as json])
  (:import
   (com.google.javascript.jscomp CompilerOptions CompilerOptions$LanguageMode SourceFile)
   (com.google.javascript.rhino Node Token)))

;; ── which scripts ──

(defn- script-file? [^java.io.File f]
  (and (.isFile f) (re-find #"\.m?js$" (.getName f))))

(defn script-files
  "The scripts a release serves, by their path under files-folder: the
   build's modules (js/manifest.edn) and every script of
   scripts-beside-the-build (a file, or a folder read whole). Stops, named,
   on a path the app names that isn't there."
  [files-folder scripts-beside-the-build]
  (let [modules (for [{:keys [output-name]} (edn/read-string (slurp (io/file files-folder "js" "manifest.edn")))]
                  (str "js/" output-name))
        absent  (vec (remove #(.exists (io/file files-folder %)) scripts-beside-the-build))]
    (when (seq absent)
      (throw (ex-info (str ":scripts-beside-the-build names scripts that aren't in " files-folder ": " (pr-str absent))
                      {:type :groundwork-browser-build/scripts-not-there :absent absent})))
    (->> (concat modules
                 (for [path scripts-beside-the-build
                       ^java.io.File f (file-seq (io/file files-folder path))
                       :when (script-file? f)]
                   (str/replace (subs (.getPath f) (inc (count (.getPath (io/file files-folder))))) "\\" "/")))
         distinct
         sort
         vec)))

;; ── reading one script ──

(def ^:private flag-features
  {\d "javascript.builtins.RegExp.hasIndices" \g "javascript.builtins.RegExp.global"
   \i "javascript.builtins.RegExp.ignoreCase" \m "javascript.builtins.RegExp.multiline"
   \s "javascript.builtins.RegExp.dotAll"     \u "javascript.builtins.RegExp.unicode"
   \v "javascript.builtins.RegExp.unicodeSets" \y "javascript.builtins.RegExp.sticky"})

;; an unescaped "(": an even run of backslashes before it
(def ^:private lookbehind #"(?:^|[^\\])(?:\\\\)*\(\?<[=!]")
(def ^:private modifier #"(?:^|[^\\])(?:\\\\)*\(\?[imsx]*-?[imsx]+:")
(def ^:private property-escape #"(?:^|[^\\])(?:\\\\)*\\[pP]\{")

(defn regex-features
  "The browser-compat-data features a regex uses, by its pattern and flags."
  [pattern flags]
  (cond-> (vec (keep flag-features flags))
    (re-find lookbehind pattern) (conj "javascript.regular_expressions.lookbehind_assertion")
    (re-find modifier pattern) (conj "javascript.regular_expressions.modifier")
    (and (re-find #"[uv]" (or flags "")) (re-find property-escape pattern))
    (conj "javascript.regular_expressions.unicode_character_class_escape")))

(def ^:private hosts
  "Objects whose members are browser APIs: {name its interface}."
  {"navigator" "Navigator" "document" "Document" "window" "Window" "self" "Window" "globalThis" "Window"})

(def ^:private declaring
  #{Token/VAR Token/LET Token/CONST Token/PARAM_LIST Token/CATCH Token/FUNCTION Token/CLASS})

(defn- parse
  "The script's tree, or {:parse-error text} when Closure can't read it."
  [name text]
  (let [compiler (com.google.javascript.jscomp.Compiler.)
        options  (doto (CompilerOptions.) (.setLanguageIn CompilerOptions$LanguageMode/UNSUPPORTED))]
    (.initOptions compiler options)
    (let [tree   (.parse compiler (SourceFile/fromCode name text))
          errors (.getErrors compiler)]
      (if (seq errors)
        {:parse-error (str (first errors))}
        tree))))

(defn- children [^Node n]
  (take-while some? (iterate #(.getNext ^Node %) (.getFirstChild n))))

(defn read-uses
  "Every feature the script uses that the data knows, each
   {:feature path :kind :syntax|:api :line :column :text}; a script
   Closure can't parse is one {:feature \"parse-error\" :kind :syntax}."
  [data name text]
  (let [tree (parse name text)]
    (if (map? tree)
      [{:feature "parse-error" :kind :syntax :line 0 :column 0 :text (:parse-error tree)}]
      (let [builtins (get-in data ["javascript" "builtins"])
            api      (get data "api")
            own?     (fn [m k] (some? (get-in m [k "__compat"])))
            found    (transient [])
            say!     (fn [^Node n kind feature]
                       (conj! found {:feature feature :kind kind :line (.getLineno n) :column (.getCharno n)
                                     ;; Closure may point past the end (v20260907, a long file)
                                     :text (let [s (min (count text) (max 0 (.getSourceOffset n)))]
                                             (subs text s (min (count text) (+ s (max 1 (min 80 (.getLength n)))))))}))]
        (loop [stack [tree]]
          (when-let [^Node n (peek stack)]
            (let [token  (.getToken n)
                  parent (.getParent n)]
              (condp = token
                Token/REGEXP
                (let [[^Node p ^Node f] (children n)]
                  (doseq [x (regex-features (.getString p) (if f (.getString f) ""))] (say! n :syntax x)))

                Token/NEW (let [[^Node c ^Node p ^Node f] (children n)]
                            (when (and c (.isName c) (= "RegExp" (.getString c)) p (.isStringLit p))
                              (doseq [x (regex-features (.getString p) (if (and f (.isStringLit f)) (.getString f) ""))] (say! n :syntax x))))
                Token/CALL (let [[^Node c ^Node p ^Node f] (children n)]
                             (when (and c (.isName c) (= "RegExp" (.getString c)) p (.isStringLit p))
                               (doseq [x (regex-features (.getString p) (if (and f (.isStringLit f)) (.getString f) ""))] (say! n :syntax x))))

                Token/BLOCK
                (when (and parent (= Token/CLASS_MEMBERS (.getToken parent)))
                  (say! n :syntax "javascript.classes.static.initialization_blocks"))

                Token/MEMBER_FIELD_DEF
                (say! n :syntax (cond (.isPrivateIdentifier n) "javascript.classes.private_class_fields"
                                      (.isStaticMember n)      "javascript.classes.static.class_fields"
                                      :else                    "javascript.classes.public_class_fields"))

                Token/MEMBER_FUNCTION_DEF
                (when (.isPrivateIdentifier n) (say! n :syntax "javascript.classes.private_class_methods"))

                Token/IN
                (let [^Node l (.getFirstChild n)]
                  (when (and (.isName l) (.isPrivateIdentifier l)) (say! n :syntax "javascript.classes.private_class_fields_in")))

                Token/GETPROP
                (let [^Node o (.getFirstChild n) p (.getString n)]
                  (when (.isName o)
                    (let [o-name (.getString o) host (get hosts o-name)]
                      (cond
                        (own? (get builtins o-name) p) (say! n :api (str "javascript.builtins." o-name "." p))
                        (and host (own? (get api host) p)) (say! n :api (str "api." host "." p))
                        (and host (own? builtins p)) (say! n :api (str "javascript.builtins." p))
                        (and host (own? api p)) (say! n :api (str "api." p))))))

                Token/NAME
                (let [nm (.getString n)]
                  (when-not (or (str/blank? nm) (.isPrivateIdentifier n)
                                (and parent (contains? declaring (.getToken parent))))
                    (cond
                      (own? builtins nm) (say! n :api (str "javascript.builtins." nm))
                      (and (own? api nm)
                           (or (Character/isLowerCase (.charAt ^String nm 0))
                               (and parent (= Token/NEW (.getToken parent)) (identical? n (.getFirstChild parent)))))
                      (say! n :api (str "api." nm)))))
                nil)
              (recur (into (pop stack) (children n))))))
        (persistent! found)))))

;; ── the two checks ──

(defn check-scripts
  "Reads every script and says, against the app's :browsers:
   {:unreadable [{:file :line :column :feature :text :missing-in}] (syntax
   a :boot browser lacks, scripts Closure can't parse),
    :api-counts {feature n} (APIs a :full browser lacks, each use)
    :api-uses [{:file …}]}."
  [data files-folder files {:keys [boot full]}]
  (let [uses (for [file files
                   use (read-uses data file (slurp (io/file files-folder file) :encoding "UTF-8"))]
               (assoc use :file file))
        unreadable (vec (for [{:keys [feature kind] :as use} uses
                              :when (= :syntax kind)
                              :let [missing (if (= "parse-error" feature) #{:all} (compat-data/missing-in data boot feature))]
                              :when (seq missing)]
                          (assoc use :missing-in missing)))
        api-uses   (vec (for [{:keys [feature kind] :as use} uses
                              :when (= :api kind)
                              :let [missing (compat-data/missing-in data full feature)]
                              :when (seq missing)]
                          (assoc use :missing-in missing)))]
    {:unreadable unreadable
     :api-uses   api-uses
     :api-counts (into (sorted-map) (frequencies (map :feature api-uses)))}))

(defn- say-use [{:keys [file line column feature text missing-in]}]
  (str "  " file ":" line ":" column "  " feature
       (when (seq missing-in) (str " (missing in " (str/join ", " (map name (sort missing-in))) ")"))
       "\n      " (str/replace (str text) #"\s+" " ")))

(defn stop-on-unreadable!
  "Stops the release, naming every use, when a :boot browser couldn't read
   a script."
  [{:keys [unreadable]} boot]
  (when (seq unreadable)
    (throw (ex-info (str (count unreadable) " places in the scripts a :boot browser (" (browsers/browserslist boot)
                         ") can't read; one makes it drop the whole script:\n"
                         (str/join "\n" (map say-use unreadable)))
                    {:type :groundwork-browser-build/unreadable-at-boot :unreadable unreadable}))))

(defn read-baseline [file]
  (if (.exists (io/file file)) (edn/read-string (slurp file)) {}))

(defn write-baseline!
  "Writes the counts as the baseline, one feature a line."
  [file counts]
  (io/make-parents file)
  (spit file (with-out-str (pprint/pprint (into (sorted-map) counts)))))

(defn compare-to-baseline
  "{:up [[feature baseline now]] :down [[feature baseline now]]}."
  [baseline counts]
  {:up   (vec (for [[k n] counts :when (> n (get baseline k 0))] [k (get baseline k 0) n]))
   :down (vec (for [[k n] baseline :when (< (get counts k 0) n)] [k n (get counts k 0)]))})

(defn stop-on-new-api-uses!
  "Stops the release when an API a :full browser lacks is used more than
   the baseline says, naming each such use; says, to standard error, the
   features used less (lower the baseline: write-browser-api-baseline!)."
  [{:keys [api-counts api-uses]} baseline-file full]
  (let [{:keys [up down]} (compare-to-baseline (read-baseline baseline-file) api-counts)]
    (when (seq down)
      (binding [*out* *err*]
        (println (str "browser APIs a :full browser lacks, used less than " baseline-file " says (lower it):"))
        (doseq [[k a b] down] (println (str "  " k " " a " -> " b)))))
    (when (seq up)
      (let [new-features (set (map first up))]
        (throw (ex-info (str "Browser APIs a :full browser (" (browsers/browserslist full) ") lacks, used more than "
                             baseline-file " says (baseline -> now):\n"
                             (str/join "\n" (for [[k a b] up] (str "  " k " " a " -> " b)))
                             "\nEvery use of them; a use that is guarded (it checks the browser has it) may raise the baseline:\n"
                             (str/join "\n" (map say-use (filter #(new-features (:feature %)) api-uses))))
                        {:type :groundwork-browser-build/new-api-uses :up up}))))))

;; ── the test harness's strip script ──

(defn strip-script
  "A script that deletes, from the page it runs in, every built-in and
   browser API a :boot browser lacks (by the data, not a list kept by
   hand): an app's end-to-end tests add it before the page's scripts
   (Playwright's addInitScript) and walk the app as an old browser would
   find it, short of its syntax. What can't be deleted is left."
  [data boot]
  (let [builtins (get-in data ["javascript" "builtins"])
        api      (get data "api")
        missing? #(seq (compat-data/missing-in data boot %))
        globals  (sort (concat (for [[k _] builtins :when (missing? (str "javascript.builtins." k))] k)
                               (for [[k _] api :when (and (missing? (str "api." k)) (re-matches #"[A-Za-z_$][\w$]*" k))] k)))
        members  (sort (concat (for [[k b] builtins
                                     :when (not (missing? (str "javascript.builtins." k)))
                                     [m v] b
                                     :when (and (map? v) (get v "__compat") (re-matches #"[A-Za-z_$][\w$]*" m) (not= m k))
                                     :when (missing? (str "javascript.builtins." k "." m))]
                                 [k m])
                               (for [host ["Navigator" "Document" "Window" "HTMLElement" "Element"]
                                     [m v] (get api host)
                                     :when (and (map? v) (get v "__compat") (re-matches #"[A-Za-z_$][\w$]*" m))
                                     :when (missing? (str "api." host "." m))]
                                 [host m])))]
    (str "// Made by groundwork-browser-build from MDN browser-compat-data " (:version compat-data/pinned)
         " for " (browsers/browserslist boot) ".\n"
         "// Deletes what those browsers lack; add it before the page's scripts.\n"
         "(() => {\n"
         "  const drop = (o, k) => { try { if (o && k in o) { Object.defineProperty(o, k, { value: undefined, configurable: true }); delete o[k]; } } catch (e) {} };\n"
         "  const g = globalThis;\n"
         "  for (const k of " (json/write-value-as-string (vec globals)) ") drop(g, k);\n"
         "  for (const [o, k] of " (json/write-value-as-string (mapv vec members)) ") {\n"
         "    const c = o === \"Window\" ? g : g[o];\n"
         "    if (!c) continue;\n"
         "    drop(c, k);\n"
         "    if (c.prototype) drop(c.prototype, k);\n"
         "  }\n"
         "})();\n")))
