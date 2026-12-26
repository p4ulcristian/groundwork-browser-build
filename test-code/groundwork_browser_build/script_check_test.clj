(ns groundwork-browser-build.script-check-test
  "The two browser levels: what the :boot level makes of the build (the
   output feature set, lightningcss's targets), the release that stops on
   a script a :boot browser can't read, the count of APIs beyond :full
   against the app's baseline, the tests' strip script, and Closure's
   polyfills in a real release."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [groundwork-browser-build.api :as browser-build]
   [groundwork-browser-build.browsers :as browsers]
   [groundwork-browser-build.compat-data :as compat-data]
   [groundwork-browser-build.polyfills :as polyfills]
   [groundwork-browser-build.script-check :as script-check])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

(def ^:private levels
  {:boot {:chrome 80 :safari 14 :ios-safari 14 :firefox 78}
   :full {:chrome 109 :safari 16 :ios-safari 16 :firefox 121}})

(defn- make-folder [] (str (Files/createTempDirectory "browser-build-levels" (make-array FileAttribute 0))))

(def ^:private cache-folder (delay (make-folder)))
(def ^:private data (delay (compat-data/load-data! @cache-folder 120000 compat-data/pinned)))

(deftest a-level-in-each-tools-words
  (is (= "chrome >= 80, safari >= 14, ios_saf >= 14, firefox >= 78" (browsers/browserslist (:boot levels))))
  (is (= "chrome >= 109, safari >= 16.4, ios_saf >= 16.4, firefox >= 121"
         (browsers/browserslist {:chrome 109 :safari 16.4 :ios-safari 16.4 :firefox 121})))
  (is (= {"chrome" "80" "firefox" "78" "safari" "14" "safari_ios" "14"} (browsers/compat-data-versions (:boot levels))))
  (testing "the newest output feature set every :boot browser reads"
    (is (= :es2020 (browsers/output-feature-set (:boot levels))))
    (is (= :es2021 (browsers/output-feature-set (:full levels))))
    (is (= :es2019 (browsers/output-feature-set {:chrome 80 :safari 13 :ios-safari 13 :firefox 78}))
        "Safari 13 lacks BigInt: ES2019")
    (is (nil? (browsers/output-feature-set {:chrome 50 :safari 14 :ios-safari 14 :firefox 78})))))

