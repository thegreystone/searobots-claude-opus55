package se.hirt.searobots.sub.opus55;

import java.io.PrintStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.engine.ControllerLoader;
import se.hirt.searobots.engine.SimulationListener;
import se.hirt.searobots.engine.SimulationLoop;
import se.hirt.searobots.engine.SimulationLoop.ControllerLimits;
import se.hirt.searobots.engine.SubmarineSnapshot;
import se.hirt.searobots.engine.TorpedoSnapshot;
import se.hirt.searobots.engine.WorldGenerator;

/**
 * Development tool: replays one spar game (same seed and slot) against a pool opponent and prints a
 * ground-truth timeline: both boats, every torpedo in the water (physical state only), and our own
 * internal state (mode, enemy estimate, threat board). Opponent internals are never read.
 * <p>
 * Arguments: {@code opp=<slug|claude|codex|gemini>} {@code seed=<hex>} {@code slot=<0|1>} (our slot)
 * {@code every=<s>} {@code from=<s>} {@code to=<s>} {@code pool=<dir>} {@code minutes=<n>}.
 */
public final class PoolTrace {
	public static void main(String[] args) throws Exception {
		Map<String, String> o = new LinkedHashMap<>();
		for (String a : args) {
			int eq = a.indexOf('=');
			if (eq > 0) {
				o.put(a.substring(0, eq), a.substring(eq + 1));
			}
		}
		String opp = o.getOrDefault("opp", "gemini");
		long seed = Long.parseUnsignedLong(o.getOrDefault("seed", "1234").replace("0x", ""), 16);
		int slot = Integer.parseInt(o.getOrDefault("slot", "0"));
		double every = Double.parseDouble(o.getOrDefault("every", "5"));
		double from = Double.parseDouble(o.getOrDefault("from", "0"));
		double to = Double.parseDouble(o.getOrDefault("to", "1e9"));
		int minutes = Integer.parseInt(o.getOrDefault("minutes", "120"));
		String pool = o.getOrDefault("pool",
				"C:/Users/Marcus/git/me/searobots-league-impl/.work/hillclimb/pools/ai-league-2026-12-v0.1.5");
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));

		Supplier<SubmarineController> oppFactory = opponent(opp, Path.of(pool));
		MatchConfig config = MatchConfig.withDefaults(seed).withMatchDurationTicks(minutes * 60 * 50);
		var world = new WorldGenerator().generate(config);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		sim.setControllerLimits(ControllerLimits.leagueDefaults());
		sim.setTicksAfterDecision(0L);
		Opus55Submarine me = new Opus55Submarine();
		me.diagSonar = o.containsKey("sonar");
		SubmarineController them = oppFactory.get();
		SubmarineController c0 = slot == 0 ? me : them;
		SubmarineController c1 = slot == 0 ? them : me;
		int meIdx = slot;
		Map<Integer, String> lastTorp = new HashMap<>();
		Map<Integer, Double> minDist = new HashMap<>();
		sim.run(world, List.of(c0, c1), List.of(VehicleConfig.submarine(), VehicleConfig.submarine()),
				new SimulationListener() {
					long lastPrint = -1;
					Opus55Submarine.Mode lastMode = null;
					double lastMissPrint = -1e9;
					double evStart = -1, evMinD = 1e9;
					boolean evReal = false;
					final boolean stats = o.containsKey("evstats");
					final Map<Integer, Double> prevD = new HashMap<>();
					final Map<String, Double> ownHos = new HashMap<>();
					double lastOwnHosPrint = -1e9;
					double endT;
					int endMyHp = -1, endOppHp = -1;

					@Override
					public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
						double t = tick * 0.02;
						if (subs.size() < 2) {
							return;
						}
						SubmarineSnapshot a = subs.get(meIdx), b = subs.get(1 - meIdx);
						int meId = a.id();
						endT = t;
						endMyHp = a.hp();
						endOppHp = b.hp();
						for (TorpedoSnapshot tp : torps) {
							SubmarineSnapshot victim = tp.ownerId() == meId ? b : a;
							double d = dist(tp.pose().position().x(), tp.pose().position().y(), tp.pose().position().z(),
									victim);
							minDist.merge(tp.id(), d, Math::min);
							if (!lastTorp.containsKey(tp.id())) {
								lastTorp.put(tp.id(), "");
								if (t >= from && t <= to) {
									var pa = a.pose().position();
									var pb = b.pose().position();
									double brg = Math.atan2(pb.x() - pa.x(), pb.y() - pa.y());
									double rel = Math.toDegrees(Math.abs(Math.atan2(Math.sin(a.pose().heading() - brg),
											Math.cos(a.pose().heading() - brg))));
									out.printf(Locale.ROOT, "[%s] LAUNCH #%d by %s at (%.0f,%.0f,%.0f) hdg=%.0f | r=%.0f myMode=%s mySpd=%.1f myRelToOpp=%.0f myR=%.0f oppAsp=%.0f oppSpd=%.1f %s%n",
											ts(t), tp.id(), tp.ownerId() == meId ? "ME" : "OPP", tp.pose().position().x(),
											tp.pose().position().y(), tp.pose().position().z(), Math.toDegrees(tp.pose().heading()),
											Math.hypot(pa.x() - pb.x(), pa.y() - pb.y()), me.mode(), a.speed(), rel,
											Math.hypot(pa.x(), pa.y()),
											Math.toDegrees(Math.abs(Math.atan2(Math.sin(b.pose().heading() - (brg + Math.PI)),
													Math.cos(b.pose().heading() - (brg + Math.PI))))),
											b.speed(), tp.ownerId() == meId ? me.diagShot : oppLaunchState(me, a, t));
								}
							}
							if (!stats && (!tp.alive() || tp.detonated()) && !"dead".equals(lastTorp.get(tp.id()))) {
								lastTorp.put(tp.id(), "dead");
								out.printf(Locale.ROOT, "[%s] END #%d %s det=%b at (%.0f,%.0f,%.0f) dVictim=%.0f minD=%.0f fuel=%.0f hp=%d%n",
										ts(t), tp.id(), tp.ownerId() == meId ? "ME" : "OPP", tp.detonated(),
										tp.pose().position().x(), tp.pose().position().y(), tp.pose().position().z(), d,
										minDist.get(tp.id()), tp.fuelRemaining(), tp.hp());
							}
						}
						if (o.containsKey("ownhos") && ((long) (t * 50)) % 25 == 0) {
							// Ground truth for each hostile-flagged track: the torpedo nearest its bearing.
							var pa = a.pose().position();
							for (ThreatBoard.Track tr : me.threatBoard().tracks) {
								if (!tr.hostile) {
									continue;
								}
								double bestOff = 1e9;
								boolean mine = false;
								for (TorpedoSnapshot tp : torps) {
									if (!tp.alive() || tp.detonated()) {
										continue;
									}
									var p = tp.pose().position();
									double brg = Math.atan2(p.x() - pa.x(), p.y() - pa.y());
									double off = Math.abs(Math.atan2(Math.sin(brg - tr.bearing), Math.cos(brg - tr.bearing)));
									if (off < bestOff) {
										bestOff = off;
										mine = tp.ownerId() == meId;
									}
								}
								String k = bestOff > Math.toRadians(10) ? "none" : mine ? "own" : "enemy";
								ownHos.merge(k, 0.5, Double::sum);
								if (k.equals("own") && t - lastOwnHosPrint > 10) {
									lastOwnHosPrint = t;
									double sinceLaunch = 1e9;
									for (var ow : me.threatBoard().own) {
										sinceLaunch = Math.min(sinceLaunch, tr.firstSeen - ow.launchTime >= 0 ? tr.firstSeen - ow.launchTime : 1e9);
									}
									out.printf(Locale.ROOT, "OWNHOS %s t=%s mode=%s brg=%.0f age=%.0f bornAfterLaunch=%.0f upd=%d cls=%b%n", opp, ts(t),
											me.mode(), Math.toDegrees(tr.bearing), t - tr.firstSeen, sinceLaunch, tr.updates, tr.classified);
								}
							}
						}
						if (stats) {
							// Is a hostile torpedo really threatening us: within 6 km and closing?
							boolean real = false;
							double minD = 1e9;
							for (TorpedoSnapshot tp : torps) {
								if (tp.ownerId() == meId || !tp.alive() || tp.detonated()) {
									continue;
								}
								double d = dist(tp.pose().position().x(), tp.pose().position().y(), tp.pose().position().z(), a);
								Double pd = prevD.put(tp.id(), d);
								minD = Math.min(minD, d);
								if (d < 6000 && pd != null && pd - d > 0.05 && d < tp.fuelRemaining() * 23 + 300) {
									real = true;
								}
							}
							var m = me.mode();
							if (m == Opus55Submarine.Mode.EVADE && lastMode != Opus55Submarine.Mode.EVADE) {
								out.printf(Locale.ROOT, "EVSTART %s t=%s from=%s%n", opp, ts(t), lastMode);
								evStart = t;
								evMinD = 1e9;
								evReal = false;
							}
							if (m == Opus55Submarine.Mode.EVADE) {
								evMinD = Math.min(evMinD, minD);
								evReal |= real;
							}
							if (m != Opus55Submarine.Mode.EVADE && lastMode == Opus55Submarine.Mode.EVADE) {
								out.printf(Locale.ROOT, "EV %s %s start=%s dur=%.0f minD=%.0f%n", opp, evReal ? "REAL" : "FALSE", ts(evStart),
										t - evStart, evMinD);
							}
							if (real && m != Opus55Submarine.Mode.EVADE && minD < 3000 && t - lastMissPrint > 20) {
								lastMissPrint = t;
								out.printf(Locale.ROOT, "MISS %s t=%s mode=%s minD=%.0f%n", opp, ts(t), m, minD);
							}
							lastMode = m;
							return;
						}
						long slotNo = (long) Math.floor(t / every);
						if (slotNo == lastPrint || t < from || t > to) {
							return;
						}
						lastPrint = slotNo;
						var pa = a.pose().position();
						var pb = b.pose().position();
						StringBuilder sb = new StringBuilder();
						sb.append(String.format(Locale.ROOT,
								"[%s] ME (%.0f,%.0f,%.0f) h=%.0f v=%.1f hp=%d %s | OPP (%.0f,%.0f,%.0f) h=%.0f v=%.1f hp=%d \"%s\" r=%.0f", ts(t),
								pa.x(), pa.y(), pa.z(), Math.toDegrees(a.pose().heading()), a.speed(), a.hp(), a.status(),
								pb.x(), pb.y(), pb.z(), Math.toDegrees(b.pose().heading()), b.speed(), b.hp(), b.status(),
								Math.hypot(pa.x() - pb.x(), pa.y() - pb.y())));
						sb.append(String.format(Locale.ROOT, " dh=%.0f sh=%.0f ds=%.0f",
								(Math.toDegrees(me.diagDesiredHeading) + 360) % 360,
								(Math.toDegrees(me.diagSafeHeading) + 360) % 360, me.diagDesiredSpeed));
						EnemyTrack e = me.enemyTrack();
						if (e.valid) {
							sb.append(String.format(Locale.ROOT, " | est err=%.0f sig=%.0f", Math.hypot(e.x - pb.x(), e.y - pb.y()),
									e.sigma));
						}
						ThreatBoard tb = me.threatBoard();
						if (tb.anyHostileRecently(t, 3)) {
							sb.append(String.format(Locale.ROOT, " | hostile brg=%.0f",
									Math.toDegrees(tb.hostileBearing)));
						}
						if (o.containsKey("tracks")) {
							for (ThreatBoard.Track tr : tb.tracks) {
								sb.append(String.format(Locale.ROOT, " [%.0f%s%s age=%.0f]", Math.toDegrees(tr.bearing),
										tr.own ? " own" : "", tr.hostile ? " HOS" : "", t - tr.firstSeen));
							}
						}
						if (me.diagSonar) {
							sb.append(" | C:").append(me.diagContacts);
							sb.append(" | F:").append(me.diagFixSource);
							me.diagFixSource = "";
						}
						out.println(sb);
						for (TorpedoSnapshot tp : torps) {
							if (!tp.alive()) {
								continue;
							}
							var p = tp.pose().position();
							boolean mine = tp.ownerId() == meId;
							SubmarineSnapshot victim = mine ? b : a;
							double brgFromMe = Math.toDegrees(Math.atan2(p.x() - pa.x(), p.y() - pa.y()));
							out.printf(Locale.ROOT, "      #%d %s (%.0f,%.0f,%.0f) h=%.0f v=%.1f fuel=%.0f dVictim=%.0f brgFromMe=%.0f%s%n",
									tp.id(), mine ? "ME " : "OPP", p.x(), p.y(), p.z(), Math.toDegrees(tp.pose().heading()),
									tp.speed(), tp.fuelRemaining(), dist(p.x(), p.y(), p.z(), victim), (brgFromMe + 360) % 360,
									mine ? " " + tp.diagPhase() : "");
						}
					}

					@Override
					public void onMatchEnd() {
						out.printf(Locale.ROOT, "RESULT t=%.0f myHp=%d oppHp=%d %s%n", endT, endMyHp, endOppHp,
								endMyHp > 0 && endOppHp <= 0 ? "WIN" : endMyHp <= 0 && endOppHp > 0 ? "LOSS" : endMyHp <= 0 ? "MK" : "TIMEOUT");
						if (o.containsKey("ownhos")) {
							out.printf(Locale.ROOT, "HOSSEC %s own=%.0f enemy=%.0f none=%.0f%n", opp, ownHos.getOrDefault("own", 0.0),
									ownHos.getOrDefault("enemy", 0.0), ownHos.getOrDefault("none", 0.0));
						}
					}
				});
		out.println("END");
	}

	static String oppLaunchState(Opus55Submarine me, SubmarineSnapshot a, double t) {
		var e = me.enemyTrack();
		var p = a.pose().position();
		return "trk=" + e.valid + " sig=" + Math.round(e.sigma) + " estR="
				+ (e.valid ? Math.round(Math.hypot(e.x - p.x(), e.y - p.y())) : -1) + " own="
				+ me.threatBoard().ownInWater(t) + " left=" + me.diagTorpsLeft + " sinceSalvo=" + Math.round(t - me.diagLastSalvo);
	}

	static double dist(double x, double y, double z, SubmarineSnapshot s) {
		var p = s.pose().position();
		return Math.sqrt((x - p.x()) * (x - p.x()) + (y - p.y()) * (y - p.y()) + (z - p.z()) * (z - p.z()));
	}

	static String ts(double t) {
		int s = (int) t;
		return String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60);
	}

	static Supplier<SubmarineController> opponent(String slug, Path pool) throws Exception {
		if (slug.equals("claude") || slug.equals("codex") || slug.equals("gemini") || slug.equals("default")) {
			var rc = ControllerLoader.resolve(slug);
			return rc.factory();
		}
		String json = Files.readString(pool.resolve("pool.json"));
		int i = json.indexOf("\"slug\" : \"" + slug + "\"");
		if (i < 0) {
			throw new IllegalArgumentException("unknown opponent " + slug);
		}
		String cls = field(json, i, "controllerClass");
		String jar = field(json, i, "jarFile");
		URLClassLoader cl = new URLClassLoader(new URL[] {pool.resolve(jar).toUri().toURL()},
				PoolTrace.class.getClassLoader());
		Class<?> c = cl.loadClass(cls);
		return () -> {
			try {
				return (SubmarineController) c.getDeclaredConstructor().newInstance();
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		};
	}

	private static String field(String json, int from, String name) {
		int k = json.indexOf("\"" + name + "\" : \"", from);
		int s = k + name.length() + 6;
		return json.substring(s, json.indexOf('"', s));
	}

	static List<String> unused() {
		return new ArrayList<>();
	}
}
