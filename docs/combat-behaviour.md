# Contested Realms — Combat & Siege Behaviour Spec

> Authoritative behaviour vision for AI agents implementing/reviewing combat.
> Numeric tunables live in `config/ContestedRealmsConfig` (hot-reloadable); this
> doc states the *rules* and *desired* values. Flowcharts are the primary
> reference; prose fills gaps.
>
> Implementation note: clan-unit NPC roles inherit `TemplateClanUnit` (renamed
> from the historical `TemplateArcher` shared base). Gate battering uses the
> `*TravelField` role plus Java gate HP — there is no separate `*SiegeBatter`
> NPC role.

---

## 1. Unit types

| Kind | Discipline | Gate damage per hit | Combat identity | Barracks unlock |
|------|------------|----------|-----------------|-----------------|
| Warrior | Melee | 1 | Standard melee | Stronghold tier 1 |
| Archer | Ranged | 1 | High range, high damage | Stronghold tier 1 |
| Mage | Ranged | 1 | Lower range, piercing projectiles | Stronghold tier 2 |
| Brute | Melee | 5 | Gate specialist | Stronghold tier 3 |
| Squire | Support | 0 | Non-attacking battlefield support: hangs behind its side's line and throws bandages, glowing weapons and glowing armour to friendly Warriors, Archers and Mages, and glowing crystals to Brutes, in the same battle (see §1.1) | Stronghold tier 4 |

No scouts, healers, or siege-only roles besides the squire. No custom archer kite — use vanilla
ranged behaviour from `TemplateClanUnit`.

### 1.0 Attack pacing

Unit attacks are deliberately slow and readable: attack cadence, attack animations and hurt
reactions all run 50% slower than the original tuning. Timings vary by up to 10% either way
(`CombatTimingJitter`) so units never strike in lockstep: melee attack chains mix fast, base and
slow tempo variants of each swing with randomised pauses, archers and mages roll a fresh cooldown
and matching shot tempo for every shot, hurt reactions play at a random one of three speeds, and
Squires vary every throw gap and windup. Squire throws, windups and buff lifetimes are slowed by
the same 50% so a Squire keeps the same share of a battle. Gate battering is slowed the same way, with the
same jitter and tempo variants (contact moments follow the picked tempo). Arrows and mage bolts fly
at half speed; arrow gravity drops to a quarter (the square of the speed ratio) so their arcs are
unchanged.

### 1.1 Squire support

While in a battle (field battle, either side of a siege, or a guard fight) the Squire never
deals damage and never batters a gate. On its action cadence it hangs back behind its own
side's line and throws one pickup to a random friendly Warrior, Archer or Mage in the same
battle who can actually benefit: a bandage only to a unit missing health, a weapon only to a
unit without the damage buff, a gear piece only to a unit with an outer gear piece that is not
glowing yet. Thrown weapons and gear are glowing copies of what the target actually wears: a
gear throw copies one random outer piece (helmet, hood, chest, hands, legs; never underwear or
undershirts) that is not already glowing or in the air, and a weapon throw copies its held
weapon. Once picked up the piece glows on the unit and repeated throws stack more pieces. One
weapon buff per unit; every distinct gear piece stacks its own damage reduction. The weapon buff
and each gear piece wear off after a fixed real-time lifetime (`SquireBuffLifetimeMs`, the same
at every realm speed), after which that piece stops glowing and can be thrown again. A Squire
therefore keeps a steady number of buffs up instead of building more the longer a battle runs,
so its contribution matches every other unit's steady output at slow speeds, where battles last
longer. If no throw would help it throws nothing. A Squire stops bandaging a unit once it has restored
that unit's pre-Squire max health in the battle. A thrown pickup flies straight through walls,
roofs and terrain on its arc, and one the target has not picked up vanishes 2 seconds after it
lands (`SquireDropExpireSeconds`). Squires and caravans are never targets, and Brutes
only take a crystal: they have no gear or weapon to glow, so one crystal lifts both their damage
and max health by `SquireCrystalBuffFraction` (scaled by the Squire's Armoury potency), picked
against heal throws by `SquireCrystalWeight`, one at a time until it wears off. Only the intended target can pick a thrown item up;
enemies cannot use or destroy drops, and players can never pick one up or keep it. The bandage
heals a flat configured amount with a green `+N` showing what was actually restored; the weapon
grants a damage bonus and each gear piece cuts the damage the unit takes. A gear piece gives
`SquireGearDamageReduction` (5%) plus `SquireGearDamageReductionPerLevel` (a fifth) of that
for each of the throwing Squire's Armoury damage levels, so 5/6/7/8/9% at levels 0-4; pieces
add up (capped at 90%). Every other bonus is its configured base multiplied by the throwing
Squire's Armoury potency (`1 + 10%` per Armoury damage level); no amount is realm-speed scaled. The bandage is the
vanilla crude bandage. Before each throw the Squire holds the item in hand for a short windup
(`SquireThrowWindupMs`) while turning to face its target, and keeps watching it until the item
arrives; if the target dies or leaves the battle during the windup the item is put away unthrown.
Range is checked when the Squire picks its target; the release tolerates 1.5x throw range so a target
that drifts during the windup still gets it, and the windup proceeds if the Squire's own battle
membership flickers.
Throws fly slowly on a lofted arc under strongly reduced gravity so players can see what is
thrown, aimed to land at the target's feet and leading a moving target, and only go to units within throw range; the Squire's rear stand stays leashed to its
own side's line so targets are always in reach. Thrown weapons and gear pieces glow in the
colour of the throwing Squire's Armoury damage tier and give off a little light of that colour
while they lie on the ground, and the picked-up weapon and gear pieces keep that colour on the
unit: level 0 copper, 1 green, 2 blue, 3 purple, and 4 gold, with gold the best. Buffs never outlast the current
battle: when the battle ends (after a short grace) every buff and every unclaimed pickup is
gone and survivors return to their pre-battle damage, max health, outfit and weapon. A Squire is never
captured: its side's battle ends only when it is killed, like any other unit. NPC clans never
send Squires out as a party's only fighting unit, though a Squire may escort a caravan alone.

Squire appearance follows the same Armory health tiers T0–T4, but as work
clothes rather than armor, dyed to the same tier as the squad: crude brown
with the hide and linen kits, charcoal with steel, green with thorium,
bronze-orange and a blue hood with the ornate kits, then silver and frost
blue with the elite kits.

---

## 2. Siege lifecycle

```mermaid
flowchart TD
  order[PlayerOrdersAttackOnEnemyNode]
  graceCheck{TargetIsStrongholdUnderFoundingProtection?}
  refused[OrderRefused]
  homePhase[HomePhase: normalSpeed to ownFootprintEdge]
  travelPhase[TravelPhase: slowSpeed forever while attacking]
  nearCheck{AttackersNearNode? margin=siegeAttackerParticipationMargin}
  siegeActive[SiegeActive]
  reinforce[LateReinforcementsJoinSameRules]
  fightLoop[CombatLoop]
  claim[AttackerInsideFootprint: nearest unit per clan walks to banner]
  objective{OneAttackingClanAlone holds banner area for objectiveCaptureHoldMs?}
  endCheck{NoCommittedAttackerInZoneOrOnItsWay?}
  lapseCheck{NoAttackerInZoneOrFightingFor siegeLapse?}
  lapsed[SiegeLapses: attacking parties stand down]
  defWin[DefendersWin]
  atkWin[AttackersCapture]
  defReset[SurvivorsReturnExactPreSiegePos normalSpeed]
  outpostCap[Outpost: owner flips, garrison surrenders]
  shCap[Stronghold: removed at once, survivors fall back to nearest outpost]

  order --> graceCheck
  graceCheck -->|yes| refused
  graceCheck -->|no| homePhase
  homePhase --> travelPhase --> nearCheck
  nearCheck -->|no| travelPhase
  nearCheck -->|yes| siegeActive
  siegeActive --> reinforce
  siegeActive --> fightLoop
  reinforce --> fightLoop
  fightLoop --> claim --> objective
  objective -->|no| endCheck
  endCheck -->|no| lapseCheck
  lapseCheck -->|no| fightLoop
  lapseCheck -->|yes| lapsed --> defReset
  endCheck -->|yes| defWin --> defReset
  objective -->|yes| atkWin
  atkWin --> outpostCap
  atkWin --> shCap
```

**Parties only.** Units leave a settlement only as a party (a party may be a
single unit), for players and NPC clans alike. A siege is ordered by sending a
party to attack another clan's settlement (`cr partyattacknode`, or a pursuit
whose quarry shelters at home — a quarry only passing through its settlement on the
way somewhere else is still chased; NPC clans call a pursuit off instead when the quarry
shelters in a stronghold, since their stronghold assaults are planned deliberately, or
shelters anywhere while their own stronghold is still protected, since the siege would end
that protection). A pursuit becomes a siege only on a siege order's terms: it pays the
siege price (§11) and needs a combat unit in the party, and the settlement must not have
fallen or still be under its founding protection. At issue time the order is refused
otherwise, with the siege refusal; when the quarry reaches home mid-chase the owning clan
pays from clan storage, and a clan that cannot meet those terms ends the chase there
instead, its online members told why in one red notice (player clans only). Loose
selections may only regroup inside the settlement they stand in.

