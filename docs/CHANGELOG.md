# Colonist Errands 3.0.2 — the restart helper stops pausing in a loop

A hotfix for the restart helper. MineColonies only runs a worker's Restart while the worker is paused,
so since 2.x Errands pauses a worker with a restart waiting for a moment and hands them back afterwards.
In 3.0.1 that could turn into a loop: when the restart did not go through, Errands un-paused the worker
after three minutes and paused them again twenty seconds later, again and again, with a [Restart] line in
chat every time. On a live server a hungry builder sat in that loop for half an hour and built nothing.

The cause: MineColonies performs the restart from inside the worker's job, and a colonist who is off
eating, asleep or too far from every player is not running their job at all, so the pause could not help.

What the helper does now:

- It pauses a worker only while they are actually at work, and only once per restart.
- If they are not at work (hungry, asleep, nobody near), it waits and tells the colony's owner once
  why the restart is still waiting, for example "too hungry to work (they are looking for food first)".
  This also covers the usual way to restart a worker: pause them and press Restart.
- If MineColonies still has not restarted them after a minute at work while paused (or ten minutes in
  all), Errands runs MineColonies' own restart steps for them and they go back to work. Nobody stays
  paused because of the helper. A worker you paused yourself stays paused until their restart runs.
- If you un-pause a worker the helper paused, it leaves that restart to you.
- When the server stops, every worker the helper still holds is un-paused before the world is saved.
  MineColonies saves "paused" but not the restart itself, so before this a worker could wake up after a
  server restart paused for good. If the server crashes instead, they are un-paused at the next start.
- Colonists with the same number in two different colonies, or colonies with the same number in two
  dimensions, no longer get mixed up.

Server-side only: clients on 3.0.0 or 3.0.1 can join. Nothing else changed.

# Colonist Errands 3.0.1 — colony news goes to its owner

A hotfix for servers with more than one player. Up to 3.0.0 every chat line about a colony went to everybody online,
so on a shared server each player read about everyone else's colonists: who has no bed, which builder waits for
materials, which research finished, which raid is coming.

Now each of these lines goes to the owner of the colony it is about, and only while they are online:

- [Beds] (no home, no usable bed, the hospital, beds fixed)
- [Build] and [Built]
- [Research], [Restart], [Guards] and the memorial lines
- [Alarm] (raids, the defensive line, red alert)

When a raid starts, the guard who runs to warn somebody now runs to the owner, not to whoever stands closest.
A kept promise is still told to the player who made it; when they are offline, the owner hears it instead of everyone.

Nothing else changed. Single player works as before: you own your colony, so you hear everything.

# Colonist Errands 3.0.0 — out of beta

The 3.0 line is done. 3.0.0 is the same code as 3.0.0-beta.3, released as a full version: since the
beta went out on 3 October nobody has reported a new bug, and the build was checked again against
the versions people play with now.

**What 3.0 is, if you are coming from 2.x:** Colonist Errands rebuilt on the Talking Colonists 2.0
addon API. It needs Talking Colonists 2.0.0-beta.1 or newer (2.1.x works) and does not load on 1.7.x;
stay on 2.2.0 there. Same 42 tools, same prompt blocks, same promises and chats, and huddles are
real three-way conversations now. Everything the three betas fixed is in it:

- a colonist asked to chop wood or go mining says what he can and cannot do instead of playing along;
- huts whose label differs from their registry name (the Forester's Hut is `lumberjack`, a Farm is
  `farmer`, a Residence is `citizen`) are found by the name written on them;
- burials reach the colonists by name, and the `grave check failed ... NoSuchMethodError` log spam
  with MineColonies 1.1.1396 or newer is gone;
- the evening bed check no longer loads and drops chunks of colonies nobody is near.

Checked on a headless test server with MineColonies 1.1.1420 and Talking Colonists 2.1.0-beta.2:
the full tool registry, the prompt contributor (from the server thread and a background thread),
memories, a pair chat, a controlled session and the graveyard check all go through.

