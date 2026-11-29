package se.hirt.searobots.sub.opus55.lab;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.TerrainMap;
import se.hirt.searobots.api.Vec3;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.engine.ControllerLoader;
import se.hirt.searobots.engine.ControllerLoader.ResolvedController;
import se.hirt.searobots.engine.HullGeometry;
import se.hirt.searobots.engine.SimulationListener;
import se.hirt.searobots.engine.SimulationListeners;
import se.hirt.searobots.engine.SimulationLoop;
import se.hirt.searobots.engine.SimulationLoop.ControllerLimits;
import se.hirt.searobots.engine.SubmarineSnapshot;
import se.hirt.searobots.engine.TorpedoSnapshot;
import se.hirt.searobots.engine.WorldGenerator;
import se.hirt.searobots.engine.replay.ReplayWriter;

/**
 * Development lab: runs league-rules matches in parallel and reports ground-truth timelines and
 * statistics (who fired, how close each torpedo came, what caused every hit point lost). Only used
 * for development; nothing here is part of the submitted controller.
 * <p>
 * Arguments are {@code key=value} pairs: {@code sub=<spec>} {@code vs=<spec|all>} {@code games=N}
 * {@code seed=<hex>} {@code threads=N} {@code minutes=N} {@code verbose=0|1|2} {@code only=3,7}
 * {@code record=<dir>} {@code solo=true}.
 */
public final class MatchLab {

	private static final PrintStream OUT = System.out;

