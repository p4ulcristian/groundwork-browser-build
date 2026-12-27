# A slow compile is not given up

> Changes in part [Every value that sets behaviour is a setting; no hidden defaults](2026-10-22-every-value-that-sets-behaviour-is-a-setting.md): one more thing stays fixed, below. Since v0.7.1.

**Decision (Paul, 2026-12-27):** a build has no limit on how long a namespace may wait for the ones it needs. shadow-cljs's `:par-timeout` (60 s without a form done, then "aborted par-compile … still waiting for …") is set to the longest there is, in a watch and in a release. It is no option: there is no value for an app to choose.

**Why:** shadow-cljs has it for its own bugs, a compile that waits for itself. What it met was a busy machine: twice on 2026-12-26 and 27 a train of Iron Rainbow went red on code that compiles, once in its tests and once in its release, while the server's load was 30 to 100. A build that is green or red by how busy the machine is says nothing about the code.

**What it costs:** a compile that really waits for itself no longer ends on its own; whoever runs it has to stop it.
