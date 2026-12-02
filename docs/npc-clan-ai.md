# NPC clan AI

[Interactive brain visualiser](npc-clan-brain-visualiser.html): explore the decision loop,
weighted choices and safeguards with labelled example clan data.

NPC clans have one goal, the same as players: finish the realm as high on the leaderboard as
possible. There are no build orders, phases or per-action priorities. Every decision is the
option that best improves the clan's expected finishing place.

## Decision loop (`NpcClanDirector`)

Each decision interval, per NPC clan:

1. **Upkeep** that can only help: gatherer jobs, caravan hauling, disbanding returned parties,
   calling off siege marches that never arrived, reinforcing a besieged node when its defence is
   outmatched, and re-founding the stronghold after it was conquered and removed. Like players, NPC clans only move units between settlements as
   parties: attacks, reinforcements and caravan runs each form a party at the source settlement.
2. **Snapshot** (`NpcClanSnapshot`): every clan's score, income rate, nodes and army; the clan's
   own economy as an `NpcClanEconomy.State`, legal settlement-based raid members and FIFO
   training completion times. Queued troops affect future purchases, never today's dispatch.
   A settlement a rival party is besieging, or that one stands within 64 blocks of, is defended
   whatever the odds: its units, and those of the clan's settlements within 128 blocks of it, are
   not sent raiding. Only units too far away to help may still strike back
   (`NpcClanRaidPlan.keepsHome`).
3. **Options** (`NpcClanOptionGenerator`): every legal thing the clan could buy or order, each
   described only by its effect: price, delay until it works, and possible outcomes for the
   clan's and rivals' final scores. Unlocks (a building, tier, street or Town Hall level) are
   worth the best thing they enable.
4. **Value** (`NpcClanOutlook`): project every clan's final score, turn the projections into a
   finishing-place distribution (`NpcClanPlacement`) weighted by warchest payouts, and measure
   how much each option moves it. Spending is charged as delay to the clan's best goal.
5. **Pick**: weighted random among the best few, shaped by the clan's `NpcClanTemperament`
   (adventurousness, risk appetite, planning horizon, judgement noise). A plan the clan is saving
   for is kept unless something clearly better appears. Failed actions are set aside briefly.
   A move that edits a settlement still saving an edit upkeep just started (a repair, free wall
   work) waits for the save instead of failing, for at most 60 s.
6. **Fund construction**: last, once per decision, the clan pays up to 4 unfinished sites from
   storage, oldest first, within its daily allowance: one batched settlement edit (one save)
   per settlement. Done last, it never holds a settlement the decision is about to change.

Placed sites keep what they still owe from every other purchase: the budget reserves it, oldest
site first, up to one realm day of the construction allowance (besieged settlements left out).
Placing is free and paid later, so without this a ring's stock went to units after its first
piece.

NPC clans never settle. Any move worth more than rounding noise
(`NpcClanMinimumOptionValue`) that delays nothing better is taken, however safe the clan's place
looks. A clan that looks set to win also plans as if every rival might turn on it together.
Weighted by its chance of finishing first, it pools the rivals' field armies into one raid
threat on its settlements and sizes its home army against them. Its projected place never
talks it into sitting on a stockpile.

A pending tier upgrade blocks only a second tier upgrade on that settlement. Streets,
buildings, training and walls carry on during the timer; the tier-up show itself
still holds the settlement while it is written.

A tier-up whose timer has run out but whose site refuses it is retried, then refunded, for
players and NPCs alike (`TierUpWaits`, `GameState.completePendingNodeTierUpgrade`). A siege,
unloaded land or a save is waited out and never counts. Worldgen rubble is simply built over
(and comes back when the structure goes). After `TierUpOccupantWaitMs` (60 s real time) of
being stuck, troops, gatherers and dropped items no longer hold it (the show builds around
them) and wall guards still up are set down. Players are always moved aside, never built over.
After `TierUpRefundAfterMs` (10 min, sieges and loading not counted) it clears props once more
and, if still refused, cancels the tier and refunds exactly what was paid (a Writ-paid tier-up
refunds nothing, and the Writ is not given back). A clan of players is told once when it is held and again when it is refunded. An
NPC clan does not buy that settlement's tier again for `NpcClanTierRefundCooldownMs` (30 min).
`cr dev clan info` shows each wait as `tierWait`.

