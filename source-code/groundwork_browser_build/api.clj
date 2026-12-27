(ns groundwork-browser-build.api
  "The browser's code, built by shadow-cljs from a build browser-build writes as
   data; the app gives its modules (one the root, every other depending
   on it) and every option (groundwork-browser-build.settings: every key
   required, none filled in). And the macro a namespace names its
   stylesheets with, which the build bundles.

     ;; development: compiles, then again on every save, and swaps the new
     ;; code into open tabs (the app's server starts it when it watches)
     (def watching (browser-build/start-watching!
                    {:log log                                  ; the app's (groundwork-logs's)
                     :modules {:base {:entries [app.browser.base] :depends-on #{} :start nil}
                               :shop {:entries [app.shop.boot] :depends-on #{:base} :start app.shop.boot/start!}}
                     :files-folder \"target/public\"
                     :cache-folder \".shadow-cljs\" :compile-threads 4
                     :browsers {:boot {:chrome 80 :safari 14 :ios-safari 14 :firefox 78}
                                :full {:chrome 109 :safari 16 :ios-safari 16 :firefox 121}}
                     :resolve {} :closure-defines {} :warnings-as-errors #{} :silenced-warnings #{}
                     :rewrite-css? true :download-timeout-ms 60000
                     :on-undefined-custom-property :fail :custom-properties-set-elsewhere #{}
                     :preloads [] :devtools-host \"localhost\" :devtools-port 9630 :devtools-url nil
                     :nrepl nil :socket-repl nil
                     :hot-reload? true :reload-strategy :optimized :hud #{:errors :warnings :progress}
                     :stylesheet-check-every-ms 300}))
     (browser-build/stop-watching! watching)

     ;; the deploy, once, before the app starts:
     ;;   clojure -X:browser-release :modules … :files-folder '\"target/public\"' …
     ;; writes target/public/js/<module>.<hash>.js and css/<module>.<hash>.css
     ;; for each module, and a manifest for each kind, which
     ;; groundwork-browser-build.page reads: the files a page starting with
     ;; a module links (files-for-page), and each module's bundle for
     ;; load-module! (stylesheets-for-load-module)

     ;; in the app's browser code (groundwork-browser-build.api's ClojureScript half):
     (def order-card-styles (styles/use-stylesheet \"app/orders/order_card.css\"))
     (styles/load-module! {\"admin\" \"/css/admin.3F9A….css\"} \"admin\")   ; its stylesheet, then its code

   shadow-cljs is needed only to build: production starts without it, so
   the app's server loads this namespace only when it watches. shadow-cljs
   reads no shadow-cljs.edn: its whole configuration is written here, from
   the options."
  (:require
   [cljs.analyzer :as analyzer]
   [cljs.env :as env]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [shadow.cljs.devtools.api :as shadow]
   [shadow.cljs.devtools.server :as shadow-server]
   [shadow.cljs.devtools.server.common :as shadow-common]
   [shadow.cljs.devtools.server.runtime :as shadow-runtime]
   [shadow.runtime.services :as shadow-services]
   [groundwork-browser-build.browsers :as browsers]
   [groundwork-browser-build.compat-data :as compat-data]
   [groundwork-browser-build.gzip :as gzip]
   [groundwork-browser-build.npm :as npm]
   [groundwork-browser-build.polyfills :as polyfills]
   [groundwork-browser-build.script-check :as script-check]
   [groundwork-browser-build.settings :as settings]
   [groundwork-browser-build.squeeze :as squeeze]
   [groundwork-browser-build.stylesheets :as stylesheets]))

(defn- make-shadow-modules
  "shadow-cljs's modules: each of the build's, its :start as its :init-fn
   (none for nil); the root, :depends-on #{}, is shadow-cljs's default
   module, which carries the module loader."
  [modules]
  (into {}
        (for [[module-id {:keys [entries depends-on start prepend]}] modules]
          [module-id (cond-> {:entries entries :depends-on depends-on}
                       start (assoc :init-fn start)
                       prepend (assoc :prepend prepend))])))

(defn make-build
  "The shadow-cljs build, :watch or :release, from start-watching!'s or
   build-for-release!'s options: the :modules, one the root and every
   other depending on it, each its :start run once its code has loaded. A
   page starts with any one of them, which comes with every module it
   depends on, script-tagged (groundwork-browser-build.page's
   files-for-page); any other is loaded on demand, after those it depends
   on (load-module!, through shadow-cljs's module loader, always on). The
   files in <files-folder>/js, served at /js (the app's server serves the
   files folder at /), and js/manifest.edn listing them. After every
   compile the stylesheets each module's namespaces named become that
   module's bundle in <files-folder>/css, and css/manifest.edn lists
   them; while watching, shadow-cljs swaps a changed bundle into open
   pages. With :rewrite-css?, each bundle is rewritten by browser-build's pinned
   lightningcss first, for the :boot browsers. Before it is written, every var(--name) without a
   fallback in the named stylesheets must name a custom property that is
   there (groundwork-browser-build.custom-properties), as
   :on-undefined-custom-property says. The code is compiled to the newest
   output feature set every :boot browser reads, with Closure's polyfills
   for every built-in they lack (Array.prototype.at, Object.hasOwn), the
   npm packages' calls too (groundwork-browser-build.polyfills); making the
   build reads MDN's browser-compat-data (fetched once into the cache
   folder)."
  [mode {:keys [modules files-folder cache-folder browsers log resolve closure-defines
               warnings-as-errors silenced-warnings rewrite-css? download-timeout-ms
               on-undefined-custom-property custom-properties-set-elsewhere] :as options}]
  (case mode
    :watch   (settings/check-watch-options options)
    :release (settings/check-release-options options))
  (let [{:keys [devtools-url hot-reload? reload-strategy hud preloads]} options]
    (cond-> {:build-id         :browser-build
             :target           :browser
             :output-dir       (str files-folder "/js")
             :asset-path       "/js"
             :modules          (make-shadow-modules modules)
             :module-loader    true
             ;; a release build has no log: it stops where a watch writes a warning
             :build-hooks      [(list `stylesheets/bundle-stylesheets {:files-folder files-folder :log log
                                                                     :css (when rewrite-css? {:targets (browsers/browserslist (:boot browsers))})
                                                                     :cache-folder cache-folder
                                                                     :lightningcss-download-timeout-ms download-timeout-ms
                                                                     :on-undefined-custom-property on-undefined-custom-property
                                                                     :custom-properties-set-elsewhere custom-properties-set-elsewhere})]
             :js-options       {:resolve resolve}
             ;; shadow-cljs gives a compile up when no form was done for :par-timeout, 60 s
             ;; by default: on a busy machine a slow compile, not a stuck one. No limit
             ;; (decisions/2026-12-27-a-slow-compile-is-not-given-up.md)
             :build-options    {:par-timeout Long/MAX_VALUE}
             :compiler-options {:output-feature-set (browsers/output-feature-set (:boot browsers))
                                ;; Closure's own polyfills for the built-ins the :boot browsers lack:
                                ;; where it sees them called, and every one of them in the root
                                ;; module (npm packages' calls it doesn't see), groundwork-browser-build.polyfills
                                :rewrite-polyfills  true
                                :force-library-injection (polyfills/libraries-for
                                                          (compat-data/load-data! cache-folder download-timeout-ms compat-data/pinned)
                                                          (:boot browsers))
                                :closure-defines    closure-defines
                                :warnings-as-errors warnings-as-errors
                                :warnings           (zipmap silenced-warnings (repeat false))}}
      (= :release mode)
      (-> (assoc-in [:compiler-options :optimizations] :advanced)
          (cond-> (:minify-scripts? options)
            (update :modules update-vals #(update % :prepend (fn [prepend] (str squeeze/minified-by prepend)))))
          ;; every npm package it takes code from is the app's own dependency, before compiling
          (cond-> (:package-installer options)
            (update :build-hooks conj (list `npm/check-npm-packages (:package-installer options))))
          ;; the name carries the whole hash of the content (32 hex digits)
          (assoc :module-hash-names true))

      (= :watch mode)
      (assoc :devtools (cond-> {:watch-dir         files-folder
                                :autoload          hot-reload?
                                :reload-strategy   reload-strategy
                                :hud               (if (seq hud) hud false)
                                :use-document-host true
                                :log               true
                                :preloads          preloads}
                         devtools-url (assoc :devtools-url devtools-url))))))

(defn- make-shadow-config
  "shadow-cljs's whole configuration, written out, in place of a
   shadow-cljs.edn (which it would read from the working folder, with the
   user's own config file)."
  [{:keys [cache-folder compile-threads devtools-host devtools-port nrepl socket-repl]} mode]
  (cond-> {:cache-root      cache-folder
           :cache-dir       cache-folder   ; where shadow-cljs looks for another server of this project
           :builds          {}
           :compile-threads compile-threads
           :log             {:level :info}}
    (= :watch mode)
    (assoc :http        {:host devtools-host :port devtools-port :strict true}
           :dev-http    {}
           :nrepl       (if nrepl (assoc nrepl :write-port-file false) false)
           :socket-repl (or socket-repl false))))

(defn start-watching!
  "Starts shadow-cljs in this JVM and watches the build: compiled now,
   again on every save, the new code swapped into open tabs. The options
   are groundwork-browser-build.settings/watch-options-shape's, every key required, checked
   first; browser-build's own messages (a stylesheet no namespace names, a
   rebundle that failed) go to their :log, the app's. Returns once the
   first compile is done."
  [options]
  (let [build (make-build :watch options)]
    (reset! stylesheets/last-bundle nil)
    (shadow-server/start! (make-shadow-config options :watch))
    (try
      (shadow/watch* build {:autobuild true :sync true :verbose false})
      (assoc options :stop-watching-stylesheets
             (stylesheets/start-watching-stylesheets! (:stylesheet-check-every-ms options) (:log options)))
      (catch Throwable e
        (shadow-server/stop!)
        (throw e)))))

(defn stop-watching!
  "Stops watching, and shadow-cljs."
  [{:keys [stop-watching-stylesheets]}]
  (stop-watching-stylesheets)
  (shadow/stop-worker :browser-build)
  (shadow-server/stop!)
  :stopped)

(defn- find-built-files
  "The files a kind's manifest lists (\"js\" or \"css\")."
  [files-folder kind]
  (for [{:keys [output-name]} (edn/read-string (slurp (io/file files-folder kind "manifest.edn")))]
    (io/file files-folder kind output-name)))

(defn- write-compressed-copies! [{:keys [files-folder gzip-level brotli-level] :as options}]
  (let [files (mapcat #(find-built-files files-folder %) ["js" "css"])]
    (doseq [file files]
      (gzip/write-gzipped-copy! file gzip-level))
    (when brotli-level
      (squeeze/write-brotli-copies! options files))))

(defn- run-in-own-shadow-runtime
  "Runs (f) with a shadow-cljs runtime of this configuration, made for it
   and stopped after; or in the one running (while watching)."
  [config f]
  (if (shadow-runtime/get-instance)
    (f)
    (let [runtime (-> {:config config}
                      (shadow-services/init (shadow-common/get-system-config config))
                      (shadow-services/start-all))]
      (try
        (shadow-runtime/set-instance! runtime)
        (f)
        (finally
          (shadow-runtime/reset-instance!)
          (shadow-services/stop-all runtime))))))

(defn- check-built-scripts!
  [{:keys [files-folder browsers cache-folder download-timeout-ms scripts-beside-the-build browser-api-baseline strip-script]}]
  (let [data    (compat-data/load-data! cache-folder download-timeout-ms compat-data/pinned)
        files   (script-check/script-files files-folder scripts-beside-the-build)
        checked (script-check/check-scripts data files-folder files browsers)]
    (script-check/stop-on-unreadable! checked (:boot browsers))
    (when browser-api-baseline
      (script-check/stop-on-new-api-uses! checked browser-api-baseline (:full browsers)))
    (when strip-script
      (io/make-parents strip-script)
      (spit strip-script (script-check/strip-script data (:boot browsers))))
    checked))

(defn build-for-release!
  "Compiles the browser's code once, optimized, each module's file named
   with a hash of its content (cached for ever, never stale), the
   manifests listing them (js/manifest.edn, css/manifest.edn, which
   groundwork-browser-build.page reads), and a gzipped copy of
   each (file.gz), which the server sends to browsers that take gzip. With
   :minify-scripts?, the scripts go through oxc after Closure; with
   :brotli-level, each file gets a Brotli copy too (file.br), smaller than
   the gzipped one (groundwork-browser-build.squeeze). The CSS isn't
   minified: compressed, its spaces and comments cost almost nothing. Before any code is compiled, every npm package the build takes
   code from must be installed as the app's own dependency (in
   package.json's dependencies, not devDependencies): one missing, or
   installed only for development, stops the build, named
   (groundwork-browser-build.npm). A stylesheet beside the namespaces that none names stops it,
   and, with :on-undefined-custom-property :fail, a var(--name) without a
   fallback of a custom property nobody sets.
   Once built, every script it serves (its modules and
   :scripts-beside-the-build) is read against the app's :browsers
   (groundwork-browser-build.script-check): one a :boot browser can't read
   stops it, every place named; with :browser-api-baseline, an API a :full
   browser lacks used more often than the baseline says stops it too. With
   :strip-script, it writes the tests' script deleting what :boot browsers
   lack.
   The options are groundwork-browser-build.settings/release-options-shape's, every key
   required, checked first. For the deploy: clojure -X:browser-release
   :modules … :files-folder … (and every other option)."
  [{:keys [files-folder source-maps? minify-scripts?] :as options}]
  (let [build (make-build :release options)]
    (try
      (run-in-own-shadow-runtime (make-shadow-config options :release)
        #(shadow/release* build {:debug false :source-maps source-maps? :pseudo-names false :verbose false}))
      (catch Throwable e
        (throw (npm/tell-npm-problem-plainly e))))
    ;; before the check, which reads what the browsers will get
    (when minify-scripts?
      (squeeze/minify-scripts! options (find-built-files files-folder "js")))
    (check-built-scripts! options)
    (write-compressed-copies! options)
    :built))

(defn check-scripts!
  "The checks build-for-release! runs once it has built, alone, on the
   files folder as it is: for scripts an app builds beside browser-build
   (its own workers, its site pages' scripts), run once they are there.
   Every script (the build's modules and :scripts-beside-the-build) read
   against :browsers: one a :boot browser can't read stops it; with
   :browser-api-baseline, an API a :full browser lacks used more often
   than the baseline says stops it; with :strip-script, the tests' script
   is written. Takes build-for-release!'s options; builds nothing.
   For the command line: clojure -X:browser-release groundwork-browser-build.api/check-scripts!"
  [options]
  (settings/check-release-options options)
  (check-built-scripts! options)
  :checked)

(defn polyfill-libraries
  "The Closure polyfill libraries the build forces into its root module for
   the :boot browsers (groundwork-browser-build.polyfills), for a build an
   app runs beside browser-build (a worker's, in shadow-cljs.edn) to force
   in too, as shadow-cljs's :force-library-injection. Takes :browsers,
   :cache-folder and :download-timeout-ms (build-for-release!'s options
   have them); reads MDN's browser-compat-data (fetched once into the cache
   folder). Answers a sorted vector:
   [\"es6/array/at\" \"es6/object/hasOwn\" …]."
  [{:keys [browsers cache-folder download-timeout-ms]}]
  (vec (polyfills/libraries-for (compat-data/load-data! cache-folder download-timeout-ms compat-data/pinned)
                                (:boot browsers))))

(defn write-browser-api-baseline!
  "Writes :browser-api-baseline from the scripts a release built (it
   builds nothing): each browser API a :full browser lacks, how often the
   scripts use it. For a new app, and when a release says a count went
   down; a count raised by hand (a new use that is guarded) is said in the
   change that raises it. Takes build-for-release!'s options; for the
   command line: clojure -X:browser-release groundwork-browser-build.api/write-browser-api-baseline!"
  [{:keys [files-folder browsers cache-folder download-timeout-ms scripts-beside-the-build browser-api-baseline] :as options}]
  (settings/check-release-options options)
  (when-not browser-api-baseline
    (throw (ex-info ":browser-api-baseline is nil: nothing to write" {:type :groundwork-browser-build/no-baseline})))
  (let [data    (compat-data/load-data! cache-folder download-timeout-ms compat-data/pinned)
        files   (script-check/script-files files-folder scripts-beside-the-build)
        checked (script-check/check-scripts data files-folder files browsers)]
    (script-check/write-baseline! browser-api-baseline (:api-counts checked))
    (:api-counts checked)))

(defmacro use-stylesheet
  "Names a stylesheet this namespace needs, by its path on the classpath,
   as a query names its .sql file:

     (def order-card-styles (styles/use-stylesheet \"app/orders/order_card.css\"))

   Runs on the JVM while shadow-cljs compiles the namespace, where files
   can be read: a missing file stops the build here. The build gathers
   each module's named stylesheets into that module's bundle, in the
   order the namespaces are found. Returns the path."
  [path]
  (when-not (string? path)
    (throw (ex-info "use-stylesheet takes the path as text, written out" {:type :groundwork-browser-build/bad-path :path path})))
  (when-not (io/resource path)
    (throw (ex-info (str "No stylesheet " path " on the classpath (named in " analyzer/*cljs-ns* ")")
                    {:type :groundwork-browser-build/missing-file :path path :ns analyzer/*cljs-ns*})))
  (swap! env/*compiler* update-in [:cljs.analyzer/namespaces analyzer/*cljs-ns* :groundwork-browser-build/stylesheets]
         (fn [paths] (if (some #{path} paths) paths (conj (or paths []) path))))
  path)
