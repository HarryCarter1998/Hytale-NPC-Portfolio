# Performance audit implementation and validation

Implemented 2026-10-30–31. These are internal changes; gameplay timers, combat rules,
persisted JSON fields, model geometry, texture bindings and player commands are preserved.

## Implementation

- Resource regrowth uses a world-owned indexed deadline queue. Load, component replacement,
  harvest, maturity and unload maintain both deadlines and the ready-resource index. Current
  persisted deadlines survive reload, overdue resources mature after loading, and old timing
  versions retain their existing migration rule. Idle ticks inspect the next deadline only.
- Settlement areas are immutable and cached on their node. Anchor, owner, tier, streets,
  expansions, terrain mode and derived built-cell changes invalidate the cache. Controller
  speed fields use a class cache; both required speed values are still written every tick.
- Realm data is detached on the owning world thread. Two ordered I/O lanes serialize and
  atomically replace the JSON files. Ordinary requests coalesce while a realm has a save in
  flight, bounding snapshot backlog; later changes remain dirty. Checked journal checkpoints
  still await durable completion, and failures leave the realm dirty for retry. Player-registry
  writes have their own ordered worker. Shutdown drains capture and I/O work. Terrain snapshots
  retain unchanged-content suppression and durable checkpoints.
- Removed-world cleanup explicitly releases registered per-store caches without requiring a
  subsequent world to be created. The cache registry holds maps weakly.
- `HeapHistogramEnabled` is a separate, default-off option. Histograms also require dev
  automation and share one JVM-wide interval/in-flight gate. Ordinary perf logging does not
  request them.
- Preview profiles share transparent geometry. 651 redundant preview copies were removed,
  approximately 21.2 MiB of raw model content. The differing placement flat-cap model keeps a
  separate shared binding, including on subsequent generator runs. Texture and alpha settings
  remain per profile. This is raw content reduction, not a measured download or FPS saving.
- Ledger refreshes calculate each clan's power once and suppress unchanged property updates.
  Page rebuilds and structural UI changes invalidate the remembered values.

## Focused verification

Focused regressions cover codec cooldown reload/offline maturity, legacy timer migration,
replacement and unload of deadlines, geometry invalidation, detached snapshot equivalence,
ordered failures, slow-disk coalescing, durable save retries, removed-world cache cleanup,
coordinated histogram claims and Ledger value suppression.

Read-only probes verified equivalent JSON for nine current realm/player/terrain files. An asset
comparison against the retained pre-change revision verified 1,305 preview items: 1,388 model
references changed while geometry bytes and every other JSON field remained equivalent. The
initial worktree comparison also covered all 1,407 then-present preview items.

The 16 focused preview-generator tests pass, including the preserved placement-only geometry.
Build artifacts, probes and complete logs are under the ignored `build/perf-audit/` directory.

## Measurements and their limits

A single synthetic probe performed 10,000 containment checks against a settlement containing
961 street cells. The uncached variant explicitly invalidated the current geometry before each
call; both variants used the same containment implementation.

| Synthetic geometry check | Uncached | Cached |
|---|---:|---:|
| Elapsed time | 2,737.728 ms | 122.057 ms |
| Thread-allocated memory | 1,741,846,416 bytes | 2,200,632 bytes |

This probe demonstrates the removed repeated work. It is not a tick-capacity or client-FPS test.

The retained baseline 20-vs-20 `spacing` run passed all seven checks. The candidate completed all
six gameplay checks: both sides dealt damage, no stuck units, no teleports, a completed field
battle and no prolonged stacking. Mean warrior damage remained 5 in both runs. The candidate's
broad log gate failed on transient Workshop preview validation errors while other work was
regenerating assets in this shared worktree.

The initial candidate setup exhausted the 2,560 MiB heap while loading a fifth realm. The rerun
used the lab procedure's 4 GiB heap. During that rerun, Realm_1 crashed in Hytale's
`BlockComponentSection.cloneSerializable` / native chunk-saving path. Consequently these live
runs do **not** establish a causal tick-percentile, allocation or retained-memory improvement.
The JSON workers do not serialize native chunk components. The engine crash is recorded as an
unresolved runtime issue, not attributed to a confirmed cause.

A 60-second candidate JFR during world loading recorded 30 GC collections, 565.8 ms of GC
pauses, a 34.2 ms longest pause, and an after-GC heap range of 888.6–1,517.5 MiB. Sample-weighted
allocation was approximately 309.9 MiB/s. This is startup/loading evidence only; the original
JFR was lost when temporary files were cleared between sessions, so there is no matched JFR
baseline. Retained-path analysis is still required before assigning the earlier heap pressure
to a particular owner.

## Repository and runtime checks

- Forced Java recompilation completed without production warnings in the edited code.
- The initial full Java/resource/package run passed 1,644 tests. After concurrent building work
  and the additional save regression, the later full run had 1,646 tests with one unrelated
  `EconomyBalanceTest` failure for `WatchtowerIntel_T4_Up`. Its subsequent focused rerun
  passed after the concurrent pricing changes settled.
- All focused performance regressions pass. Resource encoding, CustomUI validation and packaging
  pass; the packaging-only rerun explicitly excluded the separately reported Java test failure.
- The full Python run completed 408 tests: one preview-coverage failure and five skipped tests.
  The failure listed 144 missing preview twins while the building assets were changing. The
  subsequent current preview-generator run passed all 16 tests, including coverage. Complete
  logs are retained; the full Python run is not presented as an unqualified green run.
- Smoke-suite outcomes are recorded in the combat-lab status document. Reused-realm setup
  could not remove an unloaded settlement. Fresh-world setup, which cleared the preceding
  automation realm first, was then interrupted when the server and its Gradle daemon exited
  at 09:31 UTC, before combat started. Manual realms and player data are not cleared.
- Combat probe lint still reports the existing `[Tmp: squire aim probe]` comment in
  `SquireSupportSystem`, outside this change.
- The final implementation booted with the documented 4 GiB lab heap. That process later
  exited during smoke setup; no repeated restart was attempted to compete with other work.
  A subsequent shared session restarted the local server with its default 2,560 MiB heap;
  it is running at handoff. No production action occurred.

Client joining, neutral/green/red preview rendering, Ledger appearance and actual network traffic
still need a client check. FPS must be measured separately. No client performance improvement is
claimed from the server or synthetic measurements.