**New strongholds are protected** (`SiegeProtection`). Every stronghold founded or
re-founded, by players and NPC clans alike, cannot be besieged for
`StrongholdSiegeGraceMs` (default 2 speed-1 days divided by the realm's Siege timers
speed: 2 days at Medium (speed 1), 1 day at Fast, 28.8 min at speed 100), counted from the realm's start for
one placed while the realm is still scheduled. Its banner glows blue meanwhile
(particles only; nothing is lit). Siege orders on it are refused, a pursuit whose quarry
shelters there is called off, no arrival or banner rally can open a siege there, and NPC
clans neither plan nor value raids on it. The protection ends at once when its own clan
starts a siege on another settlement: the moment one of its units registers as a siege
attacker, or takes an empty open settlement without a siege. A clan that is already
attacking when it founds (one of a siege's attackers, or walking the banner of a
settlement it has won) gets no protection at all, and its founding notice says so.
Outposts are never protected, and strongholds from older saves start unprotected.

**The siege starts when attackers arrive** within
`siegeAttackerParticipationMargin` (default 16) of the node, not at order
time. From then on (`isUnderSiege`) gates slam shut — there is no hold-open
setting; they open only for the owner clan's players walking through and for
committed sorties, never for units or caravans — buildings cannot be
deconstructed, and parties inside the besieged node cannot leave. Ranged
attackers may fight from outside the footprint.

**Committed attackers only** keep a siege alive: units on a siege order for the
node, its banner claim, a party besieging it, or a live combat lock. Loose units
still on the home-phase `EXIT_NODE` leg do not count yet, so a unit stuck leaving
home never holds a siege open. Idle units
of an attacking clan that merely stand nearby do not.

**Reinforcements:** late attackers join mid-siege under the same rules. Owner
units (including parties) that reach the zone from outside become defenders
where they stand: they stop travelling and fight outside the walls, and
attackers treat defenders outside the footprint as reachable even while the
gate is shut. After a defenders' win, those outside the walls walk in to the hub.

**Rival attackers:** every clan in a siege fights every other clan there. The
banner cannot be claimed while more than one attacking clan still stands in
the zone.

**Buildings outside the walls** (`BuildingAssaultService`): a finished building
is exposed when attackers can walk up to it with every gate shut (a flood fill
over the settlement's 5-block cells in which every finished wall and gate
blocks the cells under it until a ground section is breached). An attacker
inside the zone, outside the walls, with no defender it could strike within 6 blocks
(about its level, no wall between; defenders massed behind the wall or on its walk do not
count) and the banner walled off batters the nearest exposed building before turning on gates
and walls: melee from its wall, ranged
from about 6 blocks, using the gate damage per unit kind. Building siege health
(`BuildingSiegeHealth`, scaled by realm health) lasts one siege. At zero the
building is disabled: no training, upgrades, bonuses or menu until its clan
repairs it with the Build Mode Repair tool (not during a siege). Disabled
buildings stay disabled after the siege and after conquest. Attackers with a
route to the banner go for the banner instead.

**End conditions** (objective capture; `SiegeOutcomeService`, `ObjectiveControl`):
- **Attackers win by holding the banner, not by killing everyone.** While the
  siege runs, the nearest committed attacker of each clan that is inside the
  footprint, on the banner's ground level and with a physical route to it gets a
  `CLAIM_BANNER` order to a stand beside the pole (no teleport; a closed gate keeps
  attackers outside from claiming). Capture needs one attacking clan, alone, within
  `objectiveCaptureRadius` (default 3) of the banner on the ground for
  `objectiveCaptureHoldMs` (default 12 s, scaled by realm siege speed, never under
  `ObjectiveCaptureMinHoldMs`, default 10 s of real time).
- **Contesting:** any living defender on the banner's ground with access to it, or
  a defender on a raised post up to 14 blocks above with line of sight to the
  area, contests it; so does a rival attacking clan. Any living defender of the
  settlement the attackers can reach contests it from wherever it stands: on the
  ground inside (or just past the wall), or on a wall or tower deck that a standing
  stair reaches. Attackers must clear the walls and the courtyard first. One on a
  deck no stair reaches does not count. Hits do not knock units standing on walls,
  stairs or tower tops back, so no one is thrown off the stonework. Raiders climb a
  tower through the doorway facing them, round the room's edge and up its spiral
  stair (Brutes included: the tower room has headroom for them); once up on the
  walls they are not sent back down to batter them. Contest or an empty area
  resets the hold to zero. Damage alone does not reset it, and distant defenders
  (field parties, sorties, guards elsewhere) do not block capture just by being
  alive. Squires and garrison guards never claim.
- **Banner first:** an attacker on the banner (within the capture radius, on its
  ground) is every free defender's target within 32 blocks; archers switch only
  when they have a shot at it. Wall guards and garrison guards keep their posts.
- **Unknown is not empty:** while the siege chunks are not resident, the hold
  pauses rather than advancing or resetting. The capture is revalidated on the
  world thread before it applies.
- Defenders win when no committed attacker is left in the zone or on its way (all
  dead, or their orders ended) → survivors return to exact pre-siege positions at
  normal speed, with the health they have.
- **Lapse:** a siege ends when no committed attacker has stood within
  `siegeAttackerParticipationMargin` of the settlement, or fought anywhere, for
  `SiegeLapseMs` (default 10 min at speed 30, scaled by movement speed, never under
  `SiegeLapseMinMs`, default 5 min of real time). The clock pauses while the zone
  cannot be seen (siege chunks not resident, a world operation on the node, or an
  unloaded attacker last seen inside) and restarts after a server restart. The
  defenders return to their posts as after a win (no Sieges Repelled credit), gates
  reset, and every attacking party still on a siege order for the settlement stands
  down where it is, unless it is in a field battle; NPC attackers also remember the
  target as hard. Both sides are told. Attackers that are stuck or far away no longer
  hold a siege open for ever; ones stuck inside the margin still do.
- No other siege time limit, automatic regroup, retreat, or mid-siege leash-return to
  post. Missing entity references are not deaths: dormant or unknown participants
  hold a win until restored or confirmed dead/removed (the lapse does not wait on
  far ones).
- Older saves with a pending banner rally restart it as a live occupation
  attempt; the old claim-wait timeout no longer grants capture.

**NPC clan commanders are hands-off in battle.** Once a unit is engaged — it
holds a combat target or a lock on an enemy unit, its party is
`IN_COMBAT`/`BESIEGING`, or it is within the participation margin of a siege its
clan is on either side of — the NPC clan brain issues it no orders (no recall,
regroup, new attack, party formation, or caravan run). The fight plays out on
unit AI exactly as for player clans. NPC clans attack, reinforce, and haul with
parties through the same `...ForClan` calls players use; a besieged node is
reinforced from the clan's other settlements only when its defence is
outmatched (each source keeps one unit). A besieging party whose siege never
started is called off only once it has had both 5× `NpcClanAttackRegroupDelayMs`
from the order and twice the straight walk to the target at the realm's field
pace (`RealmSpeed.unitPace`), timed from where it was first seen on the march (where
it set out, or after a restart where it then stood), and it has not got 8 blocks
nearer the target for 5× `NpcClanAttackRegroupDelayMs`. So a long march at speed 1
runs its course while a party that is stuck is still called off. This does not apply
once its target has a live siege, which lapses instead (above). The siege director revalidates **all** committed
in-zone attackers, including melee units that retained only a live combat lock
after an older commander cancellation. A stale/dead saved target alone is not
a combat engagement.

