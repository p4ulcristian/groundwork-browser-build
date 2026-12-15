# An app names a boot level and a full level of browsers

> The user's decision, 2026-12-15 (Iron Rainbow's customizer was dead on an iPad on Safari 15.5). Since v0.6.2.

**Decision:**
- The app's `:browsers` replaces `:output-feature-set` and `:css {:targets}`: `{:boot {:chrome :safari :ios-safari :firefox} :full {…}}`, every version written out, `:full` at least `:boot`. `:css` becomes `:rewrite-css?`; `:lightningcss-download-timeout-ms` becomes `:download-timeout-ms`, for every pinned download.
- **:boot**, the oldest browsers the app starts on and its core works in: the code is compiled to the newest output feature set they all read (`browsers/output-feature-set`, :es2017 to :es2021), Closure's own polyfills are on, for every built-in a :boot browser lacks (`Array.prototype.at`, `Object.hasOwn`, the rest of Closure's table that MDN's data says they lack), forced into the root module (`:force-library-injection`, since v0.6.4): Closure adds a polyfill only where it sees the call, and it doesn't see npm packages' (Iron Rainbow's base called `Object.hasOwn` from one; its customizer didn't start on Safari 14), the stylesheets are rewritten for them.
- A release reads every script it serves, its modules and the app's `:scripts-beside-the-build`, with Closure's parser and MDN's browser-compat-data (pinned and sha-checked like lightningcss, fetched from npm's registry, no node). A regex feature, a class element or anything Closure can't parse that a :boot browser lacks **stops the release**, every place named.
- **:full**, the oldest browsers the whole app works in: every use of a browser API or built-in a :full browser lacks is counted against the app's `:browser-api-baseline` (a ratchet; `write-browser-api-baseline!` writes it). A count above it stops the release; most such uses are guarded, so a new one is looked at once and its baseline raised in the same change.
- With `:strip-script`, a release writes a script deleting every built-in and API a :boot browser lacks, made from the data: an app's end-to-end tests add it before a page's scripts and walk the app as an old browser finds it.

**Why:** Iron Rainbow's customizer used a regex with lookbehind; Safari before 16.4 can't parse it, so the whole module never ran ("Couldn't load Customizer", 11 times in a week, one iPad). Closure lowers syntax but leaves regexes as written, adds no polyfills unless asked, and nothing read the built scripts against the browsers. Iron Rainbow wrote its floor in nine places. One level can't say both "starts here" and "has everything here": a browser three years old should start and do the core; the newest extras need the newest browsers.

**Instead of:**
- **A check in each app (Iron Rainbow's js-floor.bb, acorn and node):** every app would copy it, and the levels would drift from the build's own output setting.
- **One level:** either the extras go (too low), or old devices get a dead page (too high).
- **Counting methods by name (`x.toSorted()`):** a name doesn't say whose method it is (three.js's `box.union()`); Closure's polyfills supply the built-ins'.
- **Polyfills from a library of our own (core-js):** Closure already has them, adds only what the code uses, and knows the output level.
