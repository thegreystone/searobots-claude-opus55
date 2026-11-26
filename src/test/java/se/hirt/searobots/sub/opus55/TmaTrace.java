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

/** Development tool: bearings-only TMA vs truth every 10 s. Args: seedHex opponent swap maxMinutes. */
public final class TmaTrace {
	public static void main(String[] args) {
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		long seed = Long.parseUnsignedLong(args[0], 16);
		var opp = ControllerLoader.resolve(args[1]);
		boolean swap = Boolean.parseBoolean(args[2]);
		int minutes = Integer.parseInt(args[3]);
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(minutes * 60 * 50);
		var world = new WorldGenerator().generate(config);
		var mine = new Opus55Submarine();
		int me = swap ? 1 : 0;
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		List<SubmarineController> subs = swap ? List.of(opp.factory().get(), mine) : List.of(mine, opp.factory().get());
		sim.run(world, subs, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> s, List<TorpedoSnapshot> torps) {
				if (tick % 500 != 0) {
					return;
				}
				var tr = mine.enemyTrack();
				var p = s.get(me).pose().position();
				var e = s.get(1 - me).pose().position();
				double trueRange = Math.hypot(e.x() - p.x(), e.y() - p.y());
				double trueBrg = Math.toDegrees(Geo.bearing(p.x(), p.y(), e.x(), e.y()));
				var tma = tr.tma;
				out.printf(Locale.ROOT,
						"t=%5.0f %-7s v=%4.1f hdg=%3.0f | true r=%5.0f b=%3.0f enemyV=%4.1f SL=%3.0f | track %s r=%5.0f sig=%5.0f fixAge=%5.0f bAge=%4.0f | tma n=%2d %s r=%5.0f sR=%5.0f sX=%4.0f%n",
						tick / 50.0, mine.mode(), s.get(me).speed(), Math.toDegrees(s.get(me).pose().heading()), trueRange,
						trueBrg, s.get(1 - me).speed(), s.get(1 - me).sourceLevelDb(), tr.valid ? "V" : "-",
						tr.valid ? Math.hypot(tr.x - p.x(), tr.y - p.y()) : 0, tr.sigma, Math.min(9999, tick / 50.0 - tr.fixTime),
						Math.min(999, tick / 50.0 - tr.bearingTime), tma.samples(), tma.valid ? "V" : "-",
						tma.valid ? Math.hypot(tma.x - p.x(), tma.y - p.y()) : 0, tma.sigmaRange, tma.sigmaCross);
			}

			@Override
			public void onMatchEnd() {
			}
		});
	}
}
