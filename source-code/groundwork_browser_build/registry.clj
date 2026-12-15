(ns groundwork-browser-build.registry
  "A file of a pinned npm package, fetched from npm's registry as the
   tarball npm itself would fetch, with no node: what browser-build pins
   beside its Clojure libraries (lightningcss's program, MDN's
   browser-compat-data). Each is downloaded once into the build's cache
   folder, within a time limit, and checked against its sha256 when
   downloaded and every time it is used. `what` names it in every message
   and every refusal's :type: :groundwork-browser-build/<what>-download-timed-out,
   -not-downloaded, -checksum."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   (java.io InputStream)
   (java.net URI)
   (java.net.http HttpClient HttpClient$Redirect HttpRequest HttpResponse$BodyHandlers HttpTimeoutException)
   (java.nio.file CopyOption Files StandardCopyOption)
   (java.nio.file.attribute FileAttribute)
   (java.security MessageDigest)
   (java.time Duration)
   (java.util.concurrent ExecutionException TimeUnit TimeoutException)
   (java.util.zip GZIPInputStream)))

(defn- refusal [what kind]
  (keyword "groundwork-browser-build" (str what "-" kind)))

(defn hash-file
  "The file's sha256, as 64 hex digits."
  [file]
  (let [digest (MessageDigest/getInstance "SHA-256")
        buffer (byte-array 65536)]
    (with-open [^InputStream in (io/input-stream file)]
      (loop []
        (let [n (.read in buffer)]
          (when (pos? n)
            (.update digest buffer 0 n)
            (recur)))))
    (apply str (map #(format "%02x" %) (.digest digest)))))

(defn tarball-address
  "Where npm's registry serves a package's tarball: a scoped package
   (@scope/name) keeps its scope in the path, not in the file's name."
  [package version]
  (str "https://registry.npmjs.org/" package "/-/" (last (str/split package #"/")) "-" version ".tgz"))

(defn download!
  "The file at address into file, whole, within timeout-ms (connecting,
   the answer and its body); past it, the download is stopped, named."
  [what address file timeout-ms]
  (let [client   (-> (HttpClient/newBuilder)
                     (.followRedirects HttpClient$Redirect/NORMAL)
                     (.connectTimeout (Duration/ofMillis timeout-ms))
                     (.build))
        request  (-> (HttpRequest/newBuilder (URI. address)) (.GET) (.build))
        sending  (.sendAsync client request (HttpResponse$BodyHandlers/ofFile (.toPath (io/file file))))
        timed-out #(ex-info (str what " wasn't downloaded within " timeout-ms " ms: " address)
                            {:type (refusal what "download-timed-out") :address address :timeout-ms timeout-ms} %)
        response (try
                   (.get sending timeout-ms TimeUnit/MILLISECONDS)
                   (catch TimeoutException _
                     (.cancel sending true)
                     (throw (timed-out nil)))
                   (catch ExecutionException e
                     (let [cause (.getCause e)]
                       (throw (if (instance? HttpTimeoutException cause)   ; connecting took too long
                                (timed-out cause)
                                (ex-info (str what " wasn't downloaded: " address ": " (ex-message cause))
                                         {:type (refusal what "not-downloaded") :address address}
                                         cause))))))]
    (when-not (= 200 (.statusCode response))
      (throw (ex-info (str what " wasn't downloaded: " address " answered " (.statusCode response))
                      {:type (refusal what "not-downloaded") :address address :status (.statusCode response)})))))

(defn- read-tar-field [^bytes header from to]
  (let [end (or (first (filter #(zero? (aget header %)) (range from to))) to)]
    (String. header (int from) (int (- end from)) "UTF-8")))

(defn copy-entry-of-tarball!
  "Copies the file at entry-name in a .tgz to out; false when it has none.
   A tar is 512-byte blocks: a header (the name, the size in octal), then
   the content, padded to a block."
  [tarball entry-name out]
  (with-open [^InputStream in (GZIPInputStream. (io/input-stream tarball))]
    (let [read-fully! (fn [^bytes buffer]
                        (loop [at 0]
                          (if (= at (alength buffer))
                            true
                            (let [n (.read in buffer at (- (alength buffer) at))]
                              (if (neg? n) false (recur (+ at n)))))))
          skip-fully! (fn [n] (read-fully! (byte-array n)))]
      (loop []
        (let [header (byte-array 512)]
          (if (or (not (read-fully! header)) (every? zero? header))
            false
            (let [name    (read-tar-field header 0 100)
                  prefix  (read-tar-field header 345 500)
                  path    (if (str/blank? prefix) name (str prefix "/" name))
                  size    (Long/parseLong (str/trim (read-tar-field header 124 136)) 8)
                  padding (mod (- 512 (mod size 512)) 512)]
              (if (= entry-name path)
                (let [content (byte-array size)]
                  (read-fully! content)
                  (io/copy content (io/file out))
                  true)
                (do (skip-fully! (+ size padding))
                    (recur))))))))))

(defn check-sha256!
  "Stops, named, when the file's sha256 isn't the pinned one."
  [what file sha256]
  (let [actual (hash-file file)]
    (when-not (= sha256 actual)
      (throw (ex-info (str what " has the sha256 " actual ", not the pinned " sha256 " (" file ")")
                      {:type (refusal what "checksum") :expected sha256 :actual actual :file (str file)})))))

(defn find-file!
  "The pinned file, checked against its sha256: from folder (in the cache
   folder), or fetched into it first, within timeout-ms, from the tarball
   of package at version, its entry `entry` (\"package/data.json\"). The
   sha256 is the file's, not the tarball's. Stops, named, on a download
   that fails or runs past its time, or a checksum that differs."
  [what {:keys [package version entry sha256 folder file-name timeout-ms]}]
  (let [folder (io/file folder)
        file   (io/file folder file-name)]
    (when-not (.exists file)
      (.mkdirs folder)
      (let [work    (.toFile (Files/createTempDirectory (.toPath folder) "download" (make-array FileAttribute 0)))
            tarball (io/file work "package.tgz")
            fresh   (io/file work file-name)]
        (try
          (download! what (tarball-address package version) tarball timeout-ms)
          (when-not (copy-entry-of-tarball! tarball entry fresh)
            (throw (ex-info (str what ": " package " " version " has no " entry)
                            {:type (refusal what "not-downloaded") :package package :version version})))
          (check-sha256! what fresh sha256)
          (Files/move (.toPath fresh) (.toPath file) (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE]))
          (finally
            (doseq [f (reverse (file-seq work))] (io/delete-file f true))))))
    (check-sha256! what file sha256)
    file))