**Encounters outside sieges.** Parties of different, non-allied clans that
meet anywhere fight a field battle. A caravan-only party intercepted by an
enemy combat party is captured at once. Any garrison unit standing in its own
settlement engages enemy units that enter the footprint (guard leash applies
once it has chased a target), and both clans stay hostile for a few seconds
after the last contact so the intruders can strike back.

**Wall guards are the clan's own units.** Players post idle clan units onto finished
walls, towers, gatehouses and bastions in Build Mode (`O` → **Post guards**) up to a
per-settlement cap (`FortificationGuardCapStoneWall` / `FortificationGuardCapGrandWall`).
Walk-in slit chambers (bastion galleries and gatehouse inward-facing flank chambers) accept
ranged units only and hold them at the firing slit without peeking. On elevated decks the
post's room is 4.5 blocks across (`HoldPostLeash`) and 1.5 up or down
(`ClanUnit.HOLD_VERTICAL_LEASH`): a guard steps along the deck for a firing line but never
takes the stair down. While a deck is rebuilt (tier-up, embrasure, ring change) wall guards
walk down and climb back to their posts afterwards. NPC clans post idle home archers and
mages on their stands the same way, respecting the same settlement cap. Paid post guards
from older saves become ordinary units (guarding if they stood on their post), and legacy
auto-respawning bastion garrison guards are removed. Battlement slit guards remain a separate
legacy defence on standalone battlements.

**NPC clan stances are prepared before battle.** Idle archers and mages on
elevated settlement perimeter posts enable the same guard stance players use;
authored turret assignments keep their saved posts. Ground and courtyard troops
remain mobile, while idle field-party members release an old guard stance. Posted
guards remain reserved from automatic raid/escort selection. Travelling, dead,
slit-guard and engaged units are not changed; commanders never toggle stances
mid-fight or re-anchor a guard during a peek or return to its post.

---

## 3. Movement phases (attacking an enemy node)

```mermaid
flowchart LR
  pos[CurrentPos]
  homeEdge[OwnNodeFootprintEdge]
  enemyNear[NearEnemyNode]
  combat[InsideEnemyFootprintAndCombat]
  pos -->|HomePhase normalMove normalAnim| homeEdge
  homeEdge -->|TravelPhase slowMove slowAnim| enemyNear
  enemyNear -->|staySlow noSnapBack| combat
```

When attacking an enemy node, units **stay in slow mode after arriving** —
including combat. They do not snap back to normal speed on contact.

**HomePhase completion:** EXIT_NODE finishes once the unit leaves its own
footprint AABB — not when it reaches a specific exit stand. Requiring the stand
caused units that left at a different perimeter point to path back through the
open home interior. `GateDoorStateSystem` keeps the home gate open through the
throat for just-promoted ATTACK/MOVE units still within the friendly-open margin.
Exit *seek* prefers a placed gate (the opening units actually walk), then
dest-facing unbuilt gaps, then any remaining opening. Geometric dest-face
ray is last resort when the perimeter has no openings. Unbuilt dest-face
gaps used to beat a breached gate on another face and A* units back through
the courtyard.

**Gate and hub legs end on a stall** (players and NPCs): an EXIT_NODE or
ENTER_NODE leg that gets no closer for `ClanUnitLegStallMs` (45 s) stops. A unit
inside the settlement it serves (the hub it was walking to, or the settlement its
party's journey ends in) stays where it stands; any other fails like a stuck
march (below). A party member already inside the settlement its journey ends in
walks straight to its hub slot instead of out through the gate and back.

**A failed leg first lifts the stuck unit** (`FailedLegRescue`, the same teleport
as the dry-riverbed rescue): a gate or hub leg as above, or a journey's field leg
stuck with its repaths spent. The unit keeps its order, so it and its party carry
on. It is put down beside a party mate that is still walking on ahead of it (6–32
blocks off), or else 8 or 14 blocks along its own route on the walking map (or a
straight walk the map shows clear): a dry stand on that point's level where the
body fits. Never inside another clan's settlement, and never over the border of a
settlement under siege. A rider is lifted on its travel mount: the stand must fit
the mount's body too, the mount is teleported and the rider stays seated (a
Teleport on the rider itself would dismount it, and the mount system would pin it
back to the mount left behind). Its route and stall watches start again from the
stand. One lift per leg and none within 3 minutes of the last. A unit that fails
again or has no stand fails as before: the order is dropped and a party's journey
is called off. Each attempt logs `unit-unstick reason=failed-leg` (with
`via=mate|route|line` and `mounted=yes|no`, or `to=none`); the `[TravelStall]`
line stays.

Friendly-node travel uses the friendly path:
normal speed until leaving the (former) enemy footprint, then continue home.
Speed/animation come from NPC role assets per phase
(`ClanUnitTravelPhaseRoleSystem` / `ClanUnitSpawnCosmeticsUtil`), not numeric
config fields.

---

## 4. Attacker combat decision

```mermaid
flowchart TD
  start[AttackerInSiege]
  hasGate{NodeHasGate?}
  seek[TargetNearestVisibleEnemy unlimitedView]
  accessible{AnyAccessibleEnemy?}
  disc{Discipline?}
  meleeAcc{MeleeNoLiveGate?}
  meleeNear{"WithinEngageRange (3)?"}
  rangedAcc{RangedHasLOSAndCanStandInShootRange?}
  marchMelee[ATTACK march via CROrderSeek]
  engageMelee[LockedTarget then vanilla combat]
  engageRanged[WalkToShootingRange thenFire]
  batter[GATE_BATTER on TravelField: mobNearestGate]
  openPush[NoGate: pushIn engageUnits]
  gateOpen{GateHPReached0?}
  pourIn[StopBatter pourIn via pathing]
  switchAtk[RoleSwap to SiegeAttack]

  start --> hasGate
  hasGate -->|no| openPush --> seek
  hasGate -->|yes| seek
  seek --> accessible
  accessible -->|no| batter
  accessible -->|yes| disc
  disc -->|melee| meleeAcc
  disc -->|ranged| rangedAcc
  meleeAcc -->|yes| meleeNear
  meleeAcc -->|no| batter
  meleeNear -->|yes| engageMelee
  meleeNear -->|no| marchMelee --> seek
  rangedAcc -->|yes| engageRanged
  rangedAcc -->|no| batter
  batter --> gateOpen
  gateOpen -->|no| batter
  gateOpen -->|yes| pourIn --> switchAtk --> seek
```

### Targeting
- Nearest visible enemy; may switch mid-fight if another becomes closer (no lock).
  Attacker `LockedTarget` writes are **change-gated** (same UUID does not re-mark every tick) to avoid head jolting.
- Attackers: effectively unlimited view — always seek until the siege ends.
- Defenders: finite LOS detection to start a fight; swarm uses hybrid Beacon rally (§5).

### Engage / lock-on (discipline split)
- **Melee:** once a defender is **accessible** (no blocking gate) **and within
  `siegeEngageRange`** (default 3, matching NPC `AttackDistance`), Java writes
  `LockedTarget` and vanilla combat takes over. A live closed gate is never
  accessible — Euclid through the door is not a swing. After the gate drops,
  issue seek; batter only if the motion controller reports `ABORTED` / `BLOCKED`
  or sustained throttle, or on `gate-batter-stalled`: an attacker outside the footprint that has
  made no assault progress for 12 s while a live gate stands (sticky once chosen). Everything outside the engage band stays on the ATTACK
  march (`CROrderSeek`, pathfinder) — locking at `CombatBehaviorDistance` (5) sat on leftover
  ranged `DesiredAttackDistanceRange` (base roles: archer 5-8.5, mage 4-6.5, inside their 9 and 7
  block shot ranges so a field archer stands where it can shoot instead of waiting beyond range for the
  enemy to close; `*SiegeAttack` archer 0-9, mage 0-7) and flickered Combat vs order-seek.
   A melee defender or an existing living lock uses the hand-off band (default 5);
   a new ranged defender uses the acquire band (default 3). Both also require
   3D proximity and a clear eye-level world ray: a nearby defender across a solid
   wall/door is not a melee target, even if another perimeter gap exists.
   Release is hysteretic: an engaged attacker keeps its target until the defender exceeds
  `siegeMeleeHandoffRange` (default 5, matching `CombatBehaviorDistance`), so a moving defender does
  not thrash the role. Do not clear `LockedTarget` solely because Euclidean distance exceeds 3 while
  the defender is still inside the release band. While engaged, stop rewriting ATTACK huddle
  waypoints (order-seek fights Chase). Defender huddle retarget is the 250 ms intercept, not
   per-frame.

   While gate-battering, melee intent belongs to the battering service, not a
   vanilla lock rediscovered through the door. The director explicitly releases
   battering when it finds a reachable enemy. Each melee animation schedules one
   delayed contact hit; later swings cannot overwrite an unfinished deadline.
   Temporary movement out of contact postpones consumption, not the deadline;
   changing gates discards the old pending hit. Gate accounting persists HP and
   breach immediately. With `SiegeCombatDebugLog`, `GateBatter/melee-contact` rows
   report the gate identity, deadline and authoritative before/after HP.

  **Keep the release cap at `CombatBehaviorDistance`.** `Combat.Chase` uses
  `Component_Instruction_CR_Chase`, which writes `LastSeen` **without** a
  `LineOfSight` filter, so Chase can still walk after a real ENGAGE. The cap of 5
  remains so lock-on does not sit on leftover ranged `DesiredAttackDistanceRange`
  and flicker Combat vs order-seek. Footprint membership is **not** a usable
  proxy for "close enough": an indented gate leaves the footprint AABB extending
  several blocks past the wall.