# Colonist Errands 3.0.0-beta.3 — the bed check stops waking colonies nobody is near

On a server nobody is standing on, MineColonies stops holding its colonies loaded after a while.
The evening bed check did not know that. Once every game evening - every twenty real minutes - it
walked every registered bed of every colony, and reading a block out of a chunk that is not loaded
makes the game load that chunk on the spot and drop it again a couple of ticks later. So an empty
server loaded and dropped some thirty chunks around each colony every twenty minutes, for nothing.
Nothing broke, but the disk was busy for no reason and anything that logs chunk unloads filled the
log with it - MineColonies 1.1.1403's cavalry-horse debug line (`CavHorse left level ... reason=null`,
with a full stack trace) every twenty minutes, around the clock, for each horse standing in a
stable that got loaded that way.

**The bed check only looks at what is already loaded.** Every block it reads is checked against the
loaded chunks first, and the evening scan does not even start unless at least one colony's centre
is in memory. A bed in a chunk that is not loaded is never judged "gone" and never repaired; it is
looked at on an evening when somebody is there. With players near a colony nothing changes - beds
are repaired and reported the same way as before.

**Nothing else changed.** The other checks read citizens that are already in the world, not blocks,
so they never loaded anything.

Checked on a headless test server (MineColonies 1.1.1403, `tools/bedchurn`): with a colony out of
memory at dusk, 3.0.0-beta.2 loaded four chunks and dropped them three ticks later, 3.0.0-beta.3
loads none; and once the colony is held in memory, 3.0.0-beta.3 still drops a registered bed that
is gone, as before.

# Colonist Errands 3.0.0-beta.2 — the graveyard check stops filling the server log

With MineColonies 1.1.1396 or newer, 3.0.0-beta.1 wrote `grave check failed ... NoSuchMethodError:
BuildingGraveyard.getGravePositions()` to the log every five seconds on any world with a graveyard.
MineColonies moved its grave bookkeeping out of the graveyard building and into the graveyard's
management module, and beta.1 was still built against the old place. The error was caught, so
nothing crashed - but the log filled up and the colony's reaction to a burial did not work.

**Burials are followed properly now.** The reaction reads the graveyard's own list of who is buried
there, so the citizens nearby remember the colonist who was laid to rest by name. The old check
counted grave spots, and those only change when the graveyard is upgraded - so it never really
followed burials in the first place.

**Old and new MineColonies both work.** If a later MineColonies moves this again, the graveyard
check switches itself off with one line in the log instead of repeating an error every few seconds,
and the death check logs a failure once instead of every time it runs.

**Checked against what is actually installed.** Built against MineColonies 1.1.1396, Structurize
1.0.833 and BlockUI 1.0.212. Every call Colonist Errands makes into MineColonies, Structurize,
BlockUI, Exposure, Trade Post and Talking Colonists was checked against both the new versions and
the previous ones, and the headless test colony now has a graveyard with a real burial in it - which
is exactly the path beta.1's tests never walked. Nothing else changed.

# Colonist Errands 3.0.0-beta.1 — the first public build on the Talking Colonists 2.0 API

Talking Colonists 2.0.0-beta.1 is out, and this is Colonist Errands rebuilt on its addon API.
**It needs Talking Colonists 2.0.0-beta.1 or newer and does not load on 1.7.x** - 2.2.0 stays the
version for that. Everything you can say to a colonist still works the same way; what changed is
underneath, and two things that were wrong are fixed.

**A colonist who cannot do a thing says so.** nikochilv0 reported citizens told to chop wood or go
mining standing exactly where they were while the voice answered as though they were on their way.
Nothing failed - the model simply never reached for a work tool, because a MineColonies colonist
does not chop wood on request; a Forester does, from a Forester's Hut. Citizens now carry a
guidance block that says work is a job and not an errand, what their own job is, and which of
chopping, mining, farming, fishing, herding and building the colony can do at all - and if the hut
is not standing, the honest answer is that it has to be built first. `take_job` also covers the
phrasings people actually use ("go chop some wood", "go mining", "plant a field").