## Income model (`NpcClanEconomy`)

Income per harvest area is the smaller of regrowing supply (surveyed blocks and livestock,
shared with overlapping rival areas) and gatherer capacity (tool hits per block from Swiftness
and Master Tools, plus Yield bonus drops). Outpost harvests only score once caravans haul them,
limited by caravan count, capacity, speed and outpost storage. A haul's length is the caravan's
trip over today's roads (the straight line unless a road saves at least `RoadMinTimeSaving`), so
any clan's roads shorten it. The model is calibrated against
the clan's observed delivered income per resource so its changes are in real score units.
The observation window warms up after boot. Outpost pickups are recorded separately from
stronghold deliveries; purchases, refunds, starter gifts and conversions are not income.
A stopped resource cannot be funded using another resource's historical production.

## Adding a mechanic

Players and NPCs must get the same benefit from a mechanic (NPC paths live on `GameState` and
`PartyService` as `...ForClan` methods and in `NpcClanActionExecutor`). To teach NPCs a new
mechanic, add an option to `NpcClanOptionGenerator` that states what it changes — usually by
editing a copy of the economy state, the defence estimate or a rival's income. Never give an
option a fixed score.

## Movement and execution

Raid scoring and execution share the legal member selection, retained home defender,
party capacity and per-member player march price. If the requested force is no longer
available, the brain must reconsider before dispatching a weaker force.
Walking units never swim, so a raid whose march from any departure settlement meets a river
with no known bridge (`RiverBridges.walkMeetsUnbridgedRiver`, rechecked every two minutes) is
offered only behind a `bridge:` step: the clan plans a bridge across the first river on that
walk, on the player's path and at the player's price, and the raid is the bridge's follow-up,
so a bridge is only built when the raid behind it is worth its timber. Planning charges
nothing; `fundConstruction` pays the bridge last (after building sites and roads) under the
same allowance, and its ready time is its build time. A clan funds one bridge at a time: while
one is going up, raids and roads cut off by a river are not offered. The site is the
shortest span found sliding up to 32 blocks along the river either side of the walk (its
banks held loaded first) and is remembered for three minutes per settlement pair; with no site
the raid is not offered. See [bridges](bridges.md).

Roads (D10) go through the player road system (see [roads](roads.md)). The brain offers a road
from the stronghold to each outpost within the length cap, one on from a linked outpost to a
farther one when that adds at most 25% to the trip, and the next level of a finished road. Each
is worth the extra income its faster caravan round trips deliver: every outpost's haul is
measured over today's roads plus the planned one, weighted by the chance its ends stay held.
So a road pays only where the outpost has supply and caravans are what limits hauling. Before
its survey a road is estimated from the straight line; once picked, the decision holds
("Surveying the road") while the player's survey runs in the background in a narrower corridor
that keeps off rival settlements and the enemy buffer. After that the road is valued on its last
surveyed route until either settlement changes shape or `NpcClanRoadSurveyRetryMs` passes, so
a route worth less than the estimate is not surveyed again every 10 minutes; a road picked on an
old route is surveyed afresh before it is laid. Its ready time is the longer of its build time
and how long the allowance needs to pay it after what sites and older roads owe. A river
refusal comes back behind a `road-bridge:` step on the bridge path above, with the road as its
follow-up. Confirming is the
player's Confirm; `fundConstruction` then pays the road after building sites under the same
allowance, and only while the clan still holds both ends. At most one new road per decision.
The caravan dispatch check prices a trip by road-aware travel, as the real charge does.

