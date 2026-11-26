package se.hirt.searobots.sub.opus55;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

class BearingTmaTest {

	/** Static target 3 km north; observer runs two beam legs that reverse its cross-bearing motion. */
	@Test
	void resolvesRangeWithCrossTrackBaseline() {
		var tma = new BearingTma();
		var rng = new Random(1);
		double tx = 0, ty = 3000;
		double ox = -400, oy = 0;
		for (int s = 0; s <= 200; s++) {
			double h = s < 100 ? Math.toRadians(75) : Math.toRadians(-75);
			ox += Math.sin(h) * 4;
			oy += Math.cos(h) * 4;
			double b = Geo.bearing(ox, oy, tx, ty) + Math.toRadians(1) * rng.nextGaussian();
			tma.add(s, ox, oy, b, Math.toRadians(1));
		}
		double b0 = Geo.bearing(ox, oy, tx, ty);
		assertTrue(tma.solve(200, ox, oy, ox + Math.sin(b0) * 5000, oy + Math.cos(b0) * 5000, 0, 0, 4000),
				"should solve: " + tma.failure);
		double err = Math.hypot(tma.x - tx, tma.y - ty);
		System.out.printf("static target: err=%.0f sigmaRange=%.0f sigmaCross=%.0f est=(%.0f,%.0f)%n", err,
				tma.sigmaRange, tma.sigmaCross, tma.x, tma.y);
		assertTrue(err < 600, "error " + err);
	}

	/** Moving target (3 m/s east) 3 km north, observer zig-zagging. */
	@Test
	void tracksMovingTargetWithLegs() {
		var tma = new BearingTma();
		var rng = new Random(2);
		double ox = 0, oy = 0, oh = Math.toRadians(70);
		double tx = 0, ty = 3000;
		for (int s = 0; s <= 240; s++) {
			if (s % 60 == 0) {
				oh = -oh;
			}
			ox += Math.sin(oh) * 4;
			oy += Math.cos(oh) * 4;
			tx += 3;
			double b = Geo.bearing(ox, oy, tx, ty) + Math.toRadians(1) * rng.nextGaussian();
			tma.add(s, ox, oy, b, Math.toRadians(1));
		}
		double b1 = Geo.bearing(ox, oy, tx, ty);
		assertTrue(tma.solve(240, ox, oy, ox + Math.sin(b1) * 1500, oy + Math.cos(b1) * 1500, 0, 0, 4000),
				"should solve: " + tma.failure);
		double err = Math.hypot(tma.x - tx, tma.y - ty);
		System.out.printf("moving target: err=%.0f sigmaRange=%.0f est=(%.0f,%.0f) true=(%.0f,%.0f) v=(%.1f,%.1f)%n", err,
				tma.sigmaRange, tma.x, tma.y, tx, ty, tma.vx, tma.vy);
		assertTrue(err < 900, "error " + err);
	}
}
