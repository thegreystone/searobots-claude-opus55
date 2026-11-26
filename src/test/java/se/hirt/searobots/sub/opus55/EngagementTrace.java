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

/** Development tool: prints my state and every enemy torpedo every few seconds. Args: seedHex opponent swap [period]. */
public final class EngagementTrace {
	public static void main(String[] args) {
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		long seed = Long.parseUnsignedLong(args[0], 16);
		var opp = ControllerLoader.resolve(args.length > 1 ? args[1] : "gemini");
		boolean swap = args.length > 2 && Boolean.parseBoolean(args[2]);
		int period = args.length > 3 ? Integer.parseInt(args[3]) : 250;
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(120 * 60 * 50);
		var world = new WorldGenerator().generate(config);
		var mine = new Opus55Submarine();
		int me = swap ? 1 : 0;
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		List<SubmarineController> subs = swap ? List.of(opp.factory().get(), mine) : List.of(mine, opp.factory().get());
		sim.run(world, subs, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> s, List<TorpedoSnapshot> torps) {
				boolean enemyTorp = false;
				for (var tp : torps) {
					if (tp.ownerId() != me) {
						enemyTorp = true;
					}
				}
				if (!enemyTorp || tick % period != 0) {
					return;
				}
				var m = s.get(me);
				var p = m.pose().position();
				var e = s.get(1 - me);
				var ep = e.pose().position();
				StringBuilder sb = new StringBuilder();
				sb.append(String.format(Locale.ROOT,
						"t=%6.1f ME (%5.0f,%5.0f,%4.0f) hdg=%3.0f des=%3.0f safe=%3.0f v=%4.1f SL=%3.0f hp=%4d %-8s | OPP (%5.0f,%5.0f,%4.0f) v=%4.1f %s",
						tick / 50.0, p.x(), p.y(), p.z(), Math.toDegrees(m.pose().heading()),
						Math.toDegrees(mine.diagDesiredHeading), Math.toDegrees(mine.diagSafeHeading), m.speed(),
						m.sourceLevelDb(), m.hp(), m.status(), ep.x(), ep.y(), ep.z(), e.speed(), e.status()));
				for (var tp : torps) {
					if (tp.ownerId() == me) {
						continue;
					}
					var q = tp.pose().position();
					sb.append(String.format(Locale.ROOT, "%n      T%d r=%5.0f brg=%3.0f z=%4.0f v=%4.1f hdg=%3.0f fuel=%3.0f ping=%s",
							tp.id(), p.distanceTo(q), Math.toDegrees(Geo.bearing(p.x(), p.y(), q.x(), q.y())), q.z(), tp.speed(),
							Math.toDegrees(tp.pose().heading()), tp.fuelRemaining(), tp.pingRequested() ? "P" : "-"));
				}
				out.println(sb);
			}

			@Override
			public void onMatchEnd() {
			}
		});
	}
}