A rival stronghold still under its founding protection (D7, `SiegeProtection`) is never
offered as a raid target, since no siege can start on it, and the executor refuses a stale
attack on it before any party forms. A clan's own protected stronghold has no raid exposure
until its protection runs out (`NpcClanSnapshot.exposedInMs`), so it does not buy defence
against raids that cannot come yet. Because starting a siege ends a clan's own protection at
once, every raid it prices also pays the extra loss its protected strongholds would then face
(`graceForfeitLoss`). An intercept prices no such loss, so while the clan is protected a
chase whose caravan reaches shelter in any settlement is called off rather than becoming a
siege. A clan that re-founds while it is still besieging, or walking a won banner, gets no
protection. Seeded clans get the protection too, so a fresh NPC realm opens with
no sieges for its length (28.8 min at speed 100), unless a clan gives its own up by
attacking. A siege nobody attended for the lapse time ends: the clan's parties on it stand
down, walk home as ordinary field parties, and the target is remembered as hard.

A unit that has stayed near one spot outside settlements, in a hollow such as a cave mouth
or quarry, is lifted onto the nearest rim leaning toward its destination
(`StrandedUnitRecoverySystem`). A hollow is ground it cannot leave without climbing more
than a block or, for a clan unit (never walks off a 2-block fall), dropping more than one: a step
in a cliff face is one too. A unit lifted off a perch is set down only on ground it can walk away
from, and its idle spot moves with it only when that spot was where it was stranded. A unit
standing still three or more blocks under the walking map's ground (in a cave, which the map
cannot see) is set on the nearest surface stand.

Coming home (`NpcClanRecallMemory`, runtime only):
- **Recall backoff:** upkeep sends stranded units, loose caravans and field parties holding in
  the field home. One found stranded again and no nearer home waits `NpcClanRecallBackoffMs`
  (60 s), doubling to `NpcClanRecallBackoffMaxMs` (15 min), before the next order. Getting 16
  blocks nearer, or reaching an own settlement, starts afresh. A field party's paid journey home
  is backed off the same way and counts only when it went out.
- **Gate and hub legs:** a unit leaving through a gate (EXIT_NODE) or walking to its slot by
  the banner (ENTER_NODE) that gets no closer for `ClanUnitLegStallMs` (45 s) stops. Inside the
  settlement it serves it stays home where it stands; otherwise the trip fails like a stuck
  march. One member that could not reach its stand used to keep its whole party travelling, and
  out of raids and garrison duty, for hours. Players' units follow the same rule.
- **Already home:** a party member already inside the settlement its journey ends in walks to
  its slot by the banner, not out through the gate and back.
- **Path searches:** an NPC unit's search backoff survives a re-sent order toward the same goal
  from the same spot, so each re-send no longer pays fresh failed searches. A player's unit
  starts afresh on every new order, since the player may have cleared the way.

Workers return home before accepting new harvest jobs. Block jobs seek an adjacent ground stand rather than the block's centre;
failed journeys put the target on cooldown. Immersion selects swimming, surface buoyancy
continues while idle or replanning, and a selected bank approach hands back to walking.
Unengaged marchers can replan and leave a stalled formation without losing their order.

Gatherer job searches stay cheap:
- **Own ground only:** loaded ready crops and ore are indexed in 32-block cells
  (`NpcClanReadyResources.forEachNear`), so a search visits only the clan's own harvest discs,
  the stronghold's first and nearest cells first. It adds at most 256 ready blocks per resource
  per search; the terrain scan's reservoir still covers the whole disc. After a break only the
  ground around the patch is searched.
- **Barren ground:** a search that gives no idle gatherer a job pauses the next one, doubling
  from `NpcClanGathererAssignIntervalMs` to `NpcClanGathererIdleBackoffMaxMs` (15 s). Any job,
  more idle gatherers or a change of settlements ends the pause.
- **No stand:** a block with no ground stand at all is skipped for 5 minutes, then 10, 20 and
  40 on repeats.
- **Metrics:** the dev metrics line counts ready blocks in range for every clan in one pass.

## Balance and administration

Purchase-cost version 2 makes basic resource buildings and perimeter pieces accessible
from zero stock, prices specialists above generalists, and reduces early tier, outpost,
expansion and upgrade costs. Town Hall and Master Tool purchases have explicit costs in
the shared purchase table. Player and NPC purchases use that same table. The banner
converter returns 6/7/8/9 resources per 10 input at tiers 1/2/3/4; the brain can forecast
conversion of actual observed donor income while reserving the goal's own ingredients.

