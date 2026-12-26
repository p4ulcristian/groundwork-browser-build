(ns groundwork-browser-build.squeeze
  "The built files made smaller by a JavaScript runtime, the app's own Node
   or Bun (:javascript-runtime): its scripts minified by oxc after Closure
   (minify-scripts!), and a Brotli copy beside each file
   (write-brotli-copies!), which the JDK can't write. Both are squeeze.mjs,
   beside this namespace, run as a process of its own.

   oxc is a program browser-build pins, its version and the sha256 of its
   file on each platform (pinned), as it pins lightningcss: npm's
   @oxc-minify/binding-<platform>, fetched once into the cache folder,
   <cache-folder>/oxc/<version>/<platform>/, and checked every time it is
   loaded; the app installs nothing. Upgrading it is a browser-build
   release."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [groundwork-browser-build.browsers :as browsers]
   [groundwork-browser-build.lightningcss :as lightningcss]
   [groundwork-browser-build.registry :as registry]
   [jsonista.core :as json])
  (:import
   (java.io File IOException)))

(def ^:private packages
  "The npm package that carries oxc for each platform, by browser-build's
   name (lightningcss/platforms), and its file's name in it."
  {"linux-x64"    {:package "@oxc-minify/binding-linux-x64-gnu"   :file "minify.linux-x64-gnu.node"}
   "linux-arm64"  {:package "@oxc-minify/binding-linux-arm64-gnu" :file "minify.linux-arm64-gnu.node"}
   "darwin-x64"   {:package "@oxc-minify/binding-darwin-x64"      :file "minify.darwin-x64.node"}
   "darwin-arm64" {:package "@oxc-minify/binding-darwin-arm64"    :file "minify.darwin-arm64.node"}
   "windows-x64"  {:package "@oxc-minify/binding-win32-x64-msvc"  :file "minify.win32-x64-msvc.node"}})

(def pinned
  "The oxc browser-build loads: its version, and the sha256 of its file on
   each platform."
  {:version "0.164.0"
   :sha256  {"linux-x64"    "bd6df8a875d513e80725bf408a1795f0b4ebc08664de0d46ef3a4ae0fc5556e0"
             "linux-arm64"  "32d1fc79e4bf2565d22640cb87cb93526ac6ad40d0fcd92af2001168afb48809"
             "darwin-x64"   "f2deecb23203430ec6327279569932fafbb8b0ef6b898255c89f1abf08342fcf"
             "darwin-arm64" "538841e1d0908e1b84f69bf46863a5655c18a9e622e6937388c2df1232a64b9d"
             "windows-x64"  "610c7cf6eb0c6299a4c73a2f90d00b894cdb30b99a996009120fe446405a9bf8"}})

(def minified-by
  "A comment every minified module starts with while it is built, and oxc
   then drops. A file's name is the hash of what Closure made, before oxc:
   with the comment in it, another oxc gives other names, and a browser
   that keeps files for ever asks for the new ones."
  (str "/* minified by oxc " (:version pinned) " */\n"))

(defn- find-oxc!
  "oxc's file for this platform, from the cache folder or fetched into it."
  [cache-folder download-timeout-ms]
  (let [platform (lightningcss/find-platform)
        {:keys [version sha256]} pinned
        {:keys [package file]}   (get packages platform)]
    (when-not package
      (throw (ex-info (str "No oxc pinned for this platform, " (System/getProperty "os.name") " " (System/getProperty "os.arch")
                           ": browser-build pins it for " (vec (sort (keys packages))))
                      {:type :groundwork-browser-build/oxc-no-platform :pinned (vec (sort (keys packages)))})))
    (registry/find-file! "oxc" {:package    package
                                :version    version
                                :entry      (str "package/" file)
                                :sha256     (get sha256 platform)
                                :folder     (io/file cache-folder "oxc" version platform)
                                :file-name  file
                                :timeout-ms download-timeout-ms})))

(defn- start-runtime
  "The runtime running squeeze.mjs from a file, a thread per core for zlib."
  ^Process [runtime ^File script]
  (let [builder (ProcessBuilder. ^java.util.List [runtime (str script)])]
    (.put (.environment builder) "UV_THREADPOOL_SIZE" (str (.availableProcessors (Runtime/getRuntime))))
    (try
      (.start builder)
      (catch IOException e
        (throw (ex-info (str "The release needs " runtime " (:javascript-runtime), and it isn't on the PATH: " (ex-message e))
                        {:type :groundwork-browser-build/javascript-runtime-missing :javascript-runtime runtime} e))))))

(defn- run-request!
  "squeeze.mjs given one request; its own words when it fails."
  [runtime request]
  (let [script (File/createTempFile "browser-build-squeeze" ".mjs")]
    (try
      (spit script (slurp (io/resource "groundwork_browser_build/squeeze.mjs")))
      (let [process (start-runtime runtime script)
            errors  (future (slurp (.getErrorStream process) :encoding "UTF-8"))]
        (with-open [in (.getOutputStream process)]
          (.write in (.getBytes ^String (json/write-value-as-string request) "UTF-8")))
        (slurp (.getInputStream process))
        (let [exit (.waitFor process)]
          (when-not (zero? exit)
            (throw (ex-info (str "The built files weren't made smaller (" runtime ", " exit "): " (str/trim @errors))
                            {:type :groundwork-browser-build/squeeze-failed :exit exit :errors @errors})))))
      (finally (.delete script)))))

(defn- absolute-paths [files] (mapv #(.getAbsolutePath (io/file %)) files))

(defn minify-scripts!
  "Each script rewritten in place by oxc, in syntax every :boot browser
   reads."
  [{:keys [javascript-runtime cache-folder download-timeout-ms browsers]} files]
  (run-request! javascript-runtime
                {"minify" {"program" (.getAbsolutePath (io/file (find-oxc! cache-folder download-timeout-ms)))
                           "target"  (browsers/oxc-targets (:boot browsers))
                           "files"   (absolute-paths files)}}))

(defn write-brotli-copies!
  "file.br beside each file it makes smaller, squeezed at :brotli-level."
  [{:keys [javascript-runtime brotli-level]} files]
  (run-request! javascript-runtime {"compress" {"level" brotli-level "files" (absolute-paths files)}}))