- **Ranged:** lock-on only inside the **horizontal** weapon cap (`siegeRangedEngageRange` /
  mage range) **and** eye-to-eye `EntityShotLos` (world ray; gate doors block). Do not use
  3D/hypotenuse as the range gate — a wall shot with horiz ≤ cap is legal even when
  Euclidean distance exceeds `AttackDistance`. On level ground a clear flight corridor
  engages in place. When the target's feet are at least a block below the shooter, the
  archer is firing down over a wall they are standing on: walk half a block toward the
  enemy past first sight before locking, so the arrow clears the lip instead of clipping
  it. That step is toward the enemy, not a firing-lane stand under their feet. A blocked
  corridor still searches for a firing lane.
  The moment an individual ranged attacker enters horizontal weapon range of **any** living
  defender, that attacker permanently leaves the march blob for the current order; blocked
  masonry or slit beams do not delay release. No world-ray LOS → firing-lane search (below).
  A ranged unit that finds no firing lane for `SiegeRangedLaneGiveUpMs`
  (default 12 s) takes `GATE_BATTER` while a closed gate blocks the way, or walks in
  through the open gate or breach toward the centre (decks are open on their inner side)
  and searches again once inside; either way it switches back to firing as soon as a
  defender becomes shootable. On ENGAGE, drop `GATE_BATTER` / `SIEGE_SEEK` / `ATTACK` so order-seek does not
  own the body (`CROrderSeek` has no Continue and would skip Combat).
  Director still tracks the unit via CCT. Ranged may take `*SiegeAttack` while the
  gate is still up. Resume the lane search when no shot-ready defender remains.
  Garrison slit guards use a fixed engage range (`GameConfig.GARRISON_GUARD_ENGAGE_RANGE`, 13)
  whatever their kind, and any ranged shooter standing above its target stretches the cap by
  `siegeWeaponEngageRange`'s elevation bonus: +1 block per full block above (mage scaled 7/9);
  level ground or shooting uphill adds nothing. High ground also hits harder: every unit
  projectile hit gains `RangedHeightDamagePerBlock` (default +3%) per full block the shooter's
  feet stand above the target's, capped at `RangedHeightDamageMax` (default +30%)
  (`GameConfig.elevationDamage`, applied in `PiercingProjectileSystem`). It is the shooter's own
  height, not an aura: a Tower's taller deck earns it, and so does a hill.
  `*SiegeAttack` `ViewRange` is 0.01 (Java owns targeting): Idle/Alerted enter
  `Combat.Message` on `CRCombatTarget` or `CRRangedShotReady`, not
  vanilla `Target` (that sensor never matches at ViewRange 0.01).

### Vanilla state suppression (`TemplateClanUnit`)
Java owns target selection and leashing for clan units, so the template forces `Search`,
`Investigate`, **and `ReturnHome`** back to `Idle`. Leaving `ReturnHome` live let siege attackers
walk away mid-assault and silently full-heal (its fall-through runs `SetStat Health 1000000`).

### Gate-breach priority (walled nodes)
1. Kill all **accessible** units first (discipline-dependent):
   - **Melee:** no live gate (then seek; batter on `NavState` abort/throttle).
   - **Ranged:** horizontal weapon cap **and** `EntityShotLos` (world ray). Wall-top
    units with a sight line are accessible while the gate is closed.
2. Then batter the gate (`GATE_BATTER` order while on `*TravelField`).
   - Melee may batter while unreachable wall defenders still live.
   - Ranged search for a firing lane through slits/embrasures first; after
     `SiegeRangedLaneGiveUpMs` with no lane they batter a closed gate (or walk in through an
     open one), and resume firing the moment a shot opens.

Open perimeter / no gate: skip breach, push straight in. Multi-gate: each
attacker picks the nearest accessible gate independently.

Do **not** treat “enemy within Euclidean engage range through a closed gate”
as accessible — that stalls melee on the wrong side of the door.

### Ranged notes
- Projectiles phase through allies and only hit enemies — no ally-LOS strafe.
- Range cap is **horizontal**. Raising vanilla `AttackDistance` would extend flat-ground
  reach (3D == horiz on a plane); do not.
- Shot LoS is `EntityShotLos` (eye-to-eye world ray). `PositionCache.hasLineOfSight` is
  ViewRange-gated (`*TravelField` 0.01) and is not used for engage.
- **Fire is Java-owned** for every archer and mage role (`JavaRangedFire` on `Archer`,
  `Mage`, and their `*SiegeAttack` / `*SiegeDefend` variants). `RangedCombatFire` queues
  `SiegeArcher_Bow_Shoot` / `SiegeMage_Cast_Shoot` the same way gate batter queues its root
  interaction. The system that owns the unit's target calls it each tick: the siege director
  for siege attackers and defenders, `FieldCombatTargetSystem` for field battles, and
  `ClanUnitCombatTargetSystem` for guards. Vanilla `ActionAttack` is disabled on all of them:
  it never queues the shot chain (`Combat.Chase` has no Continue, and Attack dies in aiming /
  `AvoidFriendlyFire`), which left field and guard archers silent until 2026-10-10.
  Cadence: `siegeGateRangedAttackIntervalMs`, per shooter, shared by all three systems.
  The arrow/bolt leaves on the clip's release frame (frame 60 of `Shoot` / `Cast_Summon`):
  launch `RunTime` = 1 s / clip `Speed`. Change both together.
- Shot-ready: hold post. Do not `Combat.Chase` / `MaintainDistance` off a wall.
  Nav fail + lock but no shot: `CRRangedNavHold` (hold post). Melee still Chases
  through walls via `Component_Instruction_CR_Chase`.
- Open field: same hold-and-shoot once inside the horizontal cap. Do not leave
  leftover `ATTACK` order-seek running after ENGAGE.
- **Firing-lane search (no batter fallback):** a ranged attacker with living but unshootable
  defenders samples several full-circle rings around **every** defender, resolves each stand to
  nearby walkable ground, and walks to the nearest stand that passes range, ballistic reach,
  `EntityShotLos`, and the corridor probe. Search work is paged across bounded probe
  batches; failed A* stands are retired temporarily instead of being chosen repeatedly.
  **Cover is physical and reciprocal:** sight lines and projectiles test each block's real
  collision boxes (`BlockGeometry`), and shots leave from the shooter's eye height. A slit,
  embrasure or crenel protects exactly as much as its solid parts cover; a defender visible
  through a gap can be shot back through the same gap. Slit beams are ordinary solid blocks
  with real gaps (no one-way exception), and launch spread can still clip the edge of a gap.
  Candidates re-sample on an interval as the body repositions. After
  `SiegeRangedLaneGiveUpMs` (default 12 s) with no lane, the unit batters a closed gate in the
  way, or with the gate open walks in toward the centre and searches again from inside; it
  resumes firing as soon as a shot opens. The gate standoff pass skips lane-owned units so it cannot
  re-pin them mid-manoeuvre.