New player and NPC clans start with zero resources. Ledger operators can grant the nearest
stronghold in their current realm 50,000 of each core resource, regardless of clan type or
membership. Grants add no score, power or observed income. Existing clans retain stock.
The one-hour resource respawn setting is retained.

## Valuation and remaining limitations

Defensive risk has two parts. The first is the income lost while a captured settlement is
held, allowing for recovery after the capture rather than treating the first loss as permanent;
new outpost sites use the same recovery estimate. The second is the conquest's setback
(`NpcClanConquestSetbackWeight`, 1; 0 counts income only). A conquered stronghold loses its
tier, buildings, upgrades and walls, and the conqueror takes `ConquestPlunderRatio` of the clan's
whole stock. The brain counts the income the town's buildings and upgrades add, lost for as
long as the clan needs to earn all of that again at its income without them, plus the tier
timers (`SettlementInvestment`; streets are left out). A captured outpost passes to the captor
intact and can be retaken, so only its stock not yet hauled home counts.

Raids are priced with the same model (`NpcClanConquestLoss`, D8). Conquest takes production,
not score, so a won raid is worth the rival's setback plus what is carried off, and never more
than the rival would fear losing that settlement:
- **Rival's loss:** the settlement's share of the rival's income stops until the rival has it
  working again (the two recovery estimates above). At a stronghold, the bonus its finished
  resource buildings' upgrades add is also missing while the rival earns back its tier,
  buildings, upgrades, walls and the plunder. At an outpost, its stock counts if the rival has a
  caravan to haul it. Outposts score only once hauled home, so a rival with no caravan earns
  everything at its stronghold.
- **Our gain:** plunder (`ConquestPlunderRatio` of the rival's stock) is stock, not score. It
  counts at the share of our income our own buildings and upgrades add. A captured outpost's
  stock counts only as far as our caravans can haul it home before the end. Without Watchtower
  Intel the rival's stock is guessed with the same noise as its defence. The capture income of
  an outpost and the relief from a removed stronghold are counted as before.
- **Nothing to take:** a raid that takes nothing from anyone is not offered. So while we have no
  caravan either, a caravan-less rival's outpost beyond our gatherers' reach is never raided.

There is no repeat-raid discount and no army cap: a freshly re-founded tier-1 town has little to
lose, so it is worth little to take. Each raid's label shows what it would take off the rival.

A rival is expected to send the raids its own planner would send (`NpcClanSnapshot.hazard`):
- **Attention:** its raid rate is split across every settlement it could raid, by distance. A
  town behind the clan's own front, or far from a rival with nearer targets, gets a small share.
  A grudge (a recent raid, siege or capture on us) sets a floor.
- **Arrival and the bar:** the party must arrive (longer marches and stalled routes lower the
  odds), and an NPC rival raids only at 30% odds or better after the march, softened near the
  bar. Players are not held to the bar.
- **Reach:** rivals past raid reach (about 1,080 blocks) are left out unless they hold a grudge.
  Distance is to the nearer of the rival's settlements and its armies on the march.
- **Aggression:** a rival's recent raids, sieges and captures on any other clan raise its raid
  rate (`NpcClanAggressionWeight`, 0.5), fading like a grudge.
- **Latent squad:** besides visible armies and online players, every rival carries the smallest
  raid party, scaled by its income against ours, sent at the slow `NpcClanLatentRaidIntervalMs`
  pace. It only adds what a visible army does not already cover, and gives defenders and walls
  value before the first raid.

Gate purchases include the attacking composition penalty.
A ring counts in full only once it is sealed (closed, with or without a gate). Siege routing
walks through any gap, so an open ring's pieces only lengthen the walk, at a quarter of a sealed
piece's worth. A ring protects the town only from when it can close (the budget affords it and
its pieces are built), weighted by the odds the town survives until then; what it costs is
counted as more to lose. Its worth therefore follows how exposed the town is, how much the town
holds and how much of the realm is left. With `NpcClanDiagnosticsEnabled` on, each ring
priced logs a `wallValue` trace: its hazards open and sealed, the setback, the town's uplift and
the value.
On a sealed ring each tower or bastion adds `NpcClanTowerFortification` (0.03) to the defence
estimate beside the 20-piece cap on wall pieces (up to 12 towers); on an open ring it is one more
piece of detour. It counts for attackers' estimates too, and as a breakable section in the siege
length.
Wall purchases look ahead to completing an enclosure and adding a guard (a battlement guard
on the old kit, the first wall-walk archer on a native ring with a walkway), valued from when
that guard stands; battlement purchases look ahead to their guard upgrade. Battlements
require an adjacent gate, but NPC turrets need neither a gate nor a closed perimeter. NPCs
choose finished corner stairs away from gates, or forecast corner stairs followed by a turret
on the free corner nearest rivals.
Players retain the ability to put turrets on plain corner walls. Turret forecasts include
fortification and an elevated ranged defender, even on an open ring. Empty completed turrets
offer a posting order for an idle stronghold archer or mage, weighing the range advantage
against lost raids and mobile reinforcement strength. Posted units hold the authored interior
floor position and are excluded from raids and reinforcements. Dead units leave an empty post;
displaced surviving holders can be sent back when not engaged. Posting never creates a free unit.
Stables construction considers capacity, speed and earlier caravan production. A first home
defender looks ahead to a second, deployable troop; a first outpost looks ahead to its
Workshop/caravan delivery chain. Both forecasts include the follow-up prices and delays,
so a zero-start clan can evaluate these openings without receiving free stock or units.