	public static void main(String[] args) throws Exception {
		Map<String, String> opts = new LinkedHashMap<>();
		for (String a : args) {
			int eq = a.indexOf('=');
			if (eq > 0) {
				opts.put(a.substring(0, eq).trim(), a.substring(eq + 1).trim());
			}
		}
		String subSpec = opts.getOrDefault("sub", "se.hirt.searobots.sub.opus55.Opus55Submarine");
		String vsSpec = opts.getOrDefault("vs", "claude");
		int games = Integer.parseInt(opts.getOrDefault("games", "24"));
		long master = parseSeed(opts.getOrDefault("seed", "1234"));
		int threads = Integer.parseInt(opts.getOrDefault("threads", "12"));
		int minutes = Integer.parseInt(opts.getOrDefault("minutes", "120"));
		int verbose = Integer.parseInt(opts.getOrDefault("verbose", "0"));
		boolean solo = Boolean.parseBoolean(opts.getOrDefault("solo", "false"));
		String record = opts.get("record");
		List<Integer> only = new ArrayList<>();
		if (opts.containsKey("only")) {
			for (String s : opts.get("only").split(",")) {
				only.add(Integer.parseInt(s.trim()));
			}
		}

		// Silence the engine's (and built-in controllers') console chatter.
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));

		ResolvedController sub = ControllerLoader.resolve(subSpec);
		List<ResolvedController> opponents = "all".equalsIgnoreCase(vsSpec) ? ControllerLoader.allCombatBuiltIns()
				: List.of(ControllerLoader.resolve(vsSpec));
		if (solo) {
			opponents = List.of(sub);
		}

		long[] seeds = deriveSeeds(master, games);
		List<Summary> summaries = new ArrayList<>();
		for (ResolvedController opp : opponents) {
			OUT.printf(Locale.ROOT, "=== %s vs %s | games=%d seed=%x minutes=%d%s%n", sub.displayName(),
					opp.displayName(), games, master, minutes, solo ? " SOLO" : "");
			List<Future<GameReport>> futures = new ArrayList<>();
			try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
				for (int g = 1; g <= games; g++) {
					if (!only.isEmpty() && !only.contains(g)) {
						continue;
					}
					final int gameNo = g;
					final long seed = seeds[g - 1];
					final ResolvedController o = opp;
					futures.add(pool.submit(() -> runGame(gameNo, seed, sub, o, minutes, solo, record)));
				}
				Summary s = new Summary(opp.displayName());
				for (Future<GameReport> f : futures) {
					GameReport r = f.get();
					s.add(r);
					OUT.println(r.line());
					if (verbose >= 1) {
						for (String e : r.events) {
							if (verbose >= 2 || !e.startsWith("  ~")) {
								OUT.println(e);
							}
						}
					}
				}
				summaries.add(s);
				s.print();
			}
		}
		if (summaries.size() > 1) {
			OUT.println("=== GAUNTLET ===");
			int w = 0, l = 0, d = 0;
			for (Summary s : summaries) {
				OUT.printf(Locale.ROOT, "  %-12s W %2d  L %2d  D %2d%n", s.opp, s.wins, s.losses, s.draws);
				w += s.wins;
				l += s.losses;
				d += s.draws;
			}
			OUT.printf(Locale.ROOT, "  %-12s W %2d  L %2d  D %2d%n", "TOTAL", w, l, d);
		}
		System.exit(0);
	}

	static long parseSeed(String text) {
		String clean = text.trim();
		if (clean.startsWith("0x") || clean.startsWith("0X")) {
			clean = clean.substring(2);
		}
		try {
			return Long.parseUnsignedLong(clean, 16);
		} catch (NumberFormatException e) {
			return Long.parseLong(clean);
		}
	}

	static long[] deriveSeeds(long masterSeed, int count) {
		var rng = new SplittableRandom(masterSeed);
		long[] seeds = new long[count];
		for (int i = 0; i < count; i++) {
			seeds[i] = rng.nextLong();
		}
		return seeds;
	}

	static GameReport runGame(
		int gameNo, long seed, ResolvedController sub, ResolvedController opp, int minutes, boolean solo,
		String record) throws Exception {
		boolean swap = !solo && gameNo % 2 == 0;
		MatchConfig config = MatchConfig.withDefaults(seed).withMatchDurationTicks(minutes * 60 * 50);
		var world = new WorldGenerator().generate(config);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		sim.setControllerLimits(ControllerLimits.leagueDefaults());
		List<SubmarineController> controllers;
		List<VehicleConfig> vehicles;
		int mySlot;
		if (solo) {
			controllers = List.of(sub.factory().get());
			vehicles = List.of(sub.vehicleConfig());
			mySlot = 0;
		} else {
			SubmarineController mine = sub.factory().get();
			SubmarineController theirs = opp.factory().get();
			controllers = swap ? List.of(theirs, mine) : List.of(mine, theirs);
			vehicles = List.of(VehicleConfig.submarine(), VehicleConfig.submarine());
			mySlot = swap ? 1 : 0;
		}
		var rec = new Recorder(mySlot, solo, config);
		rec.terrain = world.terrain();
		long t0 = System.nanoTime();
		if (record != null) {
			Path dir = Path.of(record);
			Files.createDirectories(dir);
			Path file = dir.resolve(String.format(Locale.ROOT, "g%02d-%016x.srl", gameNo, seed));
			try (var writer = new ReplayWriter(config, world.spawnPoints(), file, 128L * 1024L * 1024L)) {
				sim.run(world, controllers, vehicles, SimulationListeners.composite(rec, writer));
			}
		} else {
			sim.run(world, controllers, vehicles, rec);
		}
		long wallMs = (System.nanoTime() - t0) / 1_000_000L;
		var outcome = sim.matchOutcome();
		GameReport r = new GameReport();
		r.gameNo = gameNo;
		r.seed = seed;
		r.swap = swap;
		r.wallMs = wallMs;
		r.events = rec.events;
		r.rec = rec;
		if (solo) {
			var me = outcome.controllers().get(0);
			r.myHp = me.hp();
			r.result = me.forfeited() ? "FORFEIT" : (me.hp() <= 0 ? "DIED" : "OK");
			r.reason = me.forfeitReason();
			r.ticks = outcome.tick() + 1;
			r.myCpuMs = me.cpuNanos() / 1_000_000L;
			r.myTorps = me.torpedoesFired();
			return r;
		}
		var me = outcome.controllers().get(mySlot);
		var them = outcome.controllers().get(1 - mySlot);
		boolean meAlive = me.hp() > 0 && !me.forfeited();
		boolean themAlive = them.hp() > 0 && !them.forfeited();
		r.myHp = me.hp();
		r.theirHp = them.hp();
		r.myTorps = me.torpedoesFired();
		r.theirTorps = them.torpedoesFired();
		r.myCpuMs = me.cpuNanos() / 1_000_000L;
		r.ticks = outcome.tick() + 1;
		if (meAlive && !themAlive) {
			r.result = "WIN";
		} else if (!meAlive && themAlive) {
			r.result = "LOSS";
		} else {
			r.result = "DRAW";
		}
		if (me.forfeited()) {
			r.reason = "MY FORFEIT: " + me.forfeitReason();
		} else if (them.forfeited()) {
			r.reason = "THEIR FORFEIT: " + them.forfeitReason();
		} else if (!meAlive && !themAlive) {
			r.reason = "MUTUAL";
		} else if (meAlive && themAlive) {
			r.reason = "TIMEOUT";
		} else {
			r.reason = "KILL";
		}
		r.myDeathCause = rec.deathCause[mySlot];
		r.theirDeathCause = rec.deathCause[1 - mySlot];
		return r;
	}

	static final class GameReport {
		int gameNo;
		long seed;
		boolean swap;
		String result;
		String reason = "";
		int myHp, theirHp, myTorps, theirTorps;
		long myCpuMs, ticks, wallMs;
		String myDeathCause = "", theirDeathCause = "";
		List<String> events;
		Recorder rec;

		String line() {
			long secs = ticks / 50;
			return String.format(Locale.ROOT,
					"g%02d %016x %s %-7s %-22s %3dm%02ds hp %4d/%-4d torps %d/%d cpu %5dms wall %5dms %s%s",
					gameNo, seed, swap ? "B" : "A", result, reason, secs / 60, secs % 60, Math.max(0, myHp),
					Math.max(0, theirHp), myTorps, theirTorps, myCpuMs, wallMs,
					myDeathCause.isEmpty() ? "" : " me:" + myDeathCause,
					theirDeathCause.isEmpty() ? "" : " them:" + theirDeathCause);
		}
	}

	static final class Summary {
		final String opp;
		int wins, losses, draws, mutual, timeouts, myForfeits, games;
		long totalCpu, maxCpu;
		double winTicks;
		int myLaunch, theirLaunch, myHits, theirHits, ownHits;
		int falseEvades, trueEvades, enemyLaunches, reacted;
		double reactionSum;
		double myDamageDealt, theirDamageDealt, selfDamage;
		int myOtherDamage, myOtherDamageGames, phantomShots;
		final Map<String, Integer> myDeaths = new HashMap<>();
		final Map<String, Integer> theirDeaths = new HashMap<>();

		Summary(String opp) {
			this.opp = opp;
		}

		void add(GameReport r) {
			games++;
			switch (r.result) {
			case "WIN" -> {
				wins++;
				winTicks += r.ticks;
			}
			case "LOSS" -> losses++;
			case "DRAW" -> draws++;
			default -> {
			}
			}
			if ("MUTUAL".equals(r.reason))
				mutual++;
			if ("TIMEOUT".equals(r.reason))
				timeouts++;
			if (r.reason.startsWith("MY FORFEIT"))
				myForfeits++;
			totalCpu += r.myCpuMs;
			maxCpu = Math.max(maxCpu, r.myCpuMs);
			if (!r.myDeathCause.isEmpty())
				myDeaths.merge(r.myDeathCause, 1, Integer::sum);
			if (!r.theirDeathCause.isEmpty())
				theirDeaths.merge(r.theirDeathCause, 1, Integer::sum);
			if (r.rec != null) {
				myLaunch += r.rec.launches[r.rec.mySlot];
				theirLaunch += r.rec.launches[1 - r.rec.mySlot];
				myHits += r.rec.hitsOnEnemy[r.rec.mySlot];
				theirHits += r.rec.hitsOnEnemy[1 - r.rec.mySlot];
				ownHits += r.rec.selfHits[r.rec.mySlot];
				myDamageDealt += r.rec.damageDealt[r.rec.mySlot];
				theirDamageDealt += r.rec.damageDealt[1 - r.rec.mySlot];
				selfDamage += r.rec.selfDamage[r.rec.mySlot];
				phantomShots += r.rec.phantomShots;
				int od = r.rec.otherDamage[r.rec.mySlot];
				myOtherDamage += od;
				if (od > 0)
					myOtherDamageGames++;
				falseEvades += r.rec.falseEvades;
				trueEvades += r.rec.trueEvades;
				enemyLaunches += r.rec.enemyLaunches;
				reacted += r.rec.reactedLaunches;
				reactionSum += r.rec.reactionSum;
			}
		}

		void print() {
			OUT.printf(Locale.ROOT,
					"RESULT vs %s: W %d  L %d  D %d (mutual %d, timeout %d)  myForfeits %d | win%% %.1f  net %+d%n", opp,
					wins, losses, draws, mutual, timeouts, myForfeits, 100.0 * wins / Math.max(1, games),
					wins - losses);
			OUT.printf(Locale.ROOT,
					"  torps: mine %d (hits %d, dmg %.0f, self-hits %d, self-dmg %.0f, beyond 4.5 km %d) | theirs %d (hits %d, dmg %.0f)%n",
					myLaunch, myHits, myDamageDealt, ownHits, selfDamage, phantomShots, theirLaunch, theirHits,
					theirDamageDealt);
			OUT.printf(Locale.ROOT, "  avg win time %.0fs | cpu avg %dms max %dms | non-torpedo damage to me %d in %d games%n",
					wins > 0 ? winTicks / wins / 50.0 : 0.0, totalCpu / Math.max(1, games), maxCpu, myOtherDamage,
					myOtherDamageGames);
			OUT.println("  my deaths: " + myDeaths + "   their deaths: " + theirDeaths);
			OUT.printf(Locale.ROOT, "  evades: true %d false %d | enemy launches %d, reacted to %d (avg %.1fs)%n",
					trueEvades, falseEvades, enemyLaunches, reacted, reactionSum / Math.max(1, reacted));
		}
	}

	/** Ground-truth event recorder. */
	static final class Recorder implements SimulationListener {
		final int mySlot;
		final boolean solo;
		final MatchConfig config;
		/** Terrain of the match, for detonation diagnostics (may be null). */
		TerrainMap terrain;
		final List<String> events = new ArrayList<>();
		final int[] launches = new int[2];
		final int[] hitsOnEnemy = new int[2];
		final int[] selfHits = new int[2];
		final double[] damageDealt = new double[2];
		final double[] selfDamage = new double[2];
		/** Hit points lost to anything but torpedoes (terrain, pressure, collisions). */
		final int[] otherDamage = new int[2];
		/** My launches while the enemy was really more than 4.5 km away. */
		int phantomShots;
		final String[] deathCause = {"", ""};
		int[] lastHp;
		String[] lastStatus;
		final Map<Integer, TorpInfo> torps = new HashMap<>();
		long lastTick;
		int[] pings = new int[2];
		double minSeparation = Double.MAX_VALUE;
		// Source level histogram per sub: <85, 85-95, 95-105, >=105 dB
		final long[][] slHist = new long[2][4];
		int falseEvades, trueEvades, enemyLaunches, reactedLaunches;
		double reactionSum;
		final java.util.List<Long> pendingEnemyLaunches = new java.util.ArrayList<>();
		final double[] speedSum = new double[2];
		final double[] depthSum = new double[2];
		long samples;

		static final class TorpInfo {
			int id, owner;
			long launchTick;
			double closestEnemyHull = Double.MAX_VALUE;
			double closestOwnerHull = Double.MAX_VALUE;
			long closestTick;
			Vec3 launchPos;
			double launchRange;
			int pings;
			double firstPingRange = -1;
			long firstPingTick = -1;
			double speedSum;
			long speedN;
		}

		Recorder(int mySlot, boolean solo, MatchConfig config) {
			this.mySlot = mySlot;
			this.solo = solo;
			this.config = config;
		}

		String who(int slot) {
			return slot == mySlot ? "ME " : "OPP";
		}

		void ev(long tick, String msg) {
			long s = tick / 50;
			events.add(String.format(Locale.ROOT, "  [%3d:%02d] %s", s / 60, s % 60, msg));
		}

		@Override
		public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torpedoes) {
			lastTick = tick;
			int n = subs.size();
			if (tick % 25 == 0) {
				samples++;
				for (int i = 0; i < Math.min(n, 2); i++) {
					var sn = subs.get(i);
					if (sn.hp() <= 0) {
						continue;
					}
					double sl = sn.sourceLevelDb();
					int b = sl < 85 ? 0 : sl < 95 ? 1 : sl < 105 ? 2 : 3;
					slHist[i][b]++;
					speedSum[i] += sn.speed();
					depthSum[i] += sn.pose().position().z();
				}
			}
			if (lastHp == null) {
				lastHp = new int[n];
				lastStatus = new String[n];
				for (int i = 0; i < n; i++) {
					lastHp[i] = subs.get(i).hp();
					lastStatus[i] = "";
				}
			}
			for (int i = 0; i < n; i++) {
				var s = subs.get(i);
				if (s.pingRequested() && s.hp() > 0) {
					pings[i]++;
				}
				String st = s.status() == null ? "" : s.status();
				if (i == mySlot && st.equals("EVADE") && !lastStatus[i].equals("EVADE")) {
					boolean enemyTorp = false;
					for (var tp : torpedoes) {
						if (tp.ownerId() != mySlot && tp.alive()) {
							enemyTorp = true;
						}
					}
					if (enemyTorp) {
						trueEvades++;
					} else {
						falseEvades++;
						if (n >= 2) {
							var me = subs.get(mySlot);
							var en = subs.get(1 - mySlot);
							int mine = 0;
							double nearestMine = Double.MAX_VALUE;
							for (var tp : torpedoes) {
								if (tp.ownerId() == mySlot && tp.alive()) {
									mine++;
									nearestMine = Math.min(nearestMine,
											tp.pose().position().distanceTo(me.pose().position()));
								}
							}
							ev(tick, String.format(Locale.ROOT,
									"FALSE EVADE: enemy v=%.1f SL=%.0f range=%.0f | my torps %d nearest %.0f",
									en.speed(), en.sourceLevelDb(),
									en.pose().position().distanceTo(me.pose().position()), mine, nearestMine));
						}
					}
					for (long lt : pendingEnemyLaunches) {
						reactedLaunches++;
						reactionSum += (tick - lt) / 50.0;
					}
					pendingEnemyLaunches.clear();
				}
				if (!st.equals(lastStatus[i])) {
					var p = s.pose().position();
					events.add(String.format(Locale.ROOT, "  ~[%3d:%02d] %s status '%s' pos=(%.0f,%.0f,%.0f) v=%.1f",
							tick / 3000, (tick / 50) % 60, who(i), st, p.x(), p.y(), p.z(), s.speed()));
					lastStatus[i] = st;
				}
			}
			if (n >= 2) {
				double sep = subs.get(0).pose().position().distanceTo(subs.get(1).pose().position());
				minSeparation = Math.min(minSeparation, sep);
			}
			// Torpedo bookkeeping
			for (var t : torpedoes) {
				var info = torps.get(t.id());
				if (info == null) {
					info = new TorpInfo();
					info.id = t.id();
					info.owner = t.ownerId();
					info.launchTick = tick;
					info.launchPos = t.pose().position();
					torps.put(t.id(), info);
					if (info.owner >= 0 && info.owner < 2) {
						launches[info.owner]++;
						if (info.owner != mySlot && !solo) {
							enemyLaunches++;
							if (!"EVADE".equals(lastStatus[mySlot])) {
								pendingEnemyLaunches.add(tick);
							} else {
								reactedLaunches++;
							}
						}
					}
					if (n >= 2) {
						var enemy = subs.get(1 - info.owner);
						info.launchRange = enemy.pose().position().distanceTo(info.launchPos);
						if (info.owner == mySlot && info.launchRange > 4500) {
							phantomShots++;
						}
						ev(tick, String.format(Locale.ROOT, "%s launches T%d at range %.0f (own v=%.1f z=%.0f)",
								who(info.owner), t.id(), info.launchRange, subs.get(info.owner).speed(),
								subs.get(info.owner).pose().position().z()));
					}
				}
				var pos = t.pose().position();
				info.speedSum += t.speed();
				info.speedN++;
				if (t.pingRequested()) {
					info.pings++;
					if (info.firstPingTick < 0 && n >= 2) {
						info.firstPingTick = tick;
						info.firstPingRange = HullGeometry.distanceToHull(pos, subs.get(1 - info.owner));
					}
				}
				for (int i = 0; i < n; i++) {
					double hd = HullGeometry.distanceToHull(pos, subs.get(i));
					if (i == info.owner) {
						if (tick - info.launchTick > 300) {
							info.closestOwnerHull = Math.min(info.closestOwnerHull, hd);
						}
					} else if (hd < info.closestEnemyHull) {
						info.closestEnemyHull = hd;
						info.closestTick = tick;
					}
				}
				if (t.detonated()) {
					StringBuilder sb = new StringBuilder();
					sb.append(String.format(Locale.ROOT, "%s T%d DETONATES (age %ds)", who(info.owner), t.id(),
							(tick - info.launchTick) / 50));
					if (terrain != null) {
						sb.append(String.format(Locale.ROOT, " z %.0f floor %.0f", pos.z(), terrain.elevationAt(pos.x(), pos.y())));
					}
					for (int i = 0; i < n; i++) {
						double hd = HullGeometry.distanceToHull(pos, subs.get(i));
						int dmg = lastHp[i] - subs.get(i).hp();
						sb.append(String.format(Locale.ROOT, " | %s hull %.1fm dmg %d", who(i), hd, dmg));
						if (dmg > 0 && hd < config.blastRadius() + 5) {
							if (i == info.owner) {
								selfHits[info.owner]++;
								selfDamage[info.owner] += dmg;
							} else {
								hitsOnEnemy[info.owner]++;
								damageDealt[info.owner] += dmg;
							}
							if (subs.get(i).hp() <= 0 && deathCause[i].isEmpty()) {
								deathCause[i] = i == info.owner ? "OWN-TORP" : "TORPEDO";
							}
							lastHp[i] = subs.get(i).hp();
						}
					}
					ev(tick, sb.toString());
				}
			}
			// Torpedoes that vanished without detonating
			var alive = new java.util.HashSet<Integer>();
			for (var t : torpedoes) {
				alive.add(t.id());
			}
			for (var it = torps.entrySet().iterator(); it.hasNext();) {
				var e = it.next();
				if (!alive.contains(e.getKey())) {
					var info = e.getValue();
					ev(tick, String.format(Locale.ROOT,
							"  %s T%d gone; closest enemy hull %.1fm @%ds, owner %.0fm; pings %d (first @%ds r=%.0f) avg v %.1f",
							who(info.owner), info.id, info.closestEnemyHull, (info.closestTick - info.launchTick) / 50,
							info.closestOwnerHull, info.pings,
							info.firstPingTick < 0 ? -1 : (info.firstPingTick - info.launchTick) / 50, info.firstPingRange,
							info.speedSum / Math.max(1, info.speedN)));
					it.remove();
				}
			}
			// Other HP changes (terrain, pressure, collisions)
			for (int i = 0; i < n; i++) {
				int hp = subs.get(i).hp();
				if (hp < lastHp[i]) {
					var p = subs.get(i).pose().position();
					ev(tick, String.format(Locale.ROOT, "%s loses %d hp (non-torpedo) at (%.0f,%.0f,%.0f) v=%.1f -> %d",
							who(i), lastHp[i] - hp, p.x(), p.y(), p.z(), subs.get(i).speed(), hp));
					otherDamage[i] += lastHp[i] - hp;
					if (hp <= 0 && deathCause[i].isEmpty()) {
						deathCause[i] = p.z() < -600 ? "CRUSH" : "TERRAIN";
					}
				}
				lastHp[i] = hp;
				if (subs.get(i).forfeited() && deathCause[i].isEmpty()) {
					deathCause[i] = "FORFEIT";
				}
			}
		}

		@Override
		public void onMatchEnd() {
			if (!solo) {
				events.add(String.format(Locale.ROOT, "  pings: ME %d OPP %d | min separation %.0fm", pings[mySlot],
						pings[1 - mySlot], minSeparation));
				events.add(String.format(Locale.ROOT, "  evades: true %d false %d | enemy launches %d reacted %d (avg %.1fs)",
						trueEvades, falseEvades, enemyLaunches, reactedLaunches, reactionSum / Math.max(1, reactedLaunches)));
				for (int i = 0; i < 2; i++) {
					long tot = Math.max(1, slHist[i][0] + slHist[i][1] + slHist[i][2] + slHist[i][3]);
					events.add(String.format(Locale.ROOT,
							"  %s SL <85:%2.0f%% 85-95:%2.0f%% 95-105:%2.0f%% >105:%2.0f%%  avg v %.1f avg z %.0f", who(i),
							100.0 * slHist[i][0] / tot, 100.0 * slHist[i][1] / tot, 100.0 * slHist[i][2] / tot,
							100.0 * slHist[i][3] / tot, speedSum[i] / tot, depthSum[i] / tot));
				}
			}
		}
	}
}
