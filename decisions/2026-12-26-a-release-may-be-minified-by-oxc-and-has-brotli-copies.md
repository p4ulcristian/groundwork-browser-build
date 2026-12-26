# A release may be minified by oxc, and has Brotli copies

> The user's decision, 2026-12-26: "it doesn't have to run without Node". Changes in part [Built files are gzipped, not minified; no node in the build](2026-10-22-built-files-are-gzipped-not-minified.md): a release may use the app's Node or Bun, for its scripts and its Brotli copies. Its stylesheets are still not minified. v0.7.0.

**Decision:** three more options of `build-for-release!`, each written out as every option is:

- `:javascript-runtime`, `"node"` or `"bun"`, the program on the PATH that does the two below; nil when neither is asked for, and the build needs no JavaScript runtime, as before;
- `:minify-scripts?`: the scripts go through oxc after Closure, in syntax every `:boot` browser reads, and before they are checked against the browsers, so what is checked is what is served;
- `:brotli-level`, 1 to 11: a Brotli copy beside each file, `main.<hash>.js.br`; nil writes none. groundwork-bridge has sent such a copy first since v0.7.17.

oxc is browser-build's pin, as lightningcss is: one file per platform from npm's registry (`@oxc-minify/binding-<platform>`), checked against its sha256 each time it is loaded. The app installs nothing.

**A file's name still changes with its content.** The name is the hash of what Closure made, before oxc. So each module starts with a comment naming the oxc version while the name is made, which oxc then drops: another oxc, other names.

**Why:** measured 2026-12-26 on two apps' releases, every module at Brotli 11:

| | gzip 9 | Brotli 11 | oxc, Brotli 11 |
|---|---|---|---|
| Claudia, 13 modules | 2799 KB | 2262 KB | 2104 KB |
| Iron Rainbow, 31 modules | 4334 KB | 3167 KB | 2988 KB |

**The price:** oxc is before its 1.0 and has had bugs in its output; Vite 8 minifies with it by default, and an upgrade here is a pin, tried on an app before it is released. Brotli at 11 takes time: seconds for a file of a megabyte or more, each on its own core.

**Instead of:**
- **swc or terser**: 0.3% smaller on Claudia's files, in 4 and 70 times oxc's time; esbuild: 4% bigger
- **Brotli through a Java library** (brotli4j): a native library on the build's classpath, for what Node and Bun have built in
- **zstd**: 6% bigger than Brotli on Claudia's files, and not read by Safari before 26
- **compressing as a file goes out**: the smallest level is too slow for a request
