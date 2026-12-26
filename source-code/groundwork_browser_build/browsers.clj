(ns groundwork-browser-build.browsers
  "The browsers an app supports, at two levels, the app's :browsers:

     {:boot {:chrome 80  :safari 14 :ios-safari 14 :firefox 78}
      :full {:chrome 109 :safari 16 :ios-safari 16 :firefox 121}}

   :boot: the oldest browsers the app starts on and its core works in.
   Every script must be readable there (a release stops on one that isn't,
   groundwork-browser-build.script-check), the code is compiled for them
   (output-feature-set) with Closure's polyfills for what they lack, and
   the stylesheets are rewritten for them (browserslist, lightningcss's
   targets).
   :full: the oldest browsers the whole app works in. A newer API used
   beyond it is counted against the app's baseline (a ratchet).

   Four browsers, each a version (16 or 16.4): Chrome, Safari on macOS,
   Safari on iOS and iPadOS (its own browser to browserslist and MDN), and
   Firefox. Chromium's others (Edge, Samsung Internet, Opera, Chrome on
   Android) follow Chrome closely enough to need no level of their own
   (decisions/2026-12-15-an-app-names-a-boot-level-and-a-full-level.md)."
  (:require
   [clojure.string :as str]))

(def browsers
  "Each browser of a level, in the order every list says them, with its
   name in browserslist (lightningcss), in MDN's browser-compat-data and in
   oxc's targets."
  [[:chrome     {:browserslist "chrome"  :compat-data "chrome"     :oxc "chrome"}]
   [:safari     {:browserslist "safari"  :compat-data "safari"     :oxc "safari"}]
   [:ios-safari {:browserslist "ios_saf" :compat-data "safari_ios" :oxc "ios"}]
   [:firefox    {:browserslist "firefox" :compat-data "firefox"    :oxc "firefox"}]])

(def ^:private version-shape
  [:and number? [:fn {:error/message "should be a version above 0, 16 or 16.4"} pos?]])

(def level-shape
  "One level: every browser's oldest version, {:chrome 80 :safari 14
   :ios-safari 14 :firefox 78}."
  (into [:map {:closed true}] (for [[k] browsers] [k version-shape])))

(defn- find-full-below-boot
  "The browsers whose :full version is older than its :boot one (a
   version missing or not a number is the shape's to name, not this)."
  [{:keys [boot full]}]
  (vec (for [[k] browsers
             :let [b (get boot k) f (get full k)]
             :when (and (number? b) (number? f) (< f b))]
         k)))

;; What each output feature set (shadow-cljs's words, oldest first) needs of
;; every browser: the first versions that read all its syntax (MDN's
;; browser-compat-data). Regex features ride along unlowered whatever the
;; set, so they are left out here; script-check reads them.
;;   :es2017  async functions, trailing commas in calls
;;   :es2018  object rest and spread, async iteration
;;   :es2019  optional catch binding, JSON superset
;;   :es2020  optional chaining, ??, BigInt, dynamic import, import.meta
;;   :es2021  logical assignment, numeric separators
(def output-feature-set-needs
  [[:es2017 {:chrome 58 :safari 11 :ios-safari 11 :firefox 53}]
   [:es2018 {:chrome 64 :safari 12 :ios-safari 12 :firefox 58}]
   [:es2019 {:chrome 66 :safari 12 :ios-safari 12 :firefox 62}]
   [:es2020 {:chrome 80 :safari 14 :ios-safari 14 :firefox 74}]
   [:es2021 {:chrome 85 :safari 14 :ios-safari 14 :firefox 79}]])

(defn- meets? [level needs]
  (every? (fn [[k v]] (let [x (get level k)] (and (number? x) (>= x v)))) needs))

(defn output-feature-set
  "The newest output feature set every :boot browser reads, :es2017 to
   :es2021, or nil when the level is below :es2017 (Closure would turn
   every async function into a state machine; browser-build doesn't
   compile that low)."
  [boot]
  (last (for [[feature-set needs] output-feature-set-needs :when (meets? boot needs)] feature-set)))

(def browsers-shape
  "The app's :browsers, {:boot level :full level}, each every browser's
   oldest version; :full at least :boot for each, and :boot no older than
   :es2017 reads (output-feature-set)."
  [:and
   [:map {:closed true}
    [:boot level-shape]
    [:full level-shape]]
   [:fn {:error/fn (fn [{:keys [value]} _]
                     (str ":full must be at least :boot for every browser; not for " (pr-str (find-full-below-boot value))))}
    #(empty? (find-full-below-boot %))]
   [:fn {:error/fn (fn [_ _]
                     (str ":boot is below what browser-build compiles to, :es2017 ("
                          (pr-str (second (first output-feature-set-needs))) " at least)"))}
    #(let [boot (:boot %)]
       (or (not (and (map? boot) (every? (fn [[k]] (number? (get boot k))) browsers)))
           (some? (output-feature-set boot))))]])

(defn- version-text [v]
  (if (== v (Math/floor (double v))) (str (long v)) (str v)))

(defn browserslist
  "A level as a browserslist query, lightningcss's --targets:
   \"chrome >= 80, safari >= 14, ios_saf >= 14, firefox >= 78\"."
  [level]
  (str/join ", " (for [[k {:keys [browserslist]}] browsers] (str browserslist " >= " (version-text (get level k))))))

(defn oxc-targets
  "A level as oxc's targets: [\"chrome80\" \"safari14\" \"ios14\"
   \"firefox78\"]."
  [level]
  (vec (for [[k {:keys [oxc]}] browsers] (str oxc (version-text (get level k))))))

(defn compat-data-versions
  "A level in MDN browser-compat-data's names: {\"chrome\" \"80\" …}."
  [level]
  (into (sorted-map) (for [[k {:keys [compat-data]}] browsers] [compat-data (version-text (get level k))])))