**The name on the hut is not the name in the registry.** Twenty-six of MineColonies' fifty-two huts
are registered under a different name than the sign says: the Forester's Hut is `lumberjack`, the
Cowhand's Hut is `cowboy`, a Farm is `farmer`, a Residence is `citizen`. "forester" written in the
work table matched no building in any colony, so citizens were told their colony had no workplace
for chopping wood with a Forester's Hut standing in front of them - the same false confidence the
bug report was about, shipped inside the fix for it. The aliases now cover every hut that differs,
and the suffix strip no longer eats the middle of a word (the Rabbit Hutch came out as "rabbitch"
and matched nothing). `tools/check_buildings.py` holds both tables against the installed
MineColonies jar so it cannot come back.

**On the new API** - the detail is in the 3.0.0-alpha.1 entry below: all 42 tools are registered
through `AiToolRegistry` as commands and queries (the model sees them as `tc_7_errands_<name>`),
the sixteen prompt blocks arrive as labelled contributions instead of through a mixin, an errand
holds a citizen with an activity lease that the core takes away the moment a player speaks to them,
family, shop, crew and mourning chats are pair conversations, and a huddle is a real three-way
session with the floor passed round-robin. Ten of the twelve mixins are gone with the work the core
now does itself; the two left touch MineColonies only.

**Beta.** Built and checked against the published Talking Colonists 2.0.0-beta.1: the headless rig
calls every tool through the API and exercises the lease, the prompt contributor from both threads,
memory, a pair chat and a controlled session - and it has been running on my own dev instance for a
week. If something is off, a `latest.log` with the report helps more than anything else.

# Colonist Errands 3.0.0-alpha.1 — built on the Talking Colonists 2.0 addon API

Talking Colonists 2.0 (in alpha) replaces its internals with a public addon API, and this is
Colonist Errands rebuilt on it. **Requires Talking Colonists 2.0.0-alpha.2 or newer; it does not
load on 1.7.x** (keep 2.2.0 for that). Everything a player can say still works the same way; what
changed is underneath.

- **Tools.** All 42 tools are registered through `AiToolRegistry` as commands and queries instead
  of being pushed into a private map by reflection. The model now sees them as
  `tc_7_errands_<name>` (Talking Colonists derives the function name from the addon id); every
  description that points at another tool uses that name. The rank gate (which colony rank may
  order what) is unchanged and travels with each tool; Talking Colonists validates every call
  against the declared parameters before it runs, so an undeclared field can no longer slip through.
- **Prompt.** The sixteen prompt blocks (nicknames, multiplayer awareness, promises, food and
  supply checks, guard score and gear, the fallen, research, the real building site, beds, the
  colony map, time of day, Voyager lore) reach the prompt as three labelled contributions -
  instruction, observation, story - through `CitizenPromptService.registerContributor`, computed
  on the server thread whichever thread asks. No mixin on the prompt any more.
- **Busy, memory, conversations.** An errand holds a citizen with an activity lease
  (`reserveActivity`, renewed while the errand runs, released when it ends - and taken away by the
  core the moment a player addresses the citizen, which is what "the player comes first" means
  now). Memories are written through `CitizenMemoryService`. Messengers and couriers start the
  conversation with `startPlayerConversation`; `leave_conversation` asks for the core's graceful
  end.
- **Citizen chats.** Family, shop, crew and mourning chats are pair conversations from
  `createPairConversation`; the chaperone still walks the pair together and turns them to face
  each other (shopkeepers stay at their counters), but the audio, the busy state and the drain of
  the last words are the core's business now.
- **Huddles are real three-way conversations.** A group chat is a controlled session with the
  three citizens and the floor delegated to Talking Colonists (round-robin, six turns, three
  minutes) instead of three two-way chats in a row.
