package se.hirt.searobots.sub.opus55;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.List;
import java.util.Locale;

import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.engine.ControllerLoader;
import se.hirt.searobots.engine.SimulationListener;
import se.hirt.searobots.engine.SimulationLoop;
import se.hirt.searobots.engine.SubmarineSnapshot;
import se.hirt.searobots.engine.TorpedoSnapshot;
import se.hirt.searobots.engine.WorldGenerator;

/** Development tool: dumps the threat board whenever Opus enters EVADE. Args: seedHex opponent swap. */
public final class ThreatTrace {
	public static void main(String[] args) {
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		long seed = Long.parseUnsignedLong(args[0], 16);
		var opp = ControllerLoader.resolve(args.length > 1 ? args[1] : "default");
		boolean swap = args.length > 2 && Boolean.parseBoolean(args[2]);
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(120 * 60 * 50);
		var world = new WorldGenerator().generate(config);
		var mine = new Opus55Submarine();
		int me = swap ? 1 : 0;
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		List<SubmarineController> subs = swap ? List.of(opp.factory().get(), mine) : List.of(mine, opp.factory().get());
		sim.run(world, subs, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
			String last = "";

			@Override
			public void onTick(long tick, List<SubmarineSnapshot> s, List<TorpedoSnapshot> torps) {
				String st = s.get(me).status();
				if (st.equals("EVADE") && !last.equals("EVADE")) {
					double now = tick / 50.0;
					var self = s.get(me).pose();
					var p = self.position();
					out.printf(Locale.ROOT, "=== EVADE at %.1fs pos=(%.0f,%.0f) hdg=%.0f v=%.1f%n", now, p.x(), p.y(),
							Math.toDegrees(self.heading()), s.get(me).speed());
					var board = mine.threatBoard();
					for (var o : board.own) {
						out.printf(Locale.ROOT, "  own launch age=%.1f claimed=%s subHdg=%.0f aim=%.0f%n", now - o.launchTime,
								o.claimed, Math.toDegrees(o.subHeading), Math.toDegrees(o.aimBearing));
					}
					for (var tr : board.tracks) {
						out.printf(Locale.ROOT,
								"  track brg=%.0f rate=%.2f own=%s hostile=%s rl=%.1f minRl=%.1f first=%.1f upd=%d%n",
								Math.toDegrees(tr.bearing), Math.toDegrees(tr.rate), tr.own, tr.hostile, tr.rl, tr.minRl,
								now - tr.firstSeen, tr.updates);
					}
					for (var tp : torps) {
						var q = tp.pose().position();
						out.printf(Locale.ROOT, "  TRUE torp %d owner=%s brg=%.0f range=%.0f v=%.1f%n", tp.id(),
								tp.ownerId() == me ? "ME" : "OPP", Math.toDegrees(Geo.bearing(p.x(), p.y(), q.x(), q.y())),
								p.distanceTo(q), tp.speed());
					}
					var en = s.get(1 - me).pose().position();
					out.printf(Locale.ROOT, "  enemy brg=%.0f range=%.0f v=%.1f%n", Math.toDegrees(Geo.bearing(p.x(), p.y(), en.x(), en.y())),
							p.distanceTo(en), s.get(1 - me).speed());
				}
				last = st;
			}

			@Override
			public void onMatchEnd() {
			}
		});
	}
}
