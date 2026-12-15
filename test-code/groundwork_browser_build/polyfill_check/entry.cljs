(ns groundwork-browser-build.polyfill-check.entry
  "An entry that calls built-ins the :boot browsers lack (Array.prototype.at,
   Object.hasOwn), so the test sees Closure's polyfills in the release."
  (:require [groundwork-browser-build.api :as styles]))

(def ^:private polyfill-check-styles (styles/use-stylesheet "groundwork_browser_build/polyfill_check/entry.css"))

(defn start! []
  (let [xs #js [1 2 3]]
    (js/console.log "polyfill check" polyfill-check-styles (.at xs -1) (js/Object.hasOwn #js {:a 1} "a"))))