- **Rules.** The job chat policy is a speech policy (vetoes the core's random citizen chats for
  citizens who should be working), the patience about promised problems, medical care, solvable
  hunger and deliveries underway is an urgency modifier, and the "greeting for any hour" rule is
  a pregeneration prompt modifier.
- **Gone, because the core does them now:** the slot guard, the session reaper, the audio gate
  (doubled goodbyes), the stream drain, the voice blocklist, the greeting/urgent-contact
  coordination. Ten of the twelve mixins are gone with them; the two left touch MineColonies only
  (tavern hut, assistant hammer). `colonist_errands_blocked_voices.txt` is no longer read.
- **Kept:** `/errands reloadtalking` (the config class is reached by reflection, since it is not
  part of the API), every config file, promises, relations, guard careers, the fallen, and the
  Voyager integration.
- **Alpha, like the Talking Colonists it runs on.** Tested headless (every tool called through the
  API, the lease, the prompt contributor from both threads, memory, a pair chat and a controlled
  session); play testing on a dev instance comes next. Not for the played world yet.

# Colonist Errands 2.2.0 — the astronomer and the photographer join the conversation

Voyager 0.3 adds two professions - the **astronomer** at the Observatory and the **photographer**
at the Photo Booth - and until now Talking Colonists knew them only as "a colonist with a job it
had never heard of". They now know their work as well as a Voyager knows the End.

- **Astronomer truth.** The astronomer's prompt says what the job is (nights at the telescope,
  asleep by day, living at the Observatory, the lookout with a guard escort, the darkroom, the
  colony's sky book that first sightings pay into), what the Observatory is (its look, level and
  lens, how many nights have been kept, what is in the book and what came in last, tonight's sky
  event) and what they are doing **right now** ("keeping the watch from the lookout under the open
  sky, camera in hand; caught the Crab Nebula tonight - a first for the colony").
- **Photographer truth.** The same for the photographer: the studio, the bench work (cameras, film,
  frames, albums), portraits of colonists, paying visitors, the colony chronicle, prices and sales
  so far, and the moment ("camera up in the studio, photographing Anna").
- **Colony news.** Everybody else hears one sentence about the Observatory (who keeps the watch,
  the latest entry in the sky book) and one about the Photo Booth, alongside the Voyager news.
- Both jobs are **CHATTY** for citizen-to-citizen chats: the astronomer is idle all day and the
  studio is a social place.
- **`/errands reloadtalking`** (operators). Talking Colonists reads `config/yacl-mc_talking.json5`
  once, at startup, so a changed Gemini API key used to mean a server restart. This re-reads the
  file in place: conversations started after it use the new key, ones already running keep their
  connection. It reports whether a key is set and whether it changed - never the key itself - and
  leaves the old settings in effect if the file does not parse.
- Everything comes from Voyager itself (its status lines and `describeForChat()`, read by
  reflection, Voyager 0.3.0-alpha.20 or newer); with an older Voyager the two are simply
  colonists with a job, as before, and without Voyager nothing changes.

# Colonist Errands 2.1.2 — the jar that would not open

A re-release of 2.1.1 with a correctly packaged jar. Nothing in the code changed.

- **What happened.** The 2.1.1 jar was assembled by patching the 2.1.0 jar entry by entry, and the
  result had wrong local ZIP headers. Java's random-access reader was happy with it (which is why
  the check passed), but the game's launcher reads mod jars sequentially and stopped at the second
  entry: `An unexpected IO error occurred trying to setup the game directory - invalid entry size
  (expected 3093364736 but got 55 bytes)` on the early loading screen, before the mod list even
  appears. So 2.1.1 could not start the game at all; 2.1.0 was never affected.
- **The fix.** 2.1.2 is built and packaged the normal way (`javac` + `jar`, see BUILDING.md) and
  verified with a sequential read. The broken 2.1.1 file has been pulled from CurseForge and GitHub.

