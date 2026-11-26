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

/** Development tool: for each of our pings, range to the opponent and whether it launched within 15 s. */
public final class PingResponse {
	public static void main(String[] args) throws Exception {
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		var opp = ControllerLoader.resolve(args[0]);
		int games = Integer.parseInt(args[1]);
		var rng = new SplittableRandom(Long.parseLong(args[2]));
		int[] pings = new int[10], fired = new int[10], pingedBack = new int[10];
		List<Future<int[][]>> fs = new ArrayList<>();
		try (var pool = Executors.newFixedThreadPool(12)) {
			for (int g = 0; g < games; g++) {
				long seed = rng.nextLong();
				boolean swap = g % 2 == 1;
				fs.add(pool.submit(() -> run(seed, opp, swap)));
			}
			for (var f : fs) {
				int[][] r = f.get();
				for (int b = 0; b < 10; b++) {
					pings[b] += r[0][b];
					fired[b] += r[1][b];
					pingedBack[b] += r[2][b];
				}
			}
		}
		out.println("range(km)  ourPings  oppFiredWithin15s  oppPingedWithin3s");
		for (int b = 0; b < 10; b++) {
			out.printf(Locale.ROOT, "%d-%d %10d %10d (%3.0f%%) %10d (%3.0f%%)%n", b, b + 1, pings[b], fired[b],
					100.0 * fired[b] / Math.max(1, pings[b]), pingedBack[b], 100.0 * pingedBack[b] / Math.max(1, pings[b]));
		}
		System.exit(0);
	}

	static int[][] run(long seed, ControllerLoader.ResolvedController opp, boolean swap) {
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(120 * 60 * 50);
		var world = new WorldGenerator().generate(config);
		var mine = new Opus55Submarine();
		int me = swap ? 1 : 0;
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		List<SubmarineController> subs = swap ? List.of(opp.factory().get(), mine) : List.of(mine, opp.factory().get());
		int[][] res = new int[3][10];
		List<long[]> pending = new ArrayList<>(); // tick, bucket, firedFlag, pingFlag
		var seen = new HashSet<Integer>();
		sim.run(world, subs, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> s, List<TorpedoSnapshot> torps) {
				var m = s.get(me);
				var e = s.get(1 - me);
				if (m.hp() <= 0 || e.hp() <= 0) {
					return;
				}
				boolean oppLaunch = false;
				for (var tp : torps) {
					if (seen.add(tp.id()) && tp.ownerId() != me) {
						oppLaunch = true;
					}
				}
				for (var pnd : pending) {
					if (oppLaunch && tick - pnd[0] <= 750) {
						pnd[2] = 1;
					}
					if (e.pingRequested() && tick - pnd[0] <= 150 && tick > pnd[0]) {
						pnd[3] = 1;
					}
				}
				if (m.pingRequested()) {
					double r = m.pose().position().distanceTo(e.pose().position());
					int b = (int) Math.min(9, r / 1000);
					pending.add(new long[] {tick, b, 0, 0});
				}
			}

			@Override
			public void onMatchEnd() {
			}
		});
		for (var pnd : pending) {
			res[0][(int) pnd[1]]++;
			res[1][(int) pnd[1]] += (int) pnd[2];
			res[2][(int) pnd[1]] += (int) pnd[3];
		}
		return res;
	}
}