(deftest the-data-is-pinned-and-says-who-lacks-what
  (is (= #{:safari :ios-safari} (compat-data/missing-in @data (:full levels) "javascript.regular_expressions.lookbehind_assertion"))
      "Safari 16.0 lacks lookbehind; it came in 16.4")
  (is (= #{} (compat-data/missing-in @data {:chrome 109 :safari 16.4 :ios-safari 16.4 :firefox 121}
                                     "javascript.regular_expressions.lookbehind_assertion")))
  (is (= #{} (compat-data/missing-in @data (:boot levels) "no.such.feature")) "a feature the data hasn't, nobody lacks")
  (testing "a cached data.json whose checksum differs stops, named"
    (let [folder (make-folder)
          file   (io/file folder "compat-data" (:version compat-data/pinned) "data.json")]
      (io/make-parents file)
      (spit file "{}")
      (is (= :groundwork-browser-build/compat-data-checksum
             (:type (ex-data (try (compat-data/load-data! folder 120000 compat-data/pinned) (catch Exception e e)))))))))

(deftest every-polyfill-a-boot-browser-needs-is-forced-in
  (is (= "javascript.builtins.Array.at" (polyfills/compat-path "Array.prototype.at")))
  (is (= "javascript.builtins.TypedArray.at" (polyfills/compat-path "Int8Array.prototype.at")))
  (is (= "javascript.builtins.Object.hasOwn" (polyfills/compat-path "Object.hasOwn")))
  (is (= "javascript.builtins.AggregateError" (polyfills/compat-path "AggregateError")))
  (let [boot (polyfills/libraries-for @data (:boot levels))
        full (polyfills/libraries-for @data (:full levels))]
    (is (every? boot ["es6/object/hasOwn" "es6/array/at" "es6/string/at" "es6/typedarray/at"])
        "what Safari 14 lacks, npm packages' calls too, which Closure doesn't see")
    (is (not (contains? boot "es6/array/from")) "what every :boot browser has isn't added")
    (is (not (contains? full "es6/object/hasOwn")) "Safari 16 has Object.hasOwn")
    (is (= (vec boot) (browser-build/polyfill-libraries {:browsers levels :cache-folder @cache-folder :download-timeout-ms 120000}))
        "the api's, for builds beside browser-build")))

(deftest a-regex-says-what-it-uses
  (is (= ["javascript.regular_expressions.lookbehind_assertion"] (script-check/regex-features "(?<=[.!?])\\s+" "")))
  (is (= ["javascript.regular_expressions.lookbehind_assertion"] (script-check/regex-features "a(?<!b)" "")))
  (is (= [] (script-check/regex-features "\\(?<=a" "")) "an escaped bracket is no group")
  (is (= [] (script-check/regex-features "(?<name>a)" "")) "a named group isn't lookbehind")
  (is (= ["javascript.builtins.RegExp.unicode" "javascript.regular_expressions.unicode_character_class_escape"]
         (script-check/regex-features "\\p{L}+" "u")))
  (is (= ["javascript.builtins.RegExp.unicodeSets"] (script-check/regex-features "a" "v")))
  (is (= ["javascript.regular_expressions.modifier"] (script-check/regex-features "(?i:a)b" ""))))

(defn- folder-with
  "A files folder whose js/manifest.edn lists the scripts, {name text}."
  [scripts]
  (let [folder (make-folder)]
    (doseq [[name text] scripts]
      (io/make-parents (io/file folder name))
      (spit (io/file folder name) text))
    (spit (io/file folder "js" "manifest.edn")
          (pr-str (vec (for [[name] scripts :when (str/starts-with? name "js/")] {:output-name (subs name 3)}))))
    folder))

(deftest a-script-a-boot-browser-cant-read-stops-the-release
  (let [folder  (folder-with {"js/main.1.js"     "var split = function(t){ return t.split(/(?<=[.!?])\\s+/) };"
                              "js/fine.2.js"     "var x = a?.b ?? 1; var y = /a(b)c/g;"
                              "vendor/maps.js"   "class Map2 { #ready = false; #load(){ return this.#ready } static n = 1; static { init() } }"})
        files   (script-check/script-files folder ["vendor"])
        checked (script-check/check-scripts @data folder files levels)
        refusal (try (script-check/stop-on-unreadable! checked (:boot levels)) nil (catch Exception e e))]
    (is (= ["js/fine.2.js" "js/main.1.js" "vendor/maps.js"] files) "the build's modules and the scripts beside them")
    (is (= #{["js/main.1.js" "javascript.regular_expressions.lookbehind_assertion"]
             ["vendor/maps.js" "javascript.classes.private_class_fields"]
             ["vendor/maps.js" "javascript.classes.private_class_methods"]
             ["vendor/maps.js" "javascript.classes.static.class_fields"]
             ["vendor/maps.js" "javascript.classes.static.initialization_blocks"]}
           (set (map (juxt :file :feature) (:unreadable checked)))))
    (is (= :groundwork-browser-build/unreadable-at-boot (:type (ex-data refusal))))
    (is (str/includes? (ex-message refusal) "js/main.1.js:1:")
        "each place, by its file and line"))
  (testing "a script Closure can't parse can't be read by an old browser either"
    (let [folder (folder-with {"js/broken.1.js" "var = ;"})]
      (is (= ["parse-error"] (map :feature (:unreadable (script-check/check-scripts @data folder (script-check/script-files folder []) levels)))))))
  (testing "a script the app names that isn't there stops it, named"
    (is (= :groundwork-browser-build/scripts-not-there
           (:type (ex-data (try (script-check/script-files (folder-with {"js/a.1.js" "1"}) ["vendor/gone.js"]) (catch Exception e e)))))))
  (testing "a clean script reads clean"
    (let [folder (folder-with {"js/ok.1.js" "async function f(){ const r = await fetch('/a'); return r?.ok ?? false }"})]
      (is (empty? (:unreadable (script-check/check-scripts @data folder (script-check/script-files folder []) levels)))))))

(deftest apis-beyond-full-are-counted-against-the-baseline
  (let [folder   (folder-with {"js/main.1.js" (str "if ('share' in navigator) navigator.share({url: u});"
                                                   "var c = new OffscreenCanvas(1, 1);"
                                                   "var g = Object.groupBy(xs, f);"
                                                   "window.requestIdleCallback(f);"
                                                   "var ok = Object.keys(o); fetch('/x');")})
        checked  (script-check/check-scripts @data folder (script-check/script-files folder []) levels)
        baseline (str (make-folder) "/browser-api-baseline.edn")]
    (is (= {"api.Navigator.share" 1 "api.OffscreenCanvas" 1 "api.Window.requestIdleCallback" 1 "javascript.builtins.Object.groupBy" 1}
           (:api-counts checked))
        "desktop Firefox has no navigator.share, Safari 16 no OffscreenCanvas; Object.keys and fetch are old; a string ('share' in navigator) is no use")
    (testing "no baseline yet: every use is new and stops the release"
      (is (= :groundwork-browser-build/new-api-uses
             (:type (ex-data (try (script-check/stop-on-new-api-uses! checked baseline (:full levels)) nil (catch Exception e e)))))))
    (testing "at the baseline it passes; above it, it stops; below it, it says so and passes"
      (script-check/write-baseline! baseline (:api-counts checked))
      (is (nil? (script-check/stop-on-new-api-uses! checked baseline (:full levels))))
      (is (= {"api.Navigator.share" 1 "api.OffscreenCanvas" 1 "api.Window.requestIdleCallback" 1 "javascript.builtins.Object.groupBy" 1}
             (edn/read-string (slurp baseline))))
      (script-check/write-baseline! baseline {"api.Navigator.share" 1 "api.OffscreenCanvas" 1 "api.Window.requestIdleCallback" 1 "javascript.builtins.Object.groupBy" 2})
      (let [said (with-out-str (binding [*err* *out*] (script-check/stop-on-new-api-uses! checked baseline (:full levels))))]
        (is (str/includes? said "javascript.builtins.Object.groupBy 2 -> 1")))
      (script-check/write-baseline! baseline {"api.Navigator.share" 1 "api.OffscreenCanvas" 1 "api.Window.requestIdleCallback" 1})
      (is (= [["javascript.builtins.Object.groupBy" 0 1]]
             (:up (ex-data (try (script-check/stop-on-new-api-uses! checked baseline (:full levels)) nil (catch Exception e e)))))))))

(deftest the-strip-script-deletes-what-boot-browsers-lack
  (let [script (script-check/strip-script @data (:boot levels))]
    (is (str/includes? script "\"OffscreenCanvas\"") "an API Safari 14 lacks")
    (is (str/includes? script "[\"Array\",\"at\"]") "a method Safari 14 lacks")
    (is (str/includes? script "[\"Navigator\",\"share\"]") "Firefox 78 lacks navigator.share")
    (is (not (str/includes? script "\"fetch\"")) "what every :boot browser has stays")))

(deftest a-release-has-closures-polyfills-and-reads-its-scripts
  (let [folder  (make-folder)
        strip   (str folder "/strip.js")
        options {:modules            {:main {:entries ['groundwork-browser-build.polyfill-check.entry] :depends-on #{}
                                             :start 'groundwork-browser-build.polyfill-check.entry/start!}}
                 :files-folder       folder
                 :cache-folder       @cache-folder
                 :compile-threads    2
                 :browsers           levels
                 :resolve            {}
                 :closure-defines    {}
                 :warnings-as-errors #{}
                 :silenced-warnings  #{}
                 :rewrite-css?       false
                 :download-timeout-ms 120000
                 :on-undefined-custom-property :fail
                 :custom-properties-set-elsewhere #{}
                 :source-maps?       false
                 :gzip-level         1
                 :javascript-runtime nil
                 :minify-scripts?    false
                 :brotli-level       nil
                 :package-installer  :npm
                 :scripts-beside-the-build []
                 :browser-api-baseline nil
                 :strip-script       strip}]
    (with-out-str (browser-build/build-for-release! options))
    (let [[{:keys [output-name]}] (edn/read-string (slurp (io/file folder "js" "manifest.edn")))
          code (slurp (io/file folder "js" output-name))]
      (is (str/includes? code "Array.prototype.at") "Closure's polyfill for .at, which Safari 14 lacks")
      (is (str/includes? code "Object.hasOwn")))
    (is (str/includes? (slurp strip) "OffscreenCanvas") "the tests' strip script, written")
    (testing "check-scripts! runs the same checks on what is there, building nothing"
      (spit (io/file folder "worker.js") "var r = /(?<=a)b/;")
      (is (= :checked (browser-build/check-scripts! options)))
      (is (= :groundwork-browser-build/unreadable-at-boot
             (:type (ex-data (try (browser-build/check-scripts! (assoc options :scripts-beside-the-build ["worker.js"])) nil (catch Exception e e)))))))
    (testing "a script beside the build that a :boot browser can't read stops the release"
      (spit (io/file folder "late.js") "var r = /(?<=a)b/;")
      (is (= :groundwork-browser-build/unreadable-at-boot
             (:type (ex-data (try (with-out-str (browser-build/build-for-release! (assoc options :scripts-beside-the-build ["late.js"])))
                                  nil
                                  (catch Exception e e)))))))))