Thanks to colebo5 and General50001 for the report.
# Colonist Errands 2.1.1 — the colonist who would not go to bed

Fixes a Talking Colonists session leak that left a citizen standing under **"Listening"** all
night - and, because one sleepless citizen is enough, silenced MineColonies' "All citizens are
tucked into bed".

- **What happened.** A citizen's solo line (a rumor being passed on, a mumble, an urgent contact)
  whose model answered the prompt with a tool call and then nothing: no audio, no turn, so the
  session never reached its normal end. About a minute and three quarters later Gemini aborted the
  idle socket (close code 1008, "The operation was aborted"); Talking Colonists treats that as an
  unknown code and reconnected - into an empty session that idled into the next abort, and so on
  until the game was closed (its retry cap resets on every successful setup, so it never bit). All
  the while the citizen counted as busy, and a busy citizen's AI is pinned to idle: no work, no
  wandering, no bed.
- **The fix.** A session watchdog (`[Sessions]` lines in the log). A non-player session that Gemini
  drops is now ended for good instead of reconnected when it had already been asked to end, or had
  produced nothing since it connected - its slot is handed back exactly the way Talking Colonists
  does at the end of a line, and the label over the head is cleared. A solo line that has said
  nothing 75 s after connecting is ended before Gemini's abort would even get to it. And a slow
  sweep every five seconds frees anything else that can pin a citizen: pregeneration slots older
  than three minutes, non-player sessions older than ten, closed sockets still holding a slot,
  slots with no session behind them, urgent walks to the player that never arrive, and "busy"
  marks nobody lifted.
- **What it never does.** Touch a conversation the player is in - those keep Talking Colonists'
  own reconnect behaviour.

Everything else is unchanged from 2.1.0.

# Colonist Errands 2.1.0 — the Voyagers join the conversation