- **Defender lock re-acquire:** vanilla spotting owns the initial defender lock, but when the
  locked attacker slides out of the weapon cap or behind masonry, Java re-locks the nearest
  attacker the shot chain still validates (~1 s throttle). `RangedDiag` `trace`/`lockedDist`
  diagnose the locked target (the shot the fire path takes), not the nearest opponent.

---

### Who can hurt whom

`ClanUnitDamageBoostHandler` decides unit-on-unit damage with `ClanEngagementRules`
and cancels friendly fire itself. It cannot revive a hit the engine already
cancelled, so unit roles list only `Player` in `DisableDamageGroups` (players never
hurt units). Never add `Self`: it cancels every same-role hit, enemy clans
included, so mirror fights such as warrior against warrior deal no damage.

### Realm speed

Realm speed changes how many hits a fight takes, not how fast units swing or shoot, and
not how much a hit deals. Damage and healing stay as authored at every speed, so the
numbers players see never change; health scales instead.

- Clan unit, gate, and spawner livestock max health is multiplied by
  `RealmSpeed.combatHealthMultiplier`: speed 1 has 30x the authored health, speed 30 has
  it as authored, and speed 3600 has 1/120. There is no floor on units, so very fast
  realms one-shot.
- Units carry one multiplicative max-health modifier: the Armory bonus times the realm scale
  (Hytale adds multiplicative modifiers together, so the two cannot be separate). The only
  other is the additive Squire modifier (`ContestedRealmsSquireHealth`) carrying Brute crystal HP.
  `ClanUnitHealthSystem` gives units from older saves the realm scale and keeps their
  health fraction.
- Gate HP is a whole number, at least 1: the authored HP for the gate's level times the
  realm scale. A gate saves the max its HP was measured against. When it loads against a
  different max (older saves recorded the authored max), it keeps the same fraction.
- Swing intervals, melee hit delays, the ranged volley stagger, and ranged fire
  cadence use their config values at every speed.
- No clan unit blocks (`BlockProbability` 0 on every combat role).
- Non-combat siege timers (rally interval, banner-claim timeout), target practice, and
  march squad spacing still stretch with `RealmSpeed.classicDuration`.

Speed 1 is Medium, the default for new realms and the speed every authored duration is written
for; Slow is 2/3 and Fast is 2 (speeds may be fractional). A realm whose end follows its speed
lasts 30 days ÷ speed (45 days Slow, 30 Medium, 15 Fast).

Realm speeds are per category (`RealmSpeedProfile`): a base speed plus optional pins for
Infrastructure (construction, upgrades, tier-ups, cooldowns), Movement (open-field unit and
caravan pace; march spacing follows Movement), Combat health (the multiplier above),
Training (unit and caravan training), Economy (resource respawn, tree regrowth, and harvest
block damage), and Siege timers (rally and banner waits). A blank category follows the base
speed; the Ledger create panel and Edit Realm set the pins, and old saves read as fully synced.
Mid-realm edits apply immediately. Movement and combat health already follow the live pace.
Infrastructure, training, economy, and siege timers also rescale the time still left on work
that has started: upgrades, training queues, repairs, regrowth cooldowns, and siege grace.
Construction, roads, and bridges already measure work against the current infrastructure
speed. A faster speed shortens what is left; a slower speed stretches it. Time already spent
stays spent.

## 5. Defender combat decision

```mermaid
flowchart TD
  idle[GuardStanceAtPreSiegePos]
  spot{ViewRange 12/20 + LOS?}
  engage[Vanilla LockedTarget]
  shout[Beacon CR_EnemySpotted hop 8]
  apply{Idle + queued enemy dist <= 20?}
  allyEngage[Java LockedTarget + Alerted]
  stop[ChainStops: no more Idle allies in hop / cap]
  postWin{SiegeEndedDefendersWin?}
  reset[ReturnExactPreSiegePos normalSpeed]

  idle --> spot
  spot -->|no| idle
  spot -->|yes| engage --> shout
  shout --> apply
  apply -->|yes| allyEngage --> shout
  apply -->|no| stop
  allyEngage --> postWin
  engage --> postWin
  postWin -->|yes| reset
  postWin -->|no| spot
```

### Idle vs players (ghost)

Applies to **any idle clan unit**, not only siege defenders: no travel
order, no combat target, not an active siege participant.

**Reference:** creative-mode player vs idle unit. The unit does not spin, walk on
the spot, look-at, or jitter — the player is treated as if absent.

Creative gets this for free: `PositionCache.IS_VALID_PLAYER` drops creative
players from the NPC player list entirely, so separation and avoidance never see
them. Survival players are always in that list, so the mod has to neutralise the
result instead.

- No personal-space push, path-around, or separation shuffle against the player.
- No look-at, turn, or shuffle when the player stands nearby or walks through.
- Clan units never carry the `Invulnerable` marker (toggling it outside battles
  left units unhittable by enemies). `ClanUnitInvulnerabilitySystem` only strips
  markers left on older saves; player hits are cancelled by
  `PlayerDamageKnockbackGuardHandler` instead.

**Not** covered: the unit keeps its collision body, so a player still bumps into
it rather than walking through. The only engine flag that removes the body,
`Intangible`, also makes `DamageSystems` cancel every incoming damage event,
which would make idle units invulnerable to enemy clan units. Inert-but-solid is
the deliberate trade.

Hold post and facing as if the player were not there. Suppress vanilla
`TemplateClanUnit` player lock / proximity steering. Do **not** teleport the
unit to restore the post — that is a bug, not a hold. Small facing/position
jitter may be corrected; a unit that has legitimately moved (travel arrived, siege ended)
re-anchors **in place** and stays there.

Exceptions (player is solid / real again): an active travel order or combat against enemy clan
units.

### Group alert (LOS spot + hybrid Beacon rally)

Goal: defenders fight as a **group**, not get picked off one-by-one by attackers
just outside most of the group’s solo detection.

**1. Spot (`*SiegeDefend` `ViewRange` 12 melee / 20 ranged + LOS).** Vanilla detection writes
`LockedTarget` when an attacker is in view with line of sight.
`AbsoluteDetectionRange` 3 is a “someone is on me” backstop. `HearingRange`
stays `0.01`. (The old `NPCDetectionPlayerLODRange` override was removed: 0.7.1's
detection component rejects it and every unit role failed to load.) Java does not pick
defender targets; `ClanUnitCombatTargetSystem` skips siege defenders without
clearing `LockedTarget`.

**Hit while idle.** Any clan unit that is Idle with no order and is hit fights back
when it can see the attacker within its `AlertedRange` (256 on the siege roles and
Archer/Mage, 0.01 on the other base roles, which leave targets to Java). It enters
`Combat.Message`, so a defender hit from beyond its `ViewRange` also shouts. An
attacker it cannot see is ignored.

**2. Shout (JSON hop 8).** An engaged defender posts `CR_EnemySpotted` with
`SendTargetSlot: LockedTarget` and `TargetGroups: ["Siege_Defender"]`. Action
`Range` 8 is shouter-to-ally. Attackers keep `RallyTargetGroups: []` (silent).

**3. Apply (Java, enemy cap 20).** The role's `CR_EnemySpotted` Beacon sensor only
keeps the mailbox slot (no target, no state change), so the rally is applied once.
`SiegeCombatSystem` copies a queued mailbox target
into `LockedTarget` and forces `Alerted` when the defender is still Idle and
3D dist to the **queued enemy** is ≤ 20. Skip Alerted/Combat (already in the
fight). SensorBeacon `Range` is listener-to-enemy, not listener-to-shouter;
the cap lives on that axis in Java.

**4. Hops continue.** Newly alerted allies shout the same message. There is
**no hop cap**. The chain stops when no remaining Idle ally is both in hop
range of a shouter and within 20 of the queued enemy.

**Out-ranged ranged defenders close in.** A ranged defender with no shootable
attacker walks toward the attacker it is locked on (or the nearest within 20)
until a shot validates, then holds and fires — an archer (9) must not out-range
a mage (7) for free. Slit guards and guard-stance units keep their posts.

**No leash.** Defenders fight until the siege ends or they die. There is no
mid-fight return-to-post.

### Emergent wall behaviour (not a special case)

No wall-tile branches. Outcomes fall out of horizontal range + world-ray LOS + Beacon hop:

