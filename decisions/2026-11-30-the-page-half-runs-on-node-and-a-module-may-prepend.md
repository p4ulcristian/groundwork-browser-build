# The page half runs on Node too, and a module may prepend text

> The user's decision, 2026-11-30 (Claudia, whose server is ClojureScript on Node, builds with browser-build). Since v0.6.0.

**Decision:**
- `groundwork-browser-build.page` is one `.cljc` file: on the JVM it reads the manifests as before; on Node it reads them with `node:fs`. A ClojureScript server picks a page's hashed files the same way a Clojure one does.
- A module may say `:prepend`: text put before its code as it is (shadow-cljs's `:prepend`), for a native `import()` Closure must not rewrite. Optional, so every app's modules stay as they are.

**Why:** the page half was the one piece of browser-build only a JVM server could run; Claudia's hub is Node. Claudia's main module carries the `import()` shadow.esm calls.

**Instead of:**
- **Claudia writing its own page half:** two readers of the same manifests (files-for-page is the one reader, by an earlier decision)
- **`:prepend` required, nil for none:** every app's module map would change for one app's need
