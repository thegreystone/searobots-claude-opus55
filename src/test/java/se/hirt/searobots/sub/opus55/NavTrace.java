package se.hirt.searobots.sub.opus55;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.List;
import java.util.Locale;

import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.engine.SimulationListener;
import se.hirt.searobots.engine.SimulationLoop;
import se.hirt.searobots.engine.SubmarineSnapshot;
import se.hirt.searobots.engine.TorpedoSnapshot;
import se.hirt.searobots.engine.WorldGenerator;

/** Development tool: per-second navigation trace of a solo run. Args: seedHex fromSec toSec. */
public final class NavTrace {
	public static void main(String[] args) {
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		long seed = Long.parseUnsignedLong(args[0], 16);
		int from = Integer.parseInt(args[1]), to = Integer.parseInt(args[2]);
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks((to + 1) * 50);
		var world = new WorldGenerator().generate(config);
		var sub = new Opus55Submarine();
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		sim.run(world, List.of(sub), List.of(VehicleConfig.submarine()), new SimulationListener() {
			int lastHp = 1000;

			@Override
			public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
				var s = subs.getFirst();
				var p = s.pose().position();
				boolean hit = s.hp() < lastHp;
				lastHp = s.hp();
				if ((tick % 50 == 0 && tick >= from * 50L) || hit) {
					var nav = sub.navigator();
					out.printf(Locale.ROOT,
							"t=%5.1f pos=(%6.0f,%6.0f,%5.0f) hdg=%5.1f pitch=%5.1f v=%4.1f floor=%6.0f maxF=%6.0f | des=%5.1f safe=%5.1f dz=%5.0f ttd=%s mode=%s %s hp=%d%n",
							tick / 50.0, p.x(), p.y(), p.z(), Math.toDegrees(s.pose().heading()),
							Math.toDegrees(s.pose().pitch()), s.speed(), world.terrain().elevationAt(p.x(), p.y()),
							nav.maxFloorAt(p.x(), p.y()), Math.toDegrees(sub.diagDesiredHeading),
							Math.toDegrees(sub.diagSafeHeading), sub.diagSafeDepth,
							nav.timeToDanger() == Double.MAX_VALUE ? "inf" : String.format(Locale.ROOT, "%.0f", nav.timeToDanger()),
							sub.mode(), hit ? "<<< HIT" : "", s.hp());
				}
			}

			@Override
			public void onMatchEnd() {
			}
		});
	}
}