These are forecasts, not a replay of combat: exact breach timing and cover effectiveness
still require live comparison. Warehouses are valuable when outpost storage limits
production or hauling; they should not be bought at every settlement. Strategy diversity
should follow terrain, threats, throughput and available resources, without a fixed build
order or forced purchase quotas. A fresh zero-start experiment is required to validate
these first-pass prices; older armies and queues distort the comparison.

NPCs weigh every building a player could raise at the settlement (Stables excepted), so
strongholds get resource buildings too; Yield counts at whichever settlement is nearest the
harvest, as in play.

A resource building (Windmill, Lumberyard, Forge, Archery Range) may stand twice at one
settlement, as players may build it (D10). Upgrade levels are shared by every copy at a
settlement and each copy keeps one line, so the rules expect one Yield copy and one Swiftness
copy, and the Master Tool needs both lines at III there:
- **Second copy:** once every copy has taken its line (bought, being bought or chosen with its
  manager), "Build a second …" is offered, valued on the line no copy holds: its first level,
  through the same model as a first building. A third copy could buy nothing and is never built.
  `NpcClanResourceBuildingCopies` (2) caps the copies; 1 keeps one of each.
- **One line per copy:** the rules count bought levels only, so they would still sell a copy a
  line another copy is buying or has chosen. NPCs never start a line another copy holds, never
  buy a level beside another copy buying that line, and never buy a second Master Tool: not
  while another copy has it or is still buying it (it unlocks only when its timer ends), and not
  two in one decision.
- **Master Tool:** a line's last level is valued with the Master Tool as its follow-up when
  another copy there already holds the other line at III.
- **Archery Range:** the model gives hunting Swiftness and the Master Bow no value, so no second
  Archery Range is built.

NPC towns have no fixed wall ring. Lots line high streets: the four corridors leaving the
plaza along the banner's axes stay clear of buildings, so the first street on each side is its
high street and the plaza is never boxed in. The gate's high street and the stair strip beside it
stay clear out to the top tier's reach (67 blocks), whichever side the gate is on; the other three
only as far as the town's streets reach at its tier (37/47/57/67 blocks), so towns stay dense and
a lot may close a side street's far end. Buildings cannot face the plaza itself, so a new town
lays a high street before its first building. Spurs then branch off any street
(`NpcClanStreets`), and a spur must add a lot.

When the clan judges walls worth their price, it walls in everything it has: the plaza, its
streets and every building (`NpcWallPlan`). The loop is the cheapest one the wall kit can draw:
- **Shape:** the eight-direction hull, pushed out so the band keeps a clear column from each
  building.
