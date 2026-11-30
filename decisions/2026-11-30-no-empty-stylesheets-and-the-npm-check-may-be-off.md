# No empty stylesheets, and the npm check may be off

> The user's decision, 2026-11-30 (Claudia moved its page onto browser-build). Since v0.6.1.

**Decision:**
- A release build writes no stylesheet bundle for a module without styles, and css/manifest.edn has no entry for it. `files-for-page` links only the bundles there are; `load-module!` already skipped a module with none. A watch still writes every module's bundle, since a save may give one styles.
- `:package-installer` may be nil: no npm check. For an app whose page ships built, so its page's packages are devDependencies.

**Why:** Claudia's page has ten modules and two of them carry styles; every page load linked two empty files and each lazy module one more. Claudia's packages are all devDependencies (it ships the compiled page, not node_modules), so the check refused every build.

**Instead of:**
- **Skipping empty files in the page half only:** the build would still write and gzip files nobody needs
- **Claudia moving its packages to dependencies:** its release would install the page's packages on every server for nothing
