package se.hirt.searobots.sub.opus55;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.TerrainMap;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.engine.ControllerLoader;
import se.hirt.searobots.engine.SimulationListener;
import se.hirt.searobots.engine.SimulationLoop;
import se.hirt.searobots.engine.SubmarineSnapshot;
import se.hirt.searobots.engine.TorpedoSnapshot;
import se.hirt.searobots.engine.WorldGenerator;

/**
 * Development tool: follows my torpedoes for the first {@code seconds} after launch (depth, floor
 * below and ahead, heading, pitch, speed, phase, aim depth). Args: seedHex opponent swap [seconds]
 * [periodTicks].
 */
public final class OwnTorpTrace {
	public static void main(String[] args) throws Exception {
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		long seed = Long.parseUnsignedLong(args[0], 16);
		var opp = ControllerLoader.resolve(args.length > 1 ? args[1] : "gemini");
		boolean swap = args.length > 2 && Boolean.parseBoolean(args[2]);
		double seconds = args.length > 3 ? Double.parseDouble(args[3]) : 40;
		int period = args.length > 4 ? Integer.parseInt(args[4]) : 25;
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(120 * 60 * 50);
		var world = new WorldGenerator().generate(config);
		TerrainMap terrain = world.terrain();
		// -Dsub=<class> selects a variant (default: the league submarine).
		var mine = (Opus55Submarine) Class
				.forName(System.getProperty("sub", Opus55Submarine.class.getName())).getConstructor().newInstance();
		int me = swap ? 1 : 0;
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		Map<Integer, Long> born = new HashMap<>();
		List<SubmarineController> subs = swap ? List.of(opp.factory().get(), mine) : List.of(mine, opp.factory().get());
		sim.run(world, subs, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> s, List<TorpedoSnapshot> torps) {
				for (var tp : torps) {
					if (tp.ownerId() != me) {
						continue;
					}
					long b = born.computeIfAbsent(tp.id(), k -> tick);
					double age = (tick - b) / 50.0;
					boolean last = tp.detonated() || !tp.alive();
					if (age > seconds || (tick % period != 0 && !last)) {
						continue;
					}
					var p = tp.pose().position();
					double h = tp.pose().heading();
					double ahead = Double.NEGATIVE_INFINITY;
					for (double d = 20; d <= 300; d += 20) {
						ahead = Math.max(ahead, terrain.elevationAt(p.x() + Math.sin(h) * d, p.y() + Math.cos(h) * d));
					}
					var m = s.get(me).pose().position();
					out.printf(Locale.ROOT,
							"t=%7.1f T%d age=%5.1f pos=(%5.0f,%5.0f,%4.0f) floor=%4.0f ahead300=%4.0f hdg=%3.0f pitch=%4.0f v=%4.1f %-6s tgtZ=%4.0f | sub z=%4.0f hdg=%3.0f%s%n",
							tick / 50.0, tp.id(), age, p.x(), p.y(), p.z(), terrain.elevationAt(p.x(), p.y()), ahead,
							Math.toDegrees(h), Math.toDegrees(tp.pose().pitch()), tp.speed(), tp.diagPhase(), tp.diagIntZ(),
							m.z(), Math.toDegrees(s.get(me).pose().heading()), last ? "  <== END" : "");
				}
			}

			@Override
			public void onMatchEnd() {
			}
		});
	}
}