- **Grid:** cardinal lines snap to a 4-mod-8 grid and diagonals to multiples of 16; every
  piece is 8 blocks long.
- **Gate and stair:** one gate stands where a high street meets the wall. It keeps to the high
  street a gate already stands on, or the one saved on the settlement, while that loop closes.
  Otherwise the clan picks the side whose loop closes with room for the stair, then with the
  fewest pieces; an unbuilt gate only moves for a loop at least 4 pieces shorter
  (`NpcWallPlan.SIDE_SWITCH_PIECES`), and never to a high street a building crosses between the
  plaza and the gate line (a lot may cross a side street past the tier's reach), since the gate
  would open onto its back. The side is saved once the loop closes on ground all read.
  On a walkway tier the stair climbs to the gate's east end, up a strip beside the gate's street
  that lots and streets keep clear; the strip follows the saved side (south in older saves).
- **Bad ground:** the loop bends round caves, mounds, water and sharp drops (`NpcWallGround`).
  The gate also needs a doorstep its entrance can meet, as placement asks: the ground 4 blocks out
  on both sides dry, natural and all on one row; otherwise it moves down its street or to another
  high street. A site placement refused twice in a row for a lasting reason (a foundation too
  deep, a cut, an obstruction) counts as bad ground for 60 min, so the loop bends round it or the
  gate moves, instead of retrying it every few minutes. When no high street's loop can miss the
  bad ground, the plan says it cannot close: the clan is not offered the ring and does not save
  for it (`cr dev wall plan` shows `closable`).
- **Tier 1:** an Encampment builds no walls, so its plan never reads the ground. Finished plans
  are kept with the ground verdicts (60 min), so one decision plans each loop once.

New NPC towns start on dry ground: the seeder turns down a site with water or dry riverbed on
its 15x15 plaza, or on any of its four high streets out to 55 blocks, where a Village wall's
gate crosses them (`NpcSiteWater`). `NpcClanFoundingWetStreets` (0) is how many high streets may
be wet; like the harvest-ground check, the rule is dropped when the seeder runs short of sites.
Founding itself (every NPC stronghold, seeded or re-founded) also turns down a site whose Village
wall plan, its ground read, cannot close: a pond across one side of the loop left a town half
walled with no gate for good. Ground not read yet does not count against a site.
The seeder tries its candidate sites in plan order until the first clan is placed, then always
the untried site farthest from the clans placed so far, so a skipped site no longer pushes the
next clan beside a neighbour. The order is replayed from the saved attempt counter and each
clan's seed attempt, so a restart takes the same sites.

Building the ring (`NpcWallReorganiser`, `NpcClanActionExecutor.wallBatch`):
- **One edit:** the chosen ring goes down as one batched settlement edit, the path a player's
  confirmed Build Mode plan uses: moves, clearing, every new piece and leftover teardowns share
  one journal entry and one save (`npc-wall:` in the journal). Pieces are then paid and built
  side by side.
- **Only what can be built:** a missing piece is set aside when it was refused in the last 3
  minutes for a lasting reason, lies past the harvest radius, stands on unfit ground (a gate on a
  doorstep it cannot meet), or lies in another settlement's buffer. Set-aside pieces are never priced or moved onto. The ring is
  offered only when it can close (`Work.closable()`: only a stair may be set aside) and some new
  piece can be laid now.
- **Price and time:** the price is the pieces that can be built. The time is the longer of one
  piece's work and how long the construction allowance needs to pay the ring on top of what
  placed sites already owe (roads are paid after sites, so their debt does not delay it); at
  speed 100 a 1.5–1.9k ring is about half an hour of the clan's allowance. A tower is timed the
  same way.
- **On credit:** the clan may lay the ring before it holds the whole price, once the budget
  covers it by the time the allowance could spend it, unless its home guard is short. The
  unpaid part is then reserved.
- **Build order:** the gate first, then walls by angle from the nearest rival settlement,
  spreading both ways, then the stair. An open ring only lengthens the attackers' walk, so a
  short ring faces the threat. Every gate refusal is logged (`[NpcWall]`).
- **Sieges:** like players, NPCs never lay, move or pay for wall pieces on a besieged settlement.

When the town outgrows its wall, the new plan keeps the pieces still on it. Old pieces with the
same run move onto missing ones (free, as a player's Move tool) and only the rest is built.
Upkeep does this free work itself, one batch per decision: moves, clearing old pieces out of a
new piece's way (that piece waits for the next batch), and leftovers (torn down for the usual
refund). A sealed old ring stays whole until every new piece not waiting on a clear is laid and
built, and is never opened for a loop that cannot close. An open old ring's leftovers come down
at once.

Towers (D10, `NpcWallPlan.towers`, `NpcWallReorganiser.towerWork`; Town and City only, no
Watchtower):
- **Where:** first the far end of the wall piece either side of the gate (a tower on the gate's
  own end would reach into its throat and onto the stair's top), then the ring's outward
  corners, square ones before 45° turns, nearest the gate first, at most `NpcClanMaxTowers`
  (10). Never on a re-entrant corner of a loop bent round bad ground, nor where pieces meet under
  a right angle. A tower stands on a joint, on the corner square both walls' bands already hold,
  so it needs no land or ground check of its own. It faces across its corner, so a breach cuts
  from outside to inside.
- **When:** only once the ring is closed (every planned piece but the stair stands built) and its
  gate holds, off siege, one at a time: "Wall tower" is offered for the next ready site while no
  tower there is still being built. It is priced as one tower and valued through the same
  protection as the ring, so a town nobody threatens builds none.
- **Level:** a tower goes up only between walls standing at one level, since a platform's deck
  cannot ramp; a gate flank on a terrace step gets none. Placement stands a tower dropped on
  standing walls at their level, for players too (it used to be refused unless its own cheapest
  level happened to match).
- **Growth:** when the wall moves out, an old tower moves free onto a ready site of its own
  facing as old pieces move, is cleared out of a new piece's way, or comes down as a leftover
  once the new loop is whole. Lowering `NpcClanMaxTowers` takes the extra towers down the same
  way. `cr dev wall plan` lists the towers.

Finish the wall, then grow (D6, `NpcGrowthLimit`, worked out fresh each time; nothing saved):
- **Free:** a town grows as before below the first walled tier, on the older wall kit, when
  conquered, while it is not walling (no wall or gate piece, and the brain is not saving
  for its ring), or when its ring cannot close (`Work.closable()`), so an interior town that never
  walls never waits.
- **Open:** while the ring is unfinished (a planned piece missing or not built to its last stage),
  every new lot and street must leave the planned loop exactly as it is
  (`NpcWallPlan.Frame.unchangedBy`: the same hull and stair room on every high street the plan
  weighed, a loop bent round bad ground still legal round it, and no lot across a high street an
  unbuilt gate could still take). Saving for the ring counts as
  walling, so the target does not move during a long save. When nothing fits inside, the building
  waits for the wall: the ring is also offered as "Close the wall to grow (X)", the same move, price,
  time and value, with X as its follow-up.
- **Closed:** every planned barrier piece stands finished. The town still fills inside first; when
  the building it wants has no lot and no street inside, it takes one growth step past the wall:
  the building on an outside lot, or a street and the building in one move ("Grow past the wall").
  A street laid alone would join the plan, reopen the ring and leave its building outside. The plan
  then grows round the step, the ring is open again, and upkeep carries the wall out.
- **Stall escape:** an open ring that goes `NpcClanWallStallMs` (48 speed-1 hours, 28.8 min at
  speed 100) with no more planned pieces standing or finished, while its clan is not saving for
  it, stops holding the town in until a piece is placed or finished; the `[NpcGrowth]` log notes
  it once. 0 means always finish the wall first.
- **Tiers:** a tier-up is credited with building room for a free town; a walled town short of
  room closes its ring and steps past it instead. A closed ring that already holds the tier's
  whole street reach (no lot faces its streets even past the wall, and no spur is left within the
  tier's reach on any side) has no step left, so its tier-up is credited too; an open ring's never
  is, since closing it comes first. Spurs across the stair strip beside the gate's high street do
  not count, since street search never lays them.
- Small towns wall tightly: a loop round a few buildings leaves no lot inside, so they grow one
  step per closed ring, and fill the room a step opens while the ring is open again. A tie between
  equally long loops round bad ground can re-route the plan after an admitted lot, and a placed
  building's supports and steps can reach past the lot judged; either reopens the ring for a few
  pieces, which upkeep moves.

Site surveys count depleted renewable crop and ore bases as future supply without changing
their respawn time. When existing supply cannot occupy the clan's gatherers, a defended,
unbesieged clan protects a profitable, fundable outpost plan from repeated small purchases:
the outpost replaces the plan when its value times `NpcClanHarvestGroundBias` reaches the
value of what the clan picked, so a clearly better plan still wins.
Expansion still includes its delivery chain, prices, delays and terrain risks; an outpost
with no positive forecast does not receive a forced purchase priority.

NPC outposts (`NpcSettlementSpacing`, `NpcClanActionExecutor.findOutpostSites`):
- **Sites:** three rings of twelve between `NpcClanOutpostSpacingFactor` (1.5) and
  `NpcClanOutpostReachFactor` (2) harvest radii from the stronghold, on the realm's land. A new
  outpost keeps the first distance from every settlement its clan owns. Players are not bound by
  it, and founding still checks every game rule.
- **Gatherers:** they live at the stronghold and work every own settlement's ground within that
  reach. The harvest scan and the planner share the rule, so an outpost the brain values is ground
  its gatherers work; one further out only stores what is delivered there.
- **Value:** a site counts only ground no own disc already covers, surveyed at the site's own
  height, and its first building is valued against the economy that includes it. Sites the
  founding rule would refuse are dropped before they are surveyed.
- **Refused ground:** only the chosen site is tried. A site whose ground refuses the founding
  (mostly water, dry riverbed, uneven ground, a large resource, or water on its plaza or high
  streets as for a new town) is logged (`outpost site … refused:`) and not offered again until a
  restart; the next decision takes the next-best site.
- **Tiers:** an outpost with nothing built does not buy a tier while it still has room at its
  tier (a free lot, or a street spur within its reach that keeps off the stair strip).
- **Stranded stock:** a first caravan is credited the outpost stock it can haul home before the
  realm ends, not all of it.

A clan whose stronghold was conquered re-founds it (`NpcClanRefounding`):
- **Where:** first on two rings round each surviving, unbesieged outpost, from the
  own-settlement gap (300) out to the gatherers' reach (400), so the outpost stays ground its
  gatherers work (the inner ring never lies past the reach, even when the two factors meet);
  then open land. Each is tried safest first: farthest from rival settlements,
  rival armies in the field and lost sites. Ring sites, and open land before the rest, keep 2
  harvest radii from every settlement of the clan that took a lost stronghold and 1 radius from
  rival armies (3 or more units of one clan within 48 blocks, outside their own settlements).
- **Lost sites:** an NPC clan saves where it lost a stronghold, when, and who took it, for
  `NpcClanLostSiteMemoryMs` (6 speed-1 days, divided by realm speed; 0 = no memory). No site
  within 1.5 harvest radii of one is used, nor within the gap of a settlement the clan owns.
- **Ground:** every NPC founding check, then the gatherers' own stand test at up to 6 wood, ore
  and crop deposits each, 25–60 blocks out (`NpcClanSiteWorkability`). A site is taken when two
  resources each have two stands and no resource there has none. Weak ground, or water on the
  high streets or the near harvest ground (the seeder's strict checks), is taken only once every
  other site has failed, those with fewer wet high streets first. Even then the plaza and at
  least one high street must be dry, so the wall always has a street for its gate; a site with
  all four wet is never used.
- **Pace:** at most 3 sites are judged per decision and verdicts are kept 10 minutes, so a search
  carries on at the next decision; one that finds nowhere waits `NpcClanRebuildCooldownMs`
  (2 min). The `re-establishing stronghold` log line names the tier, the distance from danger
  and from the nearest lost site, the ground verdict and the wet high streets; a failed search
  logs its refusals.
