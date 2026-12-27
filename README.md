# browser-build

What the browser shows, built, for a Clojure app with ClojureScript in the
browser. **The build:** shadow-cljs, given a build browser-build writes as data;
the app gives its modules, one the root and every other depending on it, and
every option. **The page:** a page starts with any one module, which comes
with every module it depends on, linked and script-tagged at once; the others
are loaded on demand, each styled before its code. In development it
is watched in the server's own JVM: compiled now, again on every save, the
new code swapped into open tabs. For the deploy it is built once: hashed
names, a manifest, a gzipped copy of each file and, when the app asks, a Brotli
one, its scripts minified by oxc. **The stylesheets:** a
namespace names each stylesheet it needs, as a query names its `.sql` file;
the build gathers them into a bundle per module, in the order the namespaces
are found, and checks that none beside the code is left unnamed, and that
every `var(--name)` without a fallback names a custom property that is
there (declared by a stylesheet of the build, set by its ClojureScript,
or named by the app as set elsewhere). **The browsers:** two levels,
[below](#browsers): the oldest the app starts on (compiled for, with
Closure's polyfills; a release stops on a script they can't read) and
the oldest it fully works in (newer APIs counted against a baseline).
**The CSS step:** with `:rewrite-css?`, each bundle is rewritten by the lightningcss program browser-build pins
for the app's :boot browsers (nesting flattened, `-webkit-`
prefixes added, nothing minified); with `:rewrite-css? false`, it is written as the
files are.

```clojure
io.github.p4ulcristian/groundwork-browser-build {:git/tag "v0.7.1" :git/sha "17142e2"}
```

