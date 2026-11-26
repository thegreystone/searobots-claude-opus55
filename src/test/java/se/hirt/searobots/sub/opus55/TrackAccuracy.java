package se.hirt.searobots.sub.opus55;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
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

/** Development tool: accuracy of the enemy estimate vs truth, by fix age. Args: opponent games seed. */
public final class TrackAccuracy {
	static final double[] AGE_BUCKETS = {5, 15, 30, 60, 120, 240, 1e9};

	public static void main(String[] args) throws Exception {
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		var opp = ControllerLoader.resolve(args[0]);
		int games = Integer.parseInt(args[1]);
		var rng = new SplittableRandom(Long.parseLong(args[2]));
		long[][] counts = new long[AGE_BUCKETS.length][1];
		double[][] sums = new double[AGE_BUCKETS.length][3]; // err, rangeErrRel, sigma
		List<Future<double[][]>> fs = new ArrayList<>();
		try (var pool = Executors.newFixedThreadPool(12)) {
			for (int g = 0; g < games; g++) {
				long seed = rng.nextLong();
				boolean swap = g % 2 == 1;
				fs.add(pool.submit(() -> run(seed, opp, swap)));
			}
			for (var f : fs) {
				double[][] r = f.get();
				for (int b = 0; b < AGE_BUCKETS.length; b++) {
					counts[b][0] += (long) r[b][0];
					sums[b][0] += r[b][1];
					sums[b][1] += r[b][2];
					sums[b][2] += r[b][3];
				}
			}
		}
		out.println("fixAge<=   samples   meanErr   meanRelRangeErr   meanSigma");
		for (int b = 0; b < AGE_BUCKETS.length; b++) {
			long n = Math.max(1, counts[b][0]);
			out.printf(Locale.ROOT, "%7.0f %9d %9.0f %17.2f %11.0f%n", AGE_BUCKETS[b], counts[b][0], sums[b][0] / n,
					sums[b][1] / n, sums[b][2] / n);
		}
		System.exit(0);
	}

	static double[][] run(long seed, se.hirt.searobots.engine.ControllerLoader.ResolvedController opp, boolean swap) {
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(60 * 60 * 50);
		var world = new WorldGenerator().generate(config);
		var mine = new Opus55Submarine();
		int me = swap ? 1 : 0;
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		List<SubmarineController> subs = swap ? List.of(opp.factory().get(), mine) : List.of(mine, opp.factory().get());
		double[][] acc = new double[AGE_BUCKETS.length][4];
		sim.run(world, subs, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> s, List<TorpedoSnapshot> torps) {
				if (tick % 50 != 0 || s.get(0).hp() <= 0 || s.get(1).hp() <= 0) {
					return;
				}
				var tr = mine.enemyTrack();
				if (!tr.valid) {
					return;
				}
				double now = tick / 50.0;
				var p = s.get(me).pose().position();
				var e = s.get(1 - me).pose().position();
				double err = Math.hypot(tr.x - e.x(), tr.y - e.y());
				double trueRange = Math.hypot(e.x() - p.x(), e.y() - p.y());
				double estRange = Math.hypot(tr.x - p.x(), tr.y - p.y());
				double age = now - tr.fixTime;
				if (age < 1.0 && err > 300 && System.getProperty("badfix") != null) {
					System.err.printf(Locale.ROOT, "BAD FIX seed=%x t=%.0f err=%.0f trueRange=%.0f est=(%.0f,%.0f) true=(%.0f,%.0f) mode=%s torps=%d src=%s%n",
							seed, now, err, trueRange, tr.x, tr.y, e.x(), e.y(), mine.mode(), torps.size(), mine.diagFixSource);
				}
				for (int b = 0; b < AGE_BUCKETS.length; b++) {
					if (age <= AGE_BUCKETS[b]) {
						acc[b][0]++;
						acc[b][1] += err;
						acc[b][2] += Math.abs(estRange - trueRange) / Math.max(trueRange, 1);
						acc[b][3] += tr.sigma;
						break;
					}
				}
			}

			@Override
			public void onMatchEnd() {
			}
		});
		return acc;
	}
}
