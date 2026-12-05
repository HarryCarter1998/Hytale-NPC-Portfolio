# Contested Realms — NPC portfolio

NPC work from **Contested Realms**, a Hytale server mod (Java plugin plus asset pack) about clans
that found settlements, raise armies, run caravans and besiege each other's towns. This repo holds
only the NPC side: the raw role files, models and animations, the Java components the roles call,
and renders of every unit across its upgrade tiers.

> **Contact:** Harry Carter, harrycarteruk@gmail.com · Discord: `toshborn` · **Showcase video (1:22):** [Watch on YouTube](https://www.youtube.com/watch?v=zn1bDVyR7kI) (multi-class siege & gate breach, caravans crossing clan-built bridges, RTS build mode, autonomous NPC clans & offline QA tooling)

Contested Realms is made by a team of two: I build the NPCs, gameplay systems, AI and tooling, and
my friend Kye leads world design (realm terrain and biomes). Earlier NPC work of mine: lane-creep and
tower AI for a Minecraft MOBA plugin in 2020–21 ([repo](https://github.com/HarryCarter1998/moba),
[video](https://www.youtube.com/watch?v=b2Kh-83hH3o)).

| Folder | What it is |
|---|---|
| [`npc-pack/Server/NPC`](npc-pack/Server/NPC) | 122 NPC files: roles, templates, components, attitudes, groups |
| [`npc-pack/Server/Item`](npc-pack/Server/Item) | NPC attack interactions (sword chains, Brute slams, siege bows and bolts) and unit weapons |
| [`npc-pack/Server/Models`](npc-pack/Server/Models) | Model assets: animation sets, attachments, hitboxes, one per unit tier and travel phase |
| [`npc-pack/Common/NPC`](npc-pack/Common/NPC) | `.blockymodel` / `.blockyanim` / textures (open in Blockbench) |
| [`java/npc`](java/npc) | The custom sensors, body motions and motion controllers the roles use, plus the unit code around them |
| [`java/pathfinding`](java/pathfinding) | Shared dynamic voxel walking map (`NavGrid`), A* route search (`NavSearch`), road/bridge planners and gate path filters |
| [`media`](media) | Stills and GIFs rendered from these exact files |
| [`docs/combat-behaviour.md`](docs/combat-behaviour.md) | The behaviour spec the units are built and tested against |
| [`docs/npc-clan-ai.md`](docs/npc-clan-ai.md) | Utility-based strategic clan AI (`NpcClanDirector`) design and decision loop |
| [`docs/performance-audit-results.md`](docs/performance-audit-results.md) | Server profiling, JFR allocation runs and geometry-cache benchmarks |
| [`npc-pack/MANIFEST.md`](npc-pack/MANIFEST.md) | Every role, what it inherits, and which Java-backed types it needs |

## How the work splits between JSON and Java

Most behaviour is written in the stock NPC framework: state machines, sensors, actions,
`CombatActionEvaluator`, `Flock`/`Beacon` group alerts, `MaintainDistance`, `LineOfSight`,
attitudes and interaction chains. **76 of the 112 roles are pure JSON** and load against the
vanilla framework alone ([`MANIFEST.md`](npc-pack/MANIFEST.md) lists them).

Java is used only where the server has to give the NPC something the framework can't know: a
player's order, a siege director's decision, a gate's position and health. It always comes in as a
small registered component that the JSON calls, never as a replacement brain. There are 13, plus
one interaction type:

| Component | Kind | Why it exists |
|---|---|---|
| `CROrderTarget` / `CROrderSeek` | sensor / body motion | Feeds a player-issued march, journey or follow order into a normal `Seek`, routed over the realm's shared walking map |
| `CRCombatTarget` | sensor | Replaces attitude detection for army units: fight only the target the siege director locked |
| `CRRangedShotReady` | sensor | Ready to loose when the target is inside horizontal weapon range with eye-to-eye line of sight, so a wall's height never cancels a legal shot |
| `CRRangedNavHold` | sensor | A ranged unit that can't shoot holds its spot instead of chasing (guard stance, closed gate) |
| `CRGateMarchOrder` / `CRGateBatterTarget` / `CRGateCombatTarget` | sensors | Expose a gate as a target so battering units use vanilla `MaintainDistance` + `Aim`, spread across the door instead of stacking in the middle |
| `CRUnitWalk` | motion controller | The vanilla walk, plus a navigation box and turning circle for caravans |
| `CRGathererTarget` / `CRGathererSeek` / `CRGathererWalk` / `CRGathererSwim` | sensor / motion | NPC clan workers: harvest targets, and route costs that only swim when it beats walking around |
| `CRNpcCharging` | interaction type | Lets an NPC's held attack pass through several charge stages, each with its own release window |

## The NPCs

### Clan army: 5 unit kinds × 5 upgrade tiers

Warriors, Archers, Mages, Brutes and Squires share one behaviour template,
[`TemplateClanUnit.json`](npc-pack/Server/NPC/Roles/Templates/TemplateClanUnit.json) (about 3,100
lines): idle, alerted, combat (melee, ranged, strafe, chase), investigate, search, return home and
sleep. Each kind is a small variant of it (attack chains, range, health, weapons). At runtime a unit
swaps between role variants for each phase: `TravelField` on the march, `SiegeAttack` when it has
locked a defender, `SiegeDefend` on its own walls.

Upgrades are bought per settlement in an Armoury. Each level re-dresses the unit and its weapon:
padding, then mail, then plate, with heraldry and gold trim at the top tier.

| | |
|---|---|
| ![Warrior tiers](media/units/warrior/warrior-tiers.png) | ![Warrior tiers walking](media/units/warrior/warrior-tiers-walk.gif) |
| ![Archer tiers](media/units/archer/archer-tiers.png) | ![Archer tiers shooting](media/units/archer/archer-tiers-cr_gateshoot.gif) |
| ![Mage tiers](media/units/mage/mage-tiers.png) | ![Mage tiers casting](media/units/mage/mage-tiers-cr_gatecast.gif) |
| ![Brute tiers](media/units/brute/brute-tiers.png) | ![Brute tiers ground slam](media/units/brute/brute-tiers-cr_gateswing_03.gif) |
| ![Squire tiers](media/units/squire/squire-tiers.png) | ![Squire tiers walking](media/units/squire/squire-tiers-walk.gif) |

- **Warrior:** melee. An attack selector mixes four sword swings at fast, base and slow tempos with
  random pauses, so a line of Warriors never strikes in lockstep.
- **Archer:** keeps its distance (`MaintainDistance`), only looses with a clear line of sight, and
  holds its post on the walls when defending.
- **Mage:** shorter range; its bolts pierce through a line of enemies.
- **Brute:** the gate breaker. It hits a gate five times as hard as anyone else, with seven attacks
  (clap, ground slam, spins, stomp, swings) each at three tempos.
- **Squire:** never fights. It hangs behind its own line and throws bandages, glowing copies of
  allies' weapons and armour, or crystals to Brutes, and only to someone who can use them.

Turntables of each unit's top tier are in `media/units/*/…-t4-turntable.gif`.

### Caravans

A caravan is one NPC: an animal, a wagon, a driver and cargo piles assembled from attachments.
There are five levels, from an ox up to a courser. Cargo is drawn in three pile sizes per
resource, so you can see how full a wagon is. (Wagon and cargo meshes are left out of
`npc-pack/` for size; the animals and drivers are included.)

![Caravan levels](media/caravans/caravan-levels.png)
![Caravan levels walking](media/caravans/caravan-levels-walk.gif)

| | |
|---|---|
| ![Level 0 turntable](media/caravans/caravan-l0-turntable.gif) | ![Level 4 turntable](media/caravans/caravan-l4-turntable.gif) |

### Mounts, livestock and wildlife

- **Mounts:** units ride the caravan animals (mule, cob, coach horse, courser) through
  mount versions of the same models, and follow orders like units on foot do.
- **Livestock** ([`Template_CR_Livestock.json`](npc-pack/Server/NPC/Roles/Templates/Template_CR_Livestock.json),
  about 1,900 lines of pure JSON) for 16 animals. They graze, follow a player holding food, nap,
  flee and panic as a herd (alarms), and stay leashed to their flock leader.
- **Townsfolk** (11 building NPCs: Blacksmith, Builder, Stablemaster…): notice players through a
  view cone plus line of sight, greet them, watch them, then go back to their idle routines.
- **Ambient wildlife:** 13 bird and 14 fish variants for realm skies, rivers and reefs.

## How it's tested

- **Headless combat lab.** Scripted scenarios on a dedicated dev server: field battles, sieges, gate
  breaches, reinforcements, ranged engagement, caravan intercepts and routes through walled towns.
  Each run records telemetry and judges it automatically, for example: how many attackers pile on
  one target, how much units dither, whether ranged units stay behind the melee line, how long a
  gate holds, and who gets stuck where. The lab now has 30 scenarios; the full suite (28 scenarios
  at the time) passed on 2026-11-16.
- **Unit tests.** The mod has 2,280+ JUnit 5 tests, run with the asset checks on every push and
  pull request.
- **Offline model checks.** Every model and clip here was rendered and checked without the game
  client: floating parts, z-fighting, whole-frame keyframes, feet sliding against ground speed, and
  armour clipping through the body mid-walk. The renders in `media/` come from the same renderer
  ([`tools/render_showcase.py`](tools/render_showcase.py)).

## How it's built

AI coding agents do much of the implementation, under my design and review. The mod carries its own
agent guidance, a dev-control server and the headless checks above, so every change has to compile,
pass its tests and run on a live server before I look at it.

## Notes for reviewers

- The renders show models in their animation sets only. In game, held items add their own item
  animations on top, so a sword's rest angle in the stills is not how it is held in game.
- Roles that use the Java components above need the Contested Realms plugin to load. The pure-JSON
  roles and every model and animation load on their own.
- Some unit clothing is built on vanilla garment geometry (robes, hoods) and repainted per tier;
  faces and bodies are the vanilla character parts.

## Rebuilding this repo

```bash
# copy the NPC files out of the mod (read-only)
python3 tools/export_npc_files.py --mod ~/Documents/contested-realms
# re-render stills and GIFs (needs the mod's .venv and the vanilla asset reference)
~/Documents/contested-realms/.venv/bin/python tools/render_showcase.py --mod ~/Documents/contested-realms --out media
```