Two halves, two public namespaces. **The build**, `groundwork-browser-build.api`,
with a `.clj` half (the build, the macro) and a `.cljs` half (for the
browser's code to require), its parts `groundwork-browser-build.stylesheets`
and `.settings`: needs shadow-cljs, malli and jsonista (and the
lightningcss program, oxc and MDN's browser-compat-data, which it downloads itself; the app's Node or Bun only for oxc and Brotli), and only to build: take
the whole library in the aliases you build with, never in `:deps`. **The
page half**, `groundwork-browser-build.page`, its own deps root (`page/`,
malli only): which files a page links, read from the build's manifests; the
app's server runs it in production, so it takes this half in `:deps`, and
production runs without shadow-cljs.

```clojure
;; deps.edn: the page half, which the server runs
:deps {io.github.p4ulcristian/groundwork-browser-build {:git/tag "v0.7.1" :git/sha "17142e2" :deps/root "page"}}
```

## The api

| name | does |
|---|---|
| `start-watching!` `stop-watching!` | development: watch the build in this JVM; code and a saved stylesheet are swapped into open pages; `js/<module>.js`, `css/<module>.css` and a manifest for each, written at the first compile; browser-build's messages go to the app's `:log` |
| `build-for-release!` | the deploy: `js/<module>.<hash>.js`, `css/<module>.<hash>.css`, `manifest.edn` for each kind, and `file.gz` beside each (and `file.br`, with `:brotli-level`); stops on a stylesheet no namespace names, on a `var()` of a custom property nobody sets under `:on-undefined-custom-property :fail` ([below](#custom-properties)), and, before compiling, on an npm package it needs that isn't installed as one of package.json's `dependencies` (not `devDependencies`), by the record of the installer the app names, `:package-installer` (npm's `node_modules/.package-lock.json` or bun's `bun.lock`) |
| `check-scripts!` | the checks a release runs once built, alone, on the files folder as it is: for scripts an app builds beside browser-build (its workers, its site pages'), run once they are there; builds nothing ([the browsers](#browsers)) |
| `polyfill-libraries` | the Closure polyfills the build forces in for the `:boot` browsers, for a build the app runs beside browser-build (a worker's) to force in too (`:force-library-injection`) |
| `write-browser-api-baseline!` | writes `:browser-api-baseline` from the scripts a release built: each API a `:full` browser lacks, how often it is used |
| `make-build` | the shadow-cljs build as data, `:watch` or `:release`: the `:modules`, one the root (`:depends-on #{}`) and every other depending on it, directly or through others, each with its `:start` run once its code has loaded ([why](decisions/2026-10-26-a-page-starts-with-a-module.md)); files in `<files-folder>/js`, served at `/js`; each module's stylesheet bundle in `<files-folder>/css` |
| `files-for-page` | `.page`, on the server: the files a page that starts with a module links, `{:stylesheets [...] :scripts [...]}`, the module's and every one it depends on, in dependency order, as served paths; plain names watched, hashed names released; the one reader of the manifests ([why](decisions/2026-10-26-files-for-page-is-the-one-reader-of-the-manifests.md)) |
| `stylesheets-for-load-module` | `.page`, on the server: every module's bundle by name, `{"base" "/css/base.css" …}`, for the page to hand `load-module!` |
| `load-module!` | in the browser: a module of `:modules` the page didn't start with, its stylesheets linked first, then its code, as script tags; a promise |
| `use-stylesheet` | a macro, in the browser's code: names a stylesheet by its classpath path; a missing file stops the build at that line |

```clojure
;; deps.edn: the build aliases, never :deps
:browser-build   {:extra-deps {io.github.p4ulcristian/groundwork-browser-build {:git/tag "v0.7.1" :git/sha "17142e2"}}}
:browser-release {:extra-deps {io.github.p4ulcristian/groundwork-browser-build {:git/tag "v0.7.1" :git/sha "17142e2"}}
                  :exec-fn    groundwork-browser-build.api/build-for-release!
                  :exec-args  {:modules            {:base {:entries [app.browser.base] :depends-on #{} :start nil}   ; the root
                                                     :shop {:entries [app.shop.boot] :depends-on #{:base} :start app.shop.boot/start!}
                                                     :site {:entries [app.site.boot] :depends-on #{:base} :start app.site.boot/start!}
                                                     :admin {:entries [app.admin.page] :depends-on #{:shop} :start nil}}   ; :start nil for none
                               :files-folder       "target/public"
                               :cache-folder       ".shadow-cljs"   ; shadow-cljs's cache
                               :compile-threads    4
                               :browsers           {:boot {:chrome 80  :safari 14 :ios-safari 14 :firefox 78}    ; starts, core works: below
                                                    :full {:chrome 109 :safari 16 :ios-safari 16 :firefox 121}}  ; everything works
                               :resolve            {}               ; npm modules replaced: {"process" {:target :file :file "src/process_shim.js"}}
                               :closure-defines    {}               ; goog-defines: {malli.registry/type "custom"}
                               :warnings-as-errors #{}              ; warnings that stop the build: #{:infer-warning}
                               :silenced-warnings  #{}              ; warnings not shown: #{:unreachable-code}
                               :rewrite-css?       true             ; the CSS step, for the :boot browsers, below
                               :download-timeout-ms 60000           ; each pinned download (lightningcss, browser-compat-data)
                               :on-undefined-custom-property    :fail   ; a var(--name) nobody sets: :fail or :warn, below
                               :custom-properties-set-elsewhere #{}     ; names set where the build can't see: #{"--name"}
                               :source-maps?       false            ; a .map beside each file, readable by anyone
                               :gzip-level         9                ; the .gz copies, 1 (fast) to 9 (smallest)
                               :javascript-runtime "node"           ; runs the next two: "node" or "bun"; nil for neither
                               :minify-scripts?    true             ; the scripts through oxc after Closure, below
                               :brotli-level       11               ; the .br copies, 1 (fast) to 11 (smallest); nil for none
                               :package-installer  :npm             ; what installed node_modules, whose record the npm check reads: :npm or :bun
                               :scripts-beside-the-build ["js/vendor"]   ; other scripts served from the files folder, checked too
                               :browser-api-baseline "browser-api-baseline.edn"   ; the APIs beyond :full, counted; nil for none
                               :strip-script       "target/strip-boot.js"}}       ; the tests' script, below; nil for none

;; the app's server, in development only: loaded when it watches
(def watching ((requiring-resolve 'groundwork-browser-build.api/start-watching!)
               {:log                       log             ; the app's (groundwork-logs's): an unnamed stylesheet, a failed rebundle
                :modules                   modules         ; as the release's
                :files-folder              "target/public"
                :cache-folder              ".shadow-cljs"
                :compile-threads           4
                :browsers                  browsers        ; as the release's
                :resolve                   {}
                :closure-defines           {}
                :warnings-as-errors        #{}
                :silenced-warnings         #{}
                :rewrite-css?              true
                :download-timeout-ms       60000
                :on-undefined-custom-property    :fail  ; a watch logs either way and goes on
                :custom-properties-set-elsewhere #{}
                :preloads                  []              ; development only: namespaces loaded first, in the root
                :devtools-host             "localhost"     ; where open pages connect for new code; it can run code in this JVM
                :devtools-port             9630            ; a port in use is refused; 0 picks a free one
                :devtools-url              nil             ; nil: the page's own host and that port
                :nrepl                     nil             ; or {:host "localhost" :port 0}
                :socket-repl               nil
                :hot-reload?               true            ; saved code swapped into open pages
                :reload-strategy           :optimized      ; or :full, every namespace
                :hud                       #{:errors :warnings :progress}
                :stylesheet-check-every-ms 300}))

;; the deploy, before the app starts:
;;   clojure -X:browser-release

;; the app's server, watching or released (groundwork-browser-build.page :as page): the files a page that starts with :shop links,
;; and each module's bundle for load-module!, read from the manifests the build wrote
(page/files-for-page {:files-folder "target/public" :module :shop})
;; {:stylesheets ["/css/base.css" "/css/shop.css"] :scripts ["/js/base.js" "/js/shop.js"]}, hashed when released
(page/stylesheets-for-load-module {:files-folder "target/public"})
;; {"admin" "/css/admin.css" "base" "/css/base.css" "shop" "/css/shop.css" "site" "/css/site.css"}

;; the browser's code, src/app/browser/orders/order_card.cljs beside order_card.css
(ns app.browser.orders.order-card
  (:require [groundwork-browser-build.api :as styles]))

(def order-card-styles (styles/use-stylesheet "app/browser/orders/order_card.css"))

(defn order-card [order]
  [:div {:class "order-card"} (:order/number order)])
```

<a id="browsers"></a>**The browsers, at two levels.** `:browsers` names, for Chrome, Safari
(macOS), Safari on iOS/iPadOS and Firefox, the oldest version of each at
two levels ([why](decisions/2026-12-15-an-app-names-a-boot-level-and-a-full-level.md)):

- **`:boot`**, the oldest browsers the app starts on and its core works
  in. The code is compiled to the newest output feature set they all read
  (`:es2020` for the example), with Closure's own polyfills for every
  built-in they lack (`Array.prototype.at`, `Object.hasOwn`), in the root
  module, so npm packages' calls are covered too (Closure sees only the
  calls it compiles); the stylesheets are rewritten for them. Making the
  build reads MDN's browser-compat-data, below. A release
  reads every script it serves (its modules and `:scripts-beside-the-build`)
  with Closure's parser: a regex feature, a class element, or anything
  Closure can't parse that a :boot browser lacks stops it, every place
  named (`:groundwork-browser-build/unreadable-at-boot`). One such line drops the
  whole script in that browser.
- **`:full`**, the oldest browsers the whole app works in. Each use of a
  browser API or built-in a :full browser lacks (`navigator.share`,
  `Object.groupBy`, `OffscreenCanvas`) is counted against
  `:browser-api-baseline` (`write-browser-api-baseline!` writes it): a
  count above it stops the release (`:groundwork-browser-build/new-api-uses`), naming
  each use; most are guarded, so a new one is looked at and its count
  raised in the same change. A count below it is said, to lower it.

Who lacks what is MDN's browser-compat-data, browser-build's pin (8.1.13,
its `data.json`'s sha256), fetched once from npm's registry into
`<cache-folder>/compat-data/<version>/` within `:download-timeout-ms` and
checked each time it is read; upgrading it is a browser-build release.
With `:strip-script`, a release writes a script that deletes every
built-in and API the :boot browsers lack: an app's end-to-end tests add
it before a page's scripts (Playwright's `addInitScript`) and walk the
app as an old browser would find it.

The CSS step, `:rewrite-css? true`, rewrites each bundle for the :boot
browsers (their versions as browserslist queries). The program is browser-build's own pin,
lightningcss 1.33.0 and its sha256 on each platform (`linux-x64`
`linux-arm64` `darwin-x64` `darwin-arm64` `windows-x64`), as it pins
shadow-cljs: upgrading lightningcss is a browser-build release. It comes
once per platform from npm's registry (the `lightningcss-cli-<platform>`
tarball, read on the JVM), within `:download-timeout-ms`, is
kept in the cache folder, `<cache-folder>/lightningcss/<version>/<platform>/`,
and is checked when downloaded and every time it runs; a platform the
pin doesn't name (`:groundwork-browser-build/lightningcss-no-platform`), a download
past its time (`:groundwork-browser-build/lightningcss-download-timed-out`), a
checksum that differs (`:groundwork-browser-build/lightningcss-checksum`) or
lightningcss's own refusal (`:groundwork-browser-build/lightningcss-failed`) stops
the build, named. Each file
in a bundle follows a `/*! path */` comment naming it, which lightningcss
keeps ([why](decisions/2026-10-23-stylesheets-are-rewritten-for-the-apps-browsers-by-a-pinned-lightningcss.md)).

**Smaller files.** With `:minify-scripts? true` the scripts go through oxc
after Closure, for the :boot browsers, and are then checked against them.
oxc is browser-build's own pin, 0.164.0 and its sha256 on each platform, one
file fetched once from npm's registry into `<cache-folder>/oxc/`; the app
installs nothing. With `:brotli-level`, each file it makes smaller gets a
`.br` copy, which groundwork-bridge (v0.7.17 on) sends first. Both run in
`:javascript-runtime`, the app's Node or Bun, on the PATH
(`:groundwork-browser-build/javascript-runtime-missing`). A script oxc
can't read stops the build (`:groundwork-browser-build/squeeze-failed`).
Source maps wouldn't fit a minified script, so `:minify-scripts?` and
`:source-maps?` can't both be true
([why](decisions/2026-12-26-a-release-may-be-minified-by-oxc-and-has-brotli-copies.md)).

<a id="custom-properties"></a>**Custom properties.** `var(--name)` naming a custom property nobody
sets is valid CSS, and the browser drops the whole declaration without a
word. So every `var(--name)` without a fallback in a named stylesheet must
name one that is there: declared (`--name: …`) or registered
(`@property --name`) by a stylesheet of the build, any module's; set by
the build's own ClojureScript, a string that is only the name
(`{"--progress" pct}` in a `:style`, `.setProperty`'s argument), a keyword
`:--name`, or `--name: …` inside a string; or in
`:custom-properties-set-elsewhere` (the server's HTML, a stylesheet linked
outside the build, an npm package's JavaScript, a name built at run time).
`var(--name, fallback)` is always fine. Each use is named by its
stylesheet and line, `app/orders/order_card.css:7 var(--space-7)`.
`:on-undefined-custom-property :fail` stops a release
(`:groundwork-browser-build/undefined-custom-properties`, with `:uses`) and
logs at `:error` while watching; `:warn` writes them to a release's
standard error and builds, and logs at `:warn` while watching. A watch goes
on either way ([why](decisions/2026-11-09-a-stylesheet-uses-only-custom-properties-that-are-there.md)).

browser-build prints nothing but that `:warn` list: while watching, a stylesheet no namespace names
(`:groundwork-browser-build/unnamed-stylesheets`), a `var()` of a custom property nobody sets
(`:groundwork-browser-build/undefined-custom-properties`) and a failed rebundle
(`:groundwork-browser-build/bundle-failed`) go to the app's log, `(log level event data)` as
[groundwork-logs](https://github.com/p4ulcristian/groundwork-logs) makes it, under `:log`. A
release build takes none: it stops on what a watch warns about
([why](decisions/2026-10-22-the-app-passes-its-log.md)).

Every option is required: a missing or unknown one is refused, named, with
every other problem at once, before anything is built. shadow-cljs reads no
`shadow-cljs.edn`: browser-build hands it its whole configuration. What stays
fixed, and why, is in
[the decision](decisions/2026-10-22-every-value-that-sets-behaviour-is-a-setting.md).

A page starts with one module: it and every module it depends on are linked
and script-tagged at once, each after those it depends on; which modules come
with the page and which load on demand is the page's choice, not the
module's (`:sheets` can come with a shop page and load on demand on a site
page). A stylesheet several modules name is in the bundle of the last module,
in load order, that each of them is or depends on. The page shell lists what
`files-for-page` reads from the manifests (`js/manifest.edn`,
`css/manifest.edn`), so the page and the build can't disagree; hashed files
can be cached for ever.

## Tests

```sh
clojure -X:test     # release-builds small builds (the bundle, a missing and an unnamed stylesheet,
                    # custom properties declared, set from code, set elsewhere and nobody's,
                    # the CSS step, several page modules and on-demand ones: the files each page
                    # links), the refusals, and one real watch: compiled, the files a page links,
                    # a saved stylesheet and namespace; downloads lightningcss 1.33.0 from npm's
                    # registry, so needs the network
```

Why it is the way it is: [`decisions/`](decisions/README.md).

MIT license.