- A **ranged** defender with horiz ≤ cap and `EntityShotLos` to an attacker outside the
  gate self-spots (or is rallied), holds post, and fires — including while attackers
  would otherwise batter the gate. They do not Chase through a closed gate.
- A **ranged** attacker with the same shot-ready test ENGAGEs those defenders before
  battering; batter resumes when no shot-ready defender remains.
- A **melee** defender with no sight line does not self-spot. An Idle ally
  within hop 8 still joins if the queued enemy is within 20. Allies beyond that
  wait until they see the attacker themselves or a closer shout lands.

---

## 6. Personal space / soft separation (all units)

**Goal:** units feel like they have mass. Soft steering is enough — they should
repel and eventually get out of each other's way. Hard movement locks are not
required. Separation is **unit-vs-unit** only. Idle units do not separate from
players (see §5 Idle vs players).

**Primary failure mode to fix:** when Java assigns multiple units the **same
combat target**, they path to the exact same stand point and attack while
occupying each other. Separation must still push them apart in that case so
they ring the target instead of stacking.

```mermaid
flowchart TD
  move[AnyUnitMovement]
  nearAlly{TooCloseToAlly?}
  repel[SoftSeparation: steerApart]
  allow[ContinueTowardGoal]
  move --> nearAlly
  nearAlly -->|yes| repel --> allow
  nearAlly -->|no| allow
```

**Means:** vanilla `ApplySeparation` in `Push` mode (`SeparationMode: Push` on
`TemplateClanUnit`; range `SeparationDistance` 1.3, brutes 1.5 for their wider bodies,
still below the tightest parked gap so parked neighbours stand still) on **combat and travel
roles**. Push keeps pushing while a unit stands still (the old Legacy mode only steered
units that were already moving, so units stopped on one target stayed stacked) and
shrinks the gap between units attacking the same target, so they ring it — including `*TravelField` during seek and gate batter, not only
`*SiegeAttack` / `*SiegeDefend`. Gate batter and arrival huddle slots stay as
**stands**. Cross-map `MOVE`/`ATTACK`/`EXIT_NODE` is a **loose guide-blob**:
the cluster steers toward a close moving guide (centroid + smoothed-heading
lookahead `clanUnitTravelGuideLookahead`, default 2.5) with a shallow grid
(wide, ~2 rows, neighbour gap `clanUnitTravelBlobSpacingScale` × per-kind
spacing, cells sticky per unit so assignments never churn), so corners no
longer whip a dest-anchored rank into a wall-hugging line and slots stay
reachable instead of dangling ahead while the group bunches. The column marches at its **slowest member's pace**: a mounted escort walks
with the caravan it guards (mounts 1.4, foot units and caravans 1.0, each times its speed
upgrade). Stragglers sprint (`clanUnitTravelCatchupMultiplier` past
`clanUnitTravelCatchupDistance`), and while the column is strung out past that band the
front eases off, down to 60% pace at twice the band. An `ATTACK` column within 36 blocks
of its objective **gathers before it goes in**: the front crawls until the column is
compact (at most 12 s), then everyone advances together. `SIEGE_SEEK`, `GATE_BATTER`, and any unit with
a live combat target are released from the blob the moment they engage. An attacking ranged
unit is released earlier and individually as soon as any defender enters its horizontal weapon
cap, even when the current shot is blocked —
melee lock, ranged shot-ready, gate batter, siege approach, guard intercept. Field `MOVE` travel
mounts use `ApplySeparation` + `ClanMount`
flock. Brute foot units use higher `SeparationDistance` in role JSON.
`EXIT_NODE` and `MOVE` to the same dest stay one blob. Brutes use
`clanUnitTravelBruteFormationSpacing` for blob cell size. Field `MOVE` mirrors
seek onto the travel mount. Gate melee stands use the same per-kind gap.
Arrival huddle rings sit 1.45 x spacing apart per ring, so parked neighbours stand
outside each other's separation range instead of shuffling forever. Blob offsets are
handed out at the **ideal travelling gap, about twice the separation minimum**
(pairwise, so a brute keeps its wider bubble), never merely at the push limit.
**One travel pace everywhere.** Units and caravans move at the same speed on open
ground inside a settlement and out of one (`*TravelField` for every travel order):
`FieldTravelBlocksPerHour` (default 400) at realm speed 1 before speed upgrades;
mounts are 1.4× that. A settlement's streets, buildings and defences (any clan's) are
faster ground: `SettlementTravelBlocksPerSecond` (default 2) at realm speed 1. Roads
keep their bonus over open ground; the higher applies where they meet
(`RoadNetwork.groundBonusAt`, applied by `RealmUnitPaceSystem`; realm speed scales
everything). Neither bonus applies in a battle: a unit, caravan or travel mount (by its
rider) whose party is fighting or besieging, that holds or is locked onto an enemy, or
that stands inside a siege its clan takes part in moves at the plain field pace
(`NpcClanEngagementGuard`). Players get only the road bonus. Walk and run clips play at exactly the
ground speed so nothing slides: caravans by their pace, soldiers and travel mounts by
their live top speed over each clip's measured stride (`util.spawn.ClipGroundSpeeds`;
re-measure with `render-model.py anim` when a unit or mount model or walk clip
changes). Idle and attack clips play as authored. Street centre lines join the road route graph, so individual orders
and party marches follow streets (and gate exits/entries follow them to the gate)
when that is quicker; trips starting near a street consider routes from 12 blocks
instead of `RoadMinTripDistance`. Route choice and journey prices count only the
walker's own clan's streets, as pace does: another clan's streets count only as the
road on them, and a route never hops onto them, so walkers are not drawn through
foreign towns.

**Off the banner's plinth.** A unit with an order that has stood on its settlement banner's
plinth (the low base round the pole) for a few seconds is set down beside it, on the side it
is heading (`StrandedUnitRecoverySystem`): from there the engine's own short walks went
nowhere, and a warrior stood on the plinth for minutes.

### 6.1 Field battles: battle line and crowding

- **Battle line.** On fresh contact each party forms a line facing the enemy centroid
  before it charges: melee ranks in front (2 blocks apart, brutes 2.6, at most 8 per rank,
  alternate ranks staggered), archers and mages 4 blocks behind the last melee rank.
  Members take the slot on their own side of the line, so nobody crosses a neighbour.
  The deploy ends when everyone has stood on their slot for 0.6 s, an enemy comes within
  6 blocks, or 4 s (realm-scaled) pass. Melee hold until it ends; ranged that already
  stand in line may shoot an enemy in weapon range. Restored battles skip the deploy.
- **Crowding.** Target choice adds a crowding cost for melee: a third attacker on one
  enemy costs 1.5 blocks, a fourth 10 blocks (plus 4 per extra), so spare melee pick the
  next enemy instead of mobbing the front one. Front units claim targets first.
- **After the fight.** A party that holds the field walks its survivors into a loose
  camp around their centre instead of freezing where each one stood.
- Short battlefield steps (deploy, camp, Squire rear stand) never mount up.

---

## 7. Post-siege (attackers win)

