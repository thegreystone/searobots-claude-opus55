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

/** Development tool: my state every period ticks in [from, to] s. Args: seedHex opp swap from to [periodTicks]. */
public final class GameTrace {
	public static void main(String[] args) {
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		long seed = Long.parseUnsignedLong(args[0], 16);
		var opp = ControllerLoader.resolve(args[1]);
		boolean swap = Boolean.parseBoolean(args[2]);
		double from = Double.parseDouble(args[3]), to = Double.parseDouble(args[4]);
		int period = args.length > 5 ? Integer.parseInt(args[5]) : 250;
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks((int) (to * 50) + 10);
		var world = new WorldGenerator().generate(config);
		var mine = new Opus55Submarine();
		int me = swap ? 1 : 0;
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		List<SubmarineController> subs = swap ? List.of(opp.factory().get(), mine) : List.of(mine, opp.factory().get());
		sim.run(world, subs, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
			int lastHp = 1000;

			@Override
			public void onTick(long tick, List<SubmarineSnapshot> s, List<TorpedoSnapshot> torps) {
				double t = tick / 50.0;
				var m = s.get(me);
				boolean event = m.hp() != lastHp || m.forfeited();
				lastHp = m.hp();
				if (t < from || t > to || (tick % period != 0 && !event)) {
					return;
				}
				var p = m.pose().position();
				var e = s.get(1 - me).pose().position();
				int mineT = 0, theirs = 0;
				for (var tp : torps) {
					if (tp.ownerId() == me) {
						mineT++;
					} else {
						theirs++;
					}
				}
				var nav = mine.navigator();
				out.printf(Locale.ROOT,
						"t=%6.1f %-7s pos=(%5.0f,%5.0f,%4.0f) r0=%4.0f hdg=%3.0f des=%3.0f safe=%3.0f v=%4.1f floor=%5.0f hp=%4d torps %d/%d | enemy r=%5.0f %s%s%n",
						t, m.status(), p.x(), p.y(), p.z(), Math.hypot(p.x(), p.y()), Math.toDegrees(m.pose().heading()),
						Math.toDegrees(mine.diagDesiredHeading), Math.toDegrees(mine.diagSafeHeading), m.speed(),
						nav.floorAt(p.x(), p.y()), m.hp(), mineT, theirs, p.distanceTo(e), s.get(1 - me).status(),
						m.forfeited() ? " <<< FORFEIT" : (event ? " <<< HP" : ""));
			}

			@Override
			public void onMatchEnd() {
			}
		});
	}
}