Integration with [Voyager - End Expeditions for MineColonies](https://www.curseforge.com/minecraft/mc-mods/voyager-end-expeditions-for-minecolonies),
the End-explorer profession. Voyager is **optional** - without it nothing changes.

- **Voyagers tell you about the End.** A Voyager's prompt is grounded in their real situation:
  which look their Departure Point has (a rocket that really lifts off, or an End Gate that beams
  them up), the launch-window rhythm of their level, what they are doing right now (packing
  rations, waiting for supplies, tools, the launch window or the rocket, boarding, out in the End,
  just back), who their crewmate is, and the last expedition from the hut's Expedition Log - the
  mobs fought, the loot brought home, how hurt they came back, or how they died out there. They
  embellish the feelings, never the facts, and work a phrase about their current situation into a
  greeting.
- **Crew talk.** With the Buddy System two Voyagers share one Departure Point and spend a lot of
  time waiting together - so they talk shop like astronauts between missions, about the wait, the
  void and the next haul. When one of them lands, the other welcomes them back and hears the story.
- **Colony news.** Every other colonist knows the colony has a Departure Point, who flies from it,
  who is out in the End right now and who just came home - for gossip, when it fits.
- Voyagers count as a chatty profession for citizen-to-citizen conversations.

Requires Voyager **0.2.0+** for the Voyager features (older builds simply show no status).
Everything below is unchanged from 2.0.0.

# Colonist Errands 2.0.0 — voice commands, and colonists who tell you the truth

The first full release. The code is the one that ran as beta.42 - nothing changed but the
version - after three days of daily play-testing on one heavily played world, the last two
sessions without a single warning or error from the addon.

Requires **MineColonies 1.1.1300+**, **Talking Colonists 1.7.x** (with a working Gemini API key)
and **Simple Voice Chat**. *MC Trade Post* and *MineColonies Compatibility* are optional.

## What it does

**42 voice tools.** Errands ("go eat", "go to the hospital", "come here", "everyone home",
"follow me"), logistics (stock checks, fetching, deliveries between buildings, multi-warehouse
rounds, a shared courier order board, `request_craft` with real follow-through), messengers,
finding people, hiring and *switching* jobs by voice, patrols, bodyguards, red alert, defensive
lines, `guard_gear` / `arm_guards`, the build queue by voice, the MC Trade Post economy, and the
colony's roll of honour.

**Promises they remember.** Promise a citizen something and they write it down, remind you when
it is due, stop nagging while they trust you, and notice on their own when you deliver.

**Citizens who know who you are.** Per-player memories and rapport, gossip about players'
manners, and configurable rank permissions - guests may chat, only Officers command by default.

**Colonists who tell you the truth.** Before a colonist opens their mouth, their prompt is grounded
in the colony's real state: the compass layout of every building and which side each guard post
covers, their own real health and equipment, what the builders are actually doing and why, whose
beds are broken, what research is running. No invented aches, invented walls or complaints about
gear they are already wearing.

**Watchdogs that fix things.** Stalled builders reported with the real reason, broken bed
registrations repaired (hospitals included), pending restarts completed, a colonist locked out of
their own house saying so.

**Raids.** Announced per colony and pinpointed *before* the raiders spawn; the defensive line forms
by itself on the axis of the attack, between the raiders and the colony, on dry ground - and stands
down by itself. A guard runs to warn you in person.

**A guard leaderboard in weekly seasons.** Kills, raider kills, assists and damage taken; the week
closes with a podium and real skill XP for the top three; careers survive across seasons.

**Colony life.** Random chats standing or strolling, families talking *as* family, three colonists
holding a round-robin huddle, shopkeepers talking shop until a customer walks in, reactions to new
buildings and finished research, births celebrated, the fallen mourned and remembered by name.

**Conversations that finish.** Audio is drained before a session is closed, the last chunk of every
rendered conversation is played, small talk never evicts a running conversation, and shop talk is
wound down politely instead of being cut at the time limit.

**Network storage.** A linked *MineColonies Compatibility* Common Network Storage counts as
warehouse stock for every check, fetch, delivery and order.

## Since 2.0.0-beta.36 (the first public beta)

- Conversations are no longer cut off mid-sentence - three separate causes fixed (beta.37-41).
- Shop talk ends politely at the time limit; a customer gets one line of excuse.
- The round of three (`group_chats=false` turns it off).
- MineColonies Compatibility network storage counts as warehouse stock.
- The automatic defense line is anchored between the raiders and the colony and pulls back from
  water instead of giving up (beta.42).
- The homeless-colonist bed warning is said once per session.

## Known gaps

Resurrection and births are built but rarely seen in play, so they have had the least testing. Two
colonists talking share one audio channel - a limitation of the conversation API - so the sound is
placed between them as the best available approximation.

Source and issue tracker: https://github.com/Lovkar-Squid/colonist-errands

Authors: Lovkar & Claude.

---

# Colonist Errands 2.0.0-beta.42 — the defensive line stands between the raiders and the colony

A forced raid on beta.41 showed the alarm chain working end to end - the dusk warning, the
pinpointed direction half a minute before MineColonies' own horde message, the alarm, a guard
running to warn the player - and the automatic defense line placing **zero** towers: every post
landed in the sea.

## Fixed

- **The defense line was anchored at the colony's bounding-box corner.** For a colony that sprawls
  in the direction of the attack, that corner can lie far *beyond* the raiders' spawn - here 110
  blocks behind them, in the water, so all 13 towers were skipped. The anchor now lies on the axis
  of the attack just past the outermost building in that direction, and never further than three
  quarters of the way to the raiders' spawn, so the line always stands between them and the colony.
- **Water is no longer a dead end.** When the chosen stretch has no dry ground, the line pulls back
  toward the town hall eight blocks at a time until half of its posts are dry - and says so in the
  log. Only when nothing between the border and the town hall is dry do the towers stay on their
  normal tasks.
- The same rule applies to the `defend_here` voice command's border and raid modes, which now report
  "every spot for a line there is water" instead of silently placing nothing.
- A line formed at raid start (when the raid was not pinpointed in advance) is now also released by
  the twenty-minute cap.

Source and issue tracker: https://github.com/Lovkar-Squid/colonist-errands

Authors: Lovkar & Claude.

---

# Colonist Errands 2.0.0-beta.41 — conversations that finish, and nothing cut short

Five builds since beta.36, all of them from one complaint: colonists were still being cut off
mid-sentence. Three separate causes were found in the audio and slot handling and all three are
fixed; the rest of this release is the group huddle and a warehouse fix.

## Nothing is cut off any more

- **Live conversations closed while still speaking.** mc_talking closes a session the moment
  Gemini reports the turn *generated*, and closing empties the audio queue - so the last sentence,
  and in a citizen-to-citizen conversation the second speaker's whole reply, was thrown away. The
  stream is now drained before it is closed: the sentence plays out, a held reply is released once
  the other speaker is done, and the citizen stands and finishes instead of walking off with it.
  The player addressing a citizen still cuts them short - you come first.
- **Flash/TTS dropped the goodbye.** The final chunk of every rendered conversation sat below the
  stream's processing threshold and was never played - up to four seconds, always the end. Flushed
  now.
- **A new conversation killed a running one.** With all agent slots in use, mc_talking evicts the
  oldest non-player session rather than refusing - and reports evictable sessions as free capacity,
  so everything believed there was room. Small talk (random, family, shop, huddle, mumbling) may now
  only take a free slot or one whose holder has gone quiet; if everyone is still talking, it waits.
  A citizen coming to you with a need, and guard threats, keep the right to interrupt chatter.
- Pairs are kept together until their audio has really ended, not until the last chunk arrived.

## Shop talk ends politely

At two minutes the pair are asked to bring it to a close; at three the current sentence is the
last; only if they carry on well past that is the audio cut. A customer walking in gets one line
of excuse and twenty-five seconds. Timers count server ticks, so pausing the game no longer counts
against anyone.

## Three of them at once

Gemini voices at most two speakers and the live mode wires exactly two sessions, so a true
three-way is not possible - instead three colonists standing together hold a **round**: A with B,
then B turns to C, then C rounds it off with A, each part picking up from the last. Once per
quarter hour at most, only within earshot of a player. `group_chats=false` in
`colonist_errands_settings.properties` turns it off.

## Network storage counts as warehouse stock

If you link a MineColonies Compatibility *Common Network Storage* to your warehouse, couriers fill
the chests behind it before the racks. `check_stock`, fetch and delivery errands, the courier board
and `request_craft` now see those chests too, and our couriers put things there first, in the same
order as the mod itself. Optional - nothing changes without that mod.

## Smaller

- The homeless-colonist bed warning is said once per session, not every evening.
- The huddle search runs every 30 s and logs, at most every five minutes, why nothing started.

Source and issue tracker: https://github.com/Lovkar-Squid/colonist-errands

Authors: Lovkar & Claude.

---

# Colonist Errands 2.0.0-beta — voice commands, and colonists who tell you the truth

This is the first **Beta** release. It replaces alpha.10 and is a very large step
up from it: 42 voice tools instead of 33, a guard leaderboard with weekly
seasons, and — the theme of the whole release — a long series of fixes for
colonists who used to say things that were not true.

Requires **MineColonies**, **Talking Colonists (mc_talking)** and **Simple Voice
Chat**. MC Trade Post is optional; the marketplace features simply stay quiet
without it.

## New voice tools since alpha.10

- **`request_craft`** — ask any colonist to have something made. Multiple items in
  one sentence, delivered to a building or carried to you personally by a courier.
- **`courier_board`** — a shared order board. Ask a courier who is mid-delivery and
  they pass it on; the first one free picks it up.
- **`guard_gear`** and **`arm_guards`** — who is missing armour, a weapon or a
  shield, and an order to equip the lot of them at once.
- **`trade_status`** and **`mint_coins`** — the MC Trade Post economy, explained by
  a colonist and acted on by voice.
- **`remember_fallen`** — the colony's roll of honour. Guards "fall defending";
  everyone else is simply remembered.
- **`prioritize`** — reorder the build queue by voice, including "build this after
  the one you are on now".
- **`build_status`** — what every builder is really doing, and why they are not
  laying blocks this second.

## The guard leaderboard is now a weekly season

Scores wipe every Minecraft week. The top three are announced in chat and given
real MineColonies skill experience in their own primary and secondary skill, and
the colony's past champions are remembered. Career totals are kept separately and
never reset, so a fallen guard is still remembered for everything they ever did.

Assists count: anyone who did real damage to something another guard finished off
gets a share. Taking hits is measured per fight rather than in total, so turning
up to more fights can never lower your score, and ties break on kills rather than
on whatever order the game happened to list people in.

## Colonists stopped saying things that were not true

This is most of the release. Each one was a real report from play:

- **"I'm stuck building a residence" — while standing on a kitchen.** Builders now
  know which building they are actually on, and a stall is only reported when they
  are awake, on site, fully supplied and their job AI really is laying blocks.
  Asleep, eating, fetching materials, waiting on a delivery, mourning, hospitalised
  or sheltering from a raid are all reported honestly instead.
- **"My leg hurts."** It did not. Colonists now carry their real health, and are
  told plainly never to invent an ache.
- **"There is no defence on the western wall."** There was no wall. They now know
  the real compass layout of the colony, which side each guard post is on, and that
  they must not invent walls, gates or watchposts.
- **Guards complaining about gear they were wearing** — and about other guards'
  gear. Old complaints lived on in memories and spread through the rumour mill, so
  every guard is now told the truth about their own kit each time they speak.
- **Colonists who could not get into their own house** now say so, with the way in
  to check, instead of standing outside all night in silence.

## Beds, hospitals and stuck workers

MineColonies hands each resident the bed at *their own index* in the resident
list, so one broken entry leaves the same person standing every night. Colonist
Errands now repairs the list: beds filed on the foot end are re-filed onto the
pillow, entries pointing at nothing are dropped, duplicates are trimmed, and real
beds the schematic never registered are added. Hospital beds have a stricter rule
of their own and are repaired too — and when a bed genuinely cannot be used, the
exact block to break is named.

A restart scheduled from a hut only ever runs while the worker is paused, which is
why a scheduled restart could sit there indefinitely. It is now completed
automatically, and the worker handed straight back to work.

## Colonists talk to each other more, and about better things

- **Shop talk.** When there is no customer in the Marketplace or on the way, the
  shopkeeper and whoever is at the counter chat — across the street if there are
  two shops facing each other, without either leaving their till. A customer
  arriving ends it immediately.
- **They react to what you build.** Every finished building and every upgrade is
  noticed, and what they say depends on what it means to them — the person who
  works there, the person who lives there, the builders who put it up, and
  everyone else.
- **They react to research**, and know what it unlocked, not just its name.
- Conversation audio now stays with the speakers until the last word has played,
  and sits between the two of them rather than coming out of one person's mouth.

## Fixes worth naming

- Ordered items are tracked by the colony's own request, so an order that cannot be
  made tells you within a minute instead of leaving you waiting.
- Guard scores can no longer go negative, and a stale on-screen leaderboard left in
  a world save is cleaned up.
- Colonists no longer greet you with "good morning" in the evening, no longer run
  at you before a greeting has finished, and no longer leave the hospital to
  complain about being ill.
- Buildings under construction are left alone by every check — while a builder is
  working, blocks and beds legitimately come and go.

## Known gaps

Raids, resurrection and births are built but rarely seen, so they have had less
play-testing than the rest. Two colonists talking share a single audio channel,
which is a limitation of the conversation API rather than something this addon can
fix — the sound is placed between them as the best available approximation.

Authors: Lovkar & Claude.