- **Banner walk speed:** `CLAIM_BANNER` walks at the same field pace as any
  other travel (faster on the settlement's streets, buildings and defences).
- **Outpost:** ownership flips to the capturing clan; its buildings and paid
  upgrades change owner in their current (possibly damaged) state. Winners settle
  at the new hub.
- **Stronghold:** on capture the stronghold is removed at once with all its
  buildings and fortifications. Nothing is refunded and nothing moves; the defeated
  clan keeps its outposts and must place a new stronghold (no recreate cooldown).
  It cannot found new outposts until it has one. NPC clans re-found theirs
  automatically, away from the lost site and the clan that took it
  ([NPC clan AI](npc-clan-ai.md)).
  - **Guards:** living fortification guards become ordinary units and fall back
    with the other survivors; no post is rebuilt for free.
  - **Training:** queued training inside the lost settlement is refunded, as for
    an owner demolition.
  - **Blocked removal:** if a settlement operation holds the stronghold, removal
    retries every minute (and on startup) until it succeeds. Until then the
    stronghold stays conquered: nothing can be built there and it cannot be
    besieged again.
  - **Plunder:** the conqueror takes `conquestPlunderRatio` (default 100%) of the
    defeated clan's stored resources; what its own storage cannot hold is lost.
- **Outpost garrison:** node-bound paid guards on a captured outpost surrender. They
  stop fighting, are recorded as defeated, and are not handed to the winner or
  replaced for free; restaffing costs normal recruitment. Both clans are told how
  many surrendered.
- **Mobile survivors** of the defeated clan are not deleted or converted. Units
  bound to a lost outpost walk to the clan's nearest remaining settlement; units
  bound to a lost stronghold walk to the nearest outpost (or stay put if there is
  none). They keep their health, and
  units in a party keep their orders and membership.

---

## 8. Gate breaching

The gate is a block structure (`GateT1`–`GateT4` door blocks, `GateDoorService`), not an NPC.
There is **no** `*SiegeBatter` NPC role. Attackers stay on `*TravelField` with a
`GATE_BATTER` order; Java (`SiegeCombatSystem` / gate services) applies gate HP
on melee swing contact and on gate-projectile impact, and drives face/anim as
needed.

- Gate HP = `siegeGateBaseHealth + siegeGateHealthPerLevel * (tier - 1)`
  (tier 1 = base only).
- **Door face:** aim/contact geometry comes from the door block's rotated closed-door
  hitbox (`Server/Item/Block/Hitboxes/Territory/Gate.json`), so the current 7-wide x
  5-high panel drives every targeting span. Resizing the gate asset updates ranged
  scatter, melee strike spots, projectile damage credit, and the health-label hover box
  without Java changes.
- **Melee:** damage on swing **impact** (golem prepare 0.733s / warrior sword
  prepare 0.35s, scaled by gate-swing Speed 0.6). Cadence
  `siegeGateMeleeAttackIntervalMs` / `siegeGateBruteAttackIntervalMs`. Per-hit =
  kind damage value as authored; realm speed scales gate HP (see Realm speed in section 4). Warrior hit SFX `SFX_T1_Impact_Blunt`; brute
  `SFX_Mace_T2_Impact`. Each melee unit owns one stable, equally spaced spot on the
  door face (slot fan packed closer as more melee units join, clamped to the door
  width; packed gap `SiegeGateMeleeSpacingShrink` 0.9 x formation spacing, so warriors
  1.35 and brutes 1.8 apart, never inside push separation). Only as many melee as fit
  across the door at that gap take a spot (7-wide door: 5 warriors or 3 brutes, from `GateDoorService.meleeFrontCapacity` on the live half-width); the rest
  wait in staggered ranks 2.4 blocks further out, beyond damage range and without
  swinging, and step up the moment a spot frees. Each spot sits at its kind's strike height: `SiegeGateWarriorStrikeHeight` /
  `SiegeGateBruteStrikeHeight` above the opening base. The stand, the vanilla
  `CRGateCombatTarget` hold target (door base beside the spot), and the swing
  contact all share that lateral, and Java re-asserts the head aim at the spot.
- **Ranged:** damage when the arrow/bolt rests anywhere on the door hitbox (within
  `GATE_PROJECTILE_CREDIT_MARGIN`). Each shot rerolls a ballistic aim point inside the
  **middle 4-wide x 2-high band** of the 6-wide door face and head-aims there; an off-center
  point with no LoS (oblique stand vs the frame) falls back to the face centre. Shoot
  cadence remains `siegeGateRangedBatterIntervalMs`.
- Hit chips: vanilla `Block_Hit_Wood` tinted with the door's `ParticleColor`
  (wood brown T1–T2, pale/dark stone T3–T4).
- Crack overlay: `UpdateBlockDamage` mapped to remaining HP (wood T1–T2,
  stone T3–T4). Stays at max cracks while busted open; clears when the gate
  closes after the siege.
- Health display: a particle health bar (`GateHealthBarSystem`) drawn upright over each
  damaged siege or post-siege breached gate, centred 8 blocks above the opening base
  (`GateDoorService.healthBarPosition`). There is no dummy NPC or nameplate any more;
  `GateHealthLabelSystem` only removes legacy labels left on older saves.
- On HP 0: gate opens; units stop battering and pour in **in waves**: the centre spot
  first, each flank step 0.3 s later, waiting ranks 1.2 s per rank, ranged after 1.5 s,
  instead of every batterer pathing at one gap together; role swap to
  `*SiegeAttack` when a defender is reachable.
- Batter spacing: soft separation + multi-block gate geometry. Ranged units use one
  2D fire-region pack: LoS-clear cells in damage range, filled from the front,
  neighbour gap lerping from `SiegeGateRangedMaxSpacing` (few units) down to
  `SiegeGateRangedMinSpacing` (packed at `SiegeGateRangedPackCount`). If a back
  row would sit out of range, the whole line steps closer to the door. Hold and
  shoot from a valid current cell; never walk backward to a deeper stand. As more
  arrive, holders shuffle inward or forward.

Per-kind batter stand ranges (config): `SiegeGateWarriorBatterRange`,
`SiegeGateBruteBatterRange`, `SiegeGateArcherBatterRange`,
`SiegeGateMageBatterRange`.

---

## 9. Config reference

| Field | Desired / default | Purpose |
|-------|-------------------|---------|
| `*SiegeDefend` `ViewRange` | **12** Warrior/Brute, **20** Archer/Mage | LOS-gated solo spot (vanilla detection) |
| `*SiegeDefend` `AbsoluteDetectionRange` | **3** | Backstop when someone is already on the defender |
| `CR_EnemySpotted` hop `Range` | **8** | Shouter-to-ally Beacon shout (JSON) |
| Rally enemy cap | **20** | Java apply: Idle + dist to queued enemy |
| `siegeTickIntervalMs` | 250 ms | Siege system tick |
| `siegeRangedEngageRange` | 9.0 | Archer **horizontal** shooting / Java lock-on cap (not 3D) |
| Mage shoot range | **lower than archer** (e.g. 7) | Mage **horizontal** cap; keep distinct from archer |
| `siegeEngageRange` | 3.0 | Melee swing/stand reach (NPC `AttackDistance`) and Java lock-on acquire |
| `SiegeRangedLaneGiveUpMs` | 12000 ms | Ranged attacker with no firing lane this long batters a closed gate, or walks in through an open one |
| `siegeMeleeHandoffRange` | 5.0 | Melee lock release cap (NPC `CombatBehaviorDistance`) |
| `SiegeGateWarriorBatterRange` | 1.4 | Warrior gate stand / damage range |
| `SiegeGateBruteBatterRange` | 2.2 | Brute gate stand / damage range |
| `SiegeGateArcherBatterRange` | ~9.0 | Archer gate stand / damage range |
| `SiegeGateMageBatterRange` | ~7.0 | Mage gate stand / damage range |
| `SiegeGateWarriorStrikeHeight` | 1.6 | Warrior melee spot height above the opening base (model 1.85) |
| `SiegeGateBruteStrikeHeight` | 2.4 | Brute melee spot height above the opening base (golem 2.7) |
| `SiegeGateMeleeSpacingShrink` | 0.9 | Tightest melee spot gap as a fraction of per-kind formation spacing |
| `SiegeGateMeleePackCount` | 6 | Melee count at which spots reach the tightest gap |
| `SiegeGateRangedMinSpacing` | 1.5 | Tightest gap on a packed ranged fire line |
| `SiegeGateRangedMaxSpacing` | 2.8 | Gap when only a few ranged units batter |
| `SiegeGateRangedPackCount` | 8 | Count at which spacing hits min; more units pack closer / add a ring |
| `siegeGateDamageWarrior` | 1 | Warrior gate damage per melee hit |
| `siegeGateDamageArcher` | 1 | Archer gate damage per arrow impact |
| `siegeGateDamageMage` | 1 | Mage gate damage per bolt impact |
| `siegeGateDamageBrute` | 5 | Brute gate damage per melee hit |
| `siegeGateMeleeAttackIntervalMs` | 2250 ms | Warrior melee swing cadence |
| `siegeGateBruteAttackIntervalMs` | 4500 ms | Brute swing cadence (longer than the slower Speed 0.6 clip so it finishes) |
| `siegeGateMeleeHitDelayMs` | 585 ms | Warrior delay from swing start to gate impact |
| `siegeGateBruteHitDelayMs` | 1223 ms | Brute delay from swing start to gate impact |
| `siegeGateRangedBatterIntervalMs` | 4500 ms | Archer/mage gate shot cadence |
| `siegeGateRangedAttackIntervalMs` | 4500 ms | Archer/mage field and guard shot cadence |
| Clan unit `AttackPauseRange` | 3.544-4.331 s | Field melee swing cadence (role template) |
| `siegeGateBaseHealth` | 400 | Gate base HP |
| `siegeGateHealthPerLevel` | 300 | Gate HP added per tier above 1 |
| `siegeAttackerParticipationMargin` | 16.0 | "Near" threshold for siege start |
| `StrongholdSiegeGraceMs` | 172800000 ms (2 speed-1 days) | Founding protection, over the Siege timers speed; 0 = off |
| `SiegeLapseMs` | 600000 ms at speed 30 | No attacker present this long ends the siege; scaled by movement speed; 0 = off |
| `SiegeLapseMinMs` | 300000 ms | Real-time floor on the lapse |
| `ObjectiveCaptureMinHoldMs` | 10000 ms | Real-time floor on the banner hold |
| `clanUnitTravelFormationSpacing` | 1.5 | Blob cell size (non-brute); mixed squads use the max |
| `clanUnitTravelBruteFormationSpacing` | 2 | Brute blob cell size; mixed squads use the max |
| `clanUnitTravelCatchupMultiplier` | 1.3 | Straggler sprint multiplier past catch-up distance |
| `clanUnitTravelCatchupDistance` | 6.0 | Blocks behind the front before the sprint applies |
| `clanUnitTravelGuideLookahead` | 2.5 | Blocks ahead of the centroid the blob guide advances; keep small so slots stay reachable |
| `clanUnitTravelBlobSpacingScale` | 1.6 | Blob ring neighbour gap × formation spacing; keep above separation range or neighbours jiggle |
| `clanUnitTravelBlobJitter` | 1.0 | Organic roughness on march slots, ±0.45 lateral / ±0.35 forward at 1.0 (0 = parade ground) |
| `clanUnitTravelFunnelDistance` | 8 | Spatial cluster join floor (with 32). Unused for dest plant |
| `UnitOrders` `MoveBasePerUnit` | 1.0 | Flat crop cost per unit per order (see §11) |
| `UnitOrders` `MoveCropsPerBlock` | 0.02 | Crop cost per unit per horizontal block (see §11) |
| `UnitOrders` `AttackMultiplier` | 1.5 | Attack cost × vs passive moves (see §11) |
| `UnitOrders` `StrongholdAttackMultiplier` | 1.5 | Extra × on attacks vs strongholds (see §11) |
| `UnitOrders` `CaravanCostMultiplier` | 0.25 | Caravan cost × vs combat units (see §11) |

**Removed from vision:** Euclidean `combatAlertRadius`,
`combatAlertPathBudget` / `combatAlertSecondaryPathBudget` /
`combatAlertYellRadius`, `siegeDefenderDetectRange` / `siegeDefenderLeashRadius`,
`defenderEngageRange`, `attackerLeashRange`, `siegeAttackerAcquireRange`,
`siegeMarchCombatEngageRange`, and mid-siege leash-return. Defender spotting is
JSON `ViewRange` (12 Warrior/Brute, 20 Archer/Mage); rally hop 8 is JSON. Shout is JSON,
apply is Java; the role's Beacon sensor only keeps the mailbox slot. Guard leash stays `defenderLeashRange`.

Movement/animation speeds are role-driven, not numeric config fields.

---

## 10. Architecture

`SiegeCombatSystem` is the director. Each 250 ms tick chooses
`{SEEK | BATTER | ENGAGE}` per attacker and writes the travel order and
(on ENGAGE) `LockedTarget` in one pass. Per-frame work is only gate face/swing
(`GateBatterService`) because vanilla overwrites rotation and anim each frame.

| Intent | Order | LockedTarget | Role |
|--------|-------|--------------|------|
| SEEK | `ATTACK` | clear | `*TravelField` |
| BATTER | `GATE_BATTER` | clear | `*TravelField` |
| ENGAGE | drop `ATTACK` / `SIEGE_SEEK` | set (change-gated) | `*SiegeAttack` |

`ClanUnitTravelPhaseRoleSystem` maps that intent: defender of a node with
`attackersNear` → `*SiegeDefend`; `GATE_BATTER` → travel; valid `LockedTarget`
→ `*SiegeAttack`; otherwise `PhaseProfile.forOrder`.

| Spec section | Roles / assets | Java |
|--------------|----------------|------|
| §3 Travel phases | `*TravelField` (the `*TravelNode` roles are no longer assigned) | `ClanUnitTravelPhaseRoleSystem`, `UnitTravelArrivalSystem` |
| §4 Targeting / batter | `*SiegeAttack` + `TravelField` for batter | `SiegeCombatSystem` (seek / batter / engage), `GateBatterService` |
| §5 Defender swarm | `*SiegeDefend` (ViewRange 12 melee / 20 ranged + LOS) | JSON `CR_EnemySpotted` hop 8; Java apply Idle + queued enemy ≤ 20; no leash |
| §5 Idle vs players | idle / guard roles | Idle units inert to players: no separation push, spin, or jitter; cancelled hits have no SFX/VFX. Still solid (collision body kept) |
| §6 Soft separation | `ApplySeparation: true` on travel + combat roles | — |
| §8 Gate HP | `*TravelField` + `GATE_BATTER` | Gate batter / HP service |
| §2 Win/loss | — | Siege outcome service |
| §11 March costs | map context menu | `PartyService` siege/journey quote + charge |

Shared NPC instruction base: `TemplateClanUnit`.

---

## 11. March costs (unit orders)

Sending a party to attack (`cr partyattacknode`) or journey costs **crops**
from the clan stockpile, charged once at order time in `PartyService.issueSiege`
/ `issueJourney` (players) or their `...ForClan` twins (NPC clans), measured from
each member's live position.

- **Per unit, per source:** each unit pays from its own source node to the
  target: `MoveBasePerUnit + MoveCropsPerBlock × horizontal blocks` (node-anchor
  distance, same convention as `NodeService.horizontalDistanceSquared`).
  Journeys instead measure travel time in off-road block equivalents
  (`RoadNetwork.travelEquivalent`), so routes along roads and the clan's own
  streets cost less (another clan's streets do not).
- **Attacks pay `AttackMultiplier` ×** the move price. Passive moves between a
  clan's own nodes pay the base price.
- **Stronghold attacks pay `StrongholdAttackMultiplier` × again** — winners
  originally covered a return trip home; winners now stand down where the
  stronghold fell instead. Outpost winners stay to hold the banner: no double.
- **Caravans pay `CaravanCostMultiplier` ×.** Re-orders of loose units within
  the same node are free; party orders always pay.
- **Can't afford: the order is refused** with a red message stating the price;
  the party stays where it is. Creative bypass pays nothing.
- **A pursuit pays per block moved** (`MoveCropsPerBlock`, caravans ×
  `CaravanCostMultiplier`) and ends when the stockpile runs dry. When it turns into
  a siege (the quarry shelters at home) it pays the full siege price above, at
  issue time like a siege order, or from clan storage mid-chase (no creative
  bypass then); see "Parties only" in §2.
- The map context menu previews the price (`(~220 crops)`, or
  `(needs ~220 crops)` when the stockpile is short).
- Tunables live in the `UnitOrders` section of `PurchaseCosts.json`
  (`config/PurchaseCostsData`), **not** `ContestedRealmsConfig`; edits need a
  restart (`PurchaseCostCatalog` installs at startup).
- The table above lists the written defaults. At load, `MoveBasePerUnit` and
  `MoveCropsPerBlock` are multiplied by the top-level `CostScale` (default 3,
  so 3 crops base and 0.06 per block); the multipliers are not scaled.

## Ambient wildlife

Realm worlds spawn small, capped groups of vanilla bird variants near players.
Players may attack these birds without a clan or harvest radius. Birds retain
vanilla health and flight behavior, but have no droplist or memory reward. They
are temporary wildlife and disappear when players leave; other vanilla NPC
spawning remains disabled in realm worlds. The menu world never spawns birds.

Realm rivers and the shore inside the land bounds and the 160-block ocean shore
limit (`RealmTemplate_Inside-Bounds`, never `Outside-Bounds` water) also spawn
capped groups of ambient fish. River fish
follow the biome's climate (cold rivers favour salmon and frostgill, warm rivers
piranha), while shore ocean water uses the vanilla reef fish at three times the
river spawn rate and cap. Fish keep vanilla health and swimming behavior, drop
nothing and leave no memory, and are removed once players move away or if they
cross outside the playable bounds.
