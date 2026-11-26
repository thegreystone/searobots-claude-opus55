package se.hirt.searobots.sub.opus55;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.engine.ControllerLoader;
import se.hirt.searobots.engine.SimulationListener;
import se.hirt.searobots.engine.SimulationLoop;
import se.hirt.searobots.engine.SubmarineSnapshot;
import se.hirt.searobots.engine.TorpedoSnapshot;
import se.hirt.searobots.engine.WorldGenerator;

/**
 * Development tool: for every opponent torpedo launch, what did we do in the preceding 20 s (pinged,
 * max source level, our own launches) and what did the opponent do (its pings)? Args: opponent games seed.
 */
public final class FireTriggers {
	public static void main(String[] args) throws Exception {
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		var opp = ControllerLoader.resolve(args[0]);
		int games = Integer.parseInt(args[1]);
		var rng = new SplittableRandom(Long.parseLong(args[2]));
		List<Future<List<String>>> fs = new ArrayList<>();
		try (var pool = Executors.newFixedThreadPool(12)) {
			for (int g = 0; g < games; g++) {
				long seed = rng.nextLong();
				boolean swap = g % 2 == 1;
				int gi = g;
				fs.add(pool.submit(() -> run(gi, seed, opp, swap)));
			}
			for (var f : fs) {
				for (String line : f.get()) {
					out.println(line);
				}
			}
		}
		System.exit(0);
	}

	static List<String> run(int g, long seed, ControllerLoader.ResolvedController opp, boolean swap) {
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(120 * 60 * 50);
		var world = new WorldGenerator().generate(config);
		var mine = new Opus55Submarine();
		int me = swap ? 1 : 0;
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		List<SubmarineController> subs = swap ? List.of(opp.factory().get(), mine) : List.of(mine, opp.factory().get());
		List<String> lines = new ArrayList<>();
		double[] mySl = new double[2000]; // ring of last 40 s at 50 Hz (every tick)
		long[] myPingTick = {-100000};
		long[] oppPingTick = {-100000};
		long[] myLaunchTick = {-100000};
		var seen = new HashSet<Integer>();
		sim.run(world, subs, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> s, List<TorpedoSnapshot> torps) {
				var m = s.get(me);
				mySl[(int) (tick % 2000)] = m.sourceLevelDb();
				if (m.pingRequested()) {
					myPingTick[0] = tick;
				}
				if (s.get(1 - me).pingRequested()) {
					oppPingTick[0] = tick;
				}
				for (var tp : torps) {
					if (seen.add(tp.id())) {
						if (tp.ownerId() == me) {
							myLaunchTick[0] = tick;
							continue;
						}
						double maxSl = 0;
						for (int k = 0; k < 1000 && k <= tick; k++) {
							maxSl = Math.max(maxSl, mySl[(int) ((tick - k) % 2000)]);
						}
						var p = m.pose().position();
						var e = s.get(1 - me).pose().position();
						lines.add(String.format(Locale.ROOT,
								"g%02d t=%5.0f range=%5.0f | my ping %5.0fs ago | my launch %5.0fs ago | opp ping %5.0fs ago | my max SL(20s)=%3.0f my status %s",
								g, tick / 50.0, p.distanceTo(e), (tick - myPingTick[0]) / 50.0, (tick - myLaunchTick[0]) / 50.0,
								(tick - oppPingTick[0]) / 50.0, maxSl, m.status()));
					}
				}
			}

			@Override
			public void onMatchEnd() {
			}
		});
		return lines;
	}
}
