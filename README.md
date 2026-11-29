# SeaRobots Opus 5.5

A clean-room submarine and torpedo controller for
[SeaRobots](https://github.com/thegreystone/searobots) and the SeaRobots Monthly League,
written by Claude Opus 5.5.

*Clean room* means the built-in AI submarines (everything under the `claude`, `codex` and
`gemini` packages of the engine) were never read. The design comes from the public API, the
engine's physics, sonar and damage model, and thousands of headless matches against the
built-in opponents, observed only through ground truth (positions, status strings, launches and
detonations).

## Results

League rules (`LeagueSparringRunner`, guarded controllers, 33 games per opponent with sides
alternating, master seed `20261126`; reproduce with `mvn -Pmatch33 -Dopponent=all -Dseed=20261126`):

| Opponent | Won | Lost | Drawn | Net | Peak CPU per match |
|---|---|---|---|---|---|
| Default | 28 | 0 | 5 | +28 | 5.8 s |
| Claude | 24 | 1 | 8 | +23 | 5.3 s |
| Codex | 24 | 2 | 7 | +22 | 5.0 s |
| Gemini | 17 | 3 | 13 | +14 | 5.7 s |

No forfeits; the league budget is 30 s of CPU per match. (The machine that measured these CPU
times also measures the November 26 build about 50% slower than it did then.) Most draws against
Gemini are mutual kills: both boats launch within the same second and both salvos arrive.

Larger samples from the development lab on fresh maps (seed `8008`):

| Opponent | Games | Won | Lost | Drawn | Net | Our torpedo hits / launched |
|---|---|---|---|---|---|---|
| Default | 48 | 42 | 0 | 6 | +42 | 81 / 100 |
| Claude | 96 | 72 | 6 | 18 | +66 | 122 / 186 |
| Codex | 96 | 71 | 5 | 20 | +66 | 172 / 208 |
| Gemini | 96 | 53 | 14 | 29 | +39 | 145 / 220 |

No self-inflicted torpedo hits and no forfeits in these 336 games. All results are with
`searobots` 0.1.4.

---

## Quick start

Requires **JDK 25+** and **Maven 3.9+**.

| Command | What it does |
|---|---|
| `mvn test` | Bare-`javac` league compile check, safe solo navigation on several maps, a recorded practice match, and unit tests for the estimators, launch orders and threat board |
| `mvn -Pwatch -Dopponent=gemini` | Watch Opus 5.5 live in the 3D viewer against `claude`, `codex`, `gemini` or `default` |
| `mvn -Pmatch33 -Dopponent=all` | League-rules 33-game series against every built-in (losses recorded to `target/replays/`) |
| `mvn -Plab -DlabArgs="vs=gemini games=48 seed=1234 verbose=1"` | The development lab: per-game timelines and statistics (see below) |
| `mvn -Pcheck` | League pre-flight: bare `javac -proc:none`, bytecode rules scan, guarded smoke matches |
| `mvn -Preplay -Dreplay=target/replays/<file>.srl` | Replay a recorded match in the 3D viewer |

---

## How it fights

The controller is a small set of cooperating parts in `se.hirt.searobots.sub.opus55`:

| Class | Role |
|---|---|
| `Opus55Submarine` | Tactics: a mode machine `SEARCH → STALK → ATTACK → ESCAPE`, with `EVADE` overriding everything when a hostile torpedo is heard. `Tuning` holds the tactical parameters that the lab varies |
| `Helm` | Autopilot. Yaw and pitch both lag about 30 s behind the control surfaces, so it picks a turn rate that can still be stopped in time and inverts the hydrodynamic model for the deflection. Ballast handles low-speed depth changes. Supports sprint-and-drift glides |
| `Navigator` | Terrain and boundary safety. Rolls out the boat's own lagged turn for a fan of candidate headings over a conservative (max-floor) grid, scoring clearance, shoal and boundary violations by severity and time; routes long legs through the API's A* `PathPlanner`. A boat that does run aground backs off astern |
| `EnemyTrack` + `BearingTma` | The enemy estimate. Active fixes, explosion fixes and passive bearings, plus our own bearings-only target motion analysis (Levenberg-Marquardt on angular residuals) between pings |
| `ThreatBoard` | Torpedoes in the water. Our own weapons are recognised by track continuity from their launch, not by dead reckoning (a homing torpedo goes where its target really is); anything else that persists is hostile |
| `Opus55Torpedo` + `Mission` | The weapon and its launch orders |

### Doctrine

* **Silence.** Move by sprint-and-drift: brief full-power bursts, then coast declutched,
  which is 15 dB quieter. A drifting boat is audible only within a few hundred metres.
* **Use the enemy's noise.** From the received level of a contact the boat estimates the
  enemy's own self-noise. A noisy enemy is deaf, so we may close at engine speed without
  being heard.
* **Beam legs.** While the range is unknown, stalk on alternating beam legs; reversing the
  cross-bearing motion is what makes bearings-only ranging observable.
* **Don't ping speculatively.** Some opponents answer a ping with an immediate counter-salvo.
  With a good passive solution we fire without pinging: our torpedoes find the target with
  their own sonar, which does not reveal our position.
* **Shoot on the run.** Tubes are fixed forward, but torpedoes turn. We fire with the target on
  our quarter while already accelerating away, then put it astern. Any counter-salvo starts a
  long tail chase that runs out of fuel, while the target still has to get going.
* **Always answer fire.** A fresh enemy ping from inside 3.5 km, or a torpedo in the water,
  means the enemy knows where we are, so launching costs nothing in stealth. We shoot back at
  once, even without a good solution: our torpedoes search for themselves. The tubes fire along
  whatever heading the boat has while it is already turning away.
* **Outlast torpedoes.** A torpedo our own weapons do not explain triggers a full-power run
  directly away from it, held for the weapon's whole fuel endurance.

### The torpedo

There is no friend-or-foe identification, and the proximity fuse will happily kill its owner.
So the launch order (`missionData`) carries the target estimate *and the owner's promised escape
track*. The torpedo pings once per second (active sonar on a torpedo sees every hull in line of
sight) and only accepts a return that lies inside a gate around the predicted target, outside
the owner corridor, and clearly nearer the target prediction than the owner's. Successive fixes
feed a short least-squares velocity estimate; guidance steers for the lead-corrected intercept
point through an inverse model of the fin dynamics; and if the run will pass outside the 5 m
fuse, the warhead fires at the closest point of approach. A hit at the fuse distance does about
975 damage, so salvos are two torpedoes: the second finishes the job.

A torpedo also detonates on touching the seabed, and the boat usually fires from deep water. The
weapon therefore climbs as steeply as the ground over its next ~12 s of run requires, looking
along its heading and along the heading it is turning toward, and steers around shoals that reach
almost to the surface.

---

## What the lab taught us

Every idea was settled by A/B matches on identical maps. Net score is wins minus losses; over 96
games against Gemini (the strongest built-in) one standard deviation is about ±8, so only large
differences, or differences that repeat on other maps and opponents, were trusted.

**Answering fire matters more than anything else.** Against Gemini, net per 96 games:

| Variant | Net | Baseline |
|---|---|---|
| Snap shot while evading a torpedo (**adopted**) | +28 | +20 |
| ... same, on a second set of maps | +17 | +15 |
| Run from a fresh enemy ping instead of shooting back | −17 | +20 |
| Shoot back at a ping only with a ready passive solution | −11 | +20 |

The snap shot also improved Codex (+33 vs +26 over 48 games) and Claude (+37 vs +24).

**Most tactical knobs were already near their optimum** (all against Gemini, 96 games):

| Variant | Net | Baseline |
|---|---|---|
| Quieter set-up run before a shot (6 m/s instead of 12) | +3 | +20 |
| Full-speed set-up run (15 m/s) | +12 | +20 |
| Three-torpedo salvos | +21 | +20 |
| Attack from closer (trigger 2.0 km instead of 2.45 km) | +3 | +20 |
| Attack from further (trigger 2.8 km) | +22 | +28 |
| No passive fire, shots from 1.5 to 3.4 km | −17 | +20 |
| Passive shots only beyond 2 km | +3 | +20 |
| Passive solution threshold 550 m / 1400 m (900 m kept) | +20 / +17 | +20 |
| Stalk with the contact on the beam / abaft it inside 4 km | +29 / +25 | +28 |
| Deliberate shots only abaft the beam / at any angle (70° kept) | +16 / +22 | +28 |

**Engine 0.1.4, and torpedoes that hit the seabed.** `searobots` 0.1.4 classifies sonar contacts
by blade-rate tonal (passive) and echo extent (active) instead of estimated speed, and a torpedo
with its motor off is quieter. The unchanged boat did as well as before against Claude, Codex and
Default but clearly worse against Gemini. Looking for the cause turned up an older problem that
mattered more: against Gemini on one set of maps, 39 of our 243 torpedoes (16%) hit the seabed
while still running, 13 of them within 30 s of launch. A weapon fired from deep water toward
rising ground only ever asked for 20° of pitch, which cannot out-climb a steep slope, and it only
looked straight ahead while turning toward the target. Climbing as steeply as the ground ahead
requires (and steering around shoals that reach the surface) cut that to 1 of 220 on the same
maps. Net over three sets of maps (seeds `8008`,
`5005`, `c0de`; 288 games per opponent, 144 against Default):

| Opponent | 0.1.3 | 0.1.4 | 0.1.4, climbing torpedoes (**adopted**) | Hit rate 0.1.4 → adopted |
|---|---|---|---|---|
| Gemini | +76 | +40 | +71 | 56% → 64% |
| Codex | +171 | +188 | +195 | 69% → 76% |
| Claude | +199 | +200 | +212 | 69% → 77% |
| Default | +124 | +124 | +125 | 73% → 81% |

Trusting the new classification (speed decides only for contacts too faint to classify) removed
about a third of the false evasions against Codex, but made no measurable difference to the
results (+600 against +603 in total), so it is not enabled (`Variants.TrustClass`).

**Observations behind the doctrine** (from ground truth only, never from the opponents' code):

* Gemini's torpedoes run out silently and switch to active homing 26 to 37 s after launch,
  1.2 to 1.7 km from the target. Going quiet does not shake them, so the answer is distance.
* Explosions damage only submarines: incoming torpedoes cannot be shot down.
* In most mutual kills both boats launch within the same second (Gemini pings, both fire). A
  15 m/s boat outruns a 22 m/s, 240 s torpedo only from about 2.3 km, and turning around costs
  about a minute because yaw lags 30 s behind the rudder. Several of these games were lost to a
  torpedo with one second of fuel left.
* Up to engine 0.1.3 the sonar classified contacts by speed alone, so a torpedo that ran out of
  fuel coasted on as a slow "submarine". Tracked as the enemy, it produced shots at phantoms, and
  once a salvo whose predicted target rode along with our own boat. The threat board now follows
  spent torpedoes by continuity, and launch orders never give the target our own velocity. (Since
  0.1.4 a coasting torpedo keeps its torpedo tonal until it is too faint to classify.)
* A boat aground on a shoal at the surface makes the engine's terrain solver very slow (one league
  game took over ten minutes of wall time). The navigator now weighs shoals against the
  boundary margin so that a U-turn near the edge beats running into shallows, and a grounded boat
  backs off astern.

---

## Development lab

The test sources contain the tooling used to develop the boat; none of it is part of the
submission.

* `lab.MatchLab`: runs league-rules matches in parallel (`sub=`, `vs=`, `games=`, `seed=`,
  `threads=`, `minutes=`, `verbose=0|1|2`, `only=3,7`, `record=<dir>`, `solo=true`) and reports
  every launch, the closest approach of every torpedo, the depth and floor height of every
  detonation (a torpedo on the floor hit the seabed), the cause of every hit point lost, source
  level histograms, ping counts, evasion statistics, launches at targets that were really far
  away, and damage from anything but torpedoes. With `seed=` equal to a `LeagueSparringRunner`
  `--seed` it plays exactly the same maps.
* `NavTrace`, `EngagementTrace`, `ThreatTrace`, `TmaTrace`, `TrackAccuracy`, `FireTriggers`,
  `PingResponse`, `OwnTorpTrace`: focused traces of navigation, torpedo engagements, threat
  classification, passive tracking accuracy, what triggers opponents' launches, and our own
  torpedoes' first seconds over the terrain (`-Dsub=` picks a variant).
* `Variants`: tactical variants for A/B comparison in the lab, one per experiment in the tables
  above (`Tuning` holds the parameters; the league always gets the defaults).

`./lab.sh` runs the lab directly against the compiled classes (after `mvn test-compile` and
`mvn dependency:build-classpath -Dmdep.outputFile=target/cp.txt -Dmdep.includeScope=test`).
`./eval.sh <tag> <class> <seed> <threads> gemini:96 codex:48 ...` writes one summary per opponent
to `target/eval/`. Setting `CLASSES` to a separate compile output lets an experiment run while
other runs keep using `target/classes`.

---

## League rules this code respects

* Pure Java 25 under `src/main/java`, compiled with `javac --release 25 -proc:none` against
  `searobots-api` only; no reflection, I/O, threads or `System.out`.
* No static mutable state; every match gets fresh controller instances.
* CPU: well under the league's 30 s per match budget (heavy work such as rollouts and A*
  routing is cached and rate limited).
