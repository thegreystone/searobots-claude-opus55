package se.hirt.searobots.sub.opus55;

/**
 * Small, allocation-free geometry helpers. SeaRobots conventions: x is east, y is north, z is up
 * (negative below the surface). Bearings and headings are radians clockwise from north.
 */
final class Geo {
	static final double TWO_PI = 2.0 * Math.PI;

	private Geo() {
	}

	/** Normalizes an angle to [0, 2pi). */
	static double norm(double a) {
		double r = a % TWO_PI;
		return r < 0 ? r + TWO_PI : r;
	}

	/** Signed smallest difference {@code to - from}, in (-pi, pi]. */
	static double diff(double to, double from) {
		double d = norm(to - from);
		return d > Math.PI ? d - TWO_PI : d;
	}

	/** Bearing from (x0, y0) to (x1, y1). */
	static double bearing(double x0, double y0, double x1, double y1) {
		return norm(Math.atan2(x1 - x0, y1 - y0));
	}

	static double dist(double x0, double y0, double x1, double y1) {
		return Math.hypot(x1 - x0, y1 - y0);
	}

	static double clamp(double v, double lo, double hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}

	/** Linear interpolation between two angles along the shortest arc. */
	static double lerpAngle(double from, double to, double t) {
		return norm(from + diff(to, from) * t);
	}

	/**
	 * Time at which two points moving with constant velocities are closest (clamped to be
	 * non-negative). Positions and velocities are relative: (rx, ry, rz) = target - self and (vx,
	 * vy, vz) = vTarget - vSelf.
	 */
	static double timeOfClosestApproach(double rx, double ry, double rz, double vx, double vy, double vz) {
		double vv = vx * vx + vy * vy + vz * vz;
		if (vv < 1e-9) {
			return 0;
		}
		return Math.max(0, -(rx * vx + ry * vy + rz * vz) / vv);
	}

	/**
	 * Smallest positive time for a pursuer at the origin moving at {@code speed} to meet a target at
	 * (rx, ry) moving with (vx, vy). Returns NaN when no intercept exists.
	 */
	static double interceptTime(double rx, double ry, double vx, double vy, double speed) {
		double a = vx * vx + vy * vy - speed * speed;
		double b = 2 * (rx * vx + ry * vy);
		double c = rx * rx + ry * ry;
		if (Math.abs(a) < 1e-9) {
			if (Math.abs(b) < 1e-9) {
				return Double.NaN;
			}
			double t = -c / b;
			return t > 0 ? t : Double.NaN;
		}
		double disc = b * b - 4 * a * c;
		if (disc < 0) {
			return Double.NaN;
		}
		double sq = Math.sqrt(disc);
		double t1 = (-b - sq) / (2 * a);
		double t2 = (-b + sq) / (2 * a);
		double t = Double.MAX_VALUE;
		if (t1 > 0) {
			t = t1;
		}
		if (t2 > 0 && t2 < t) {
			t = t2;
		}
		return t == Double.MAX_VALUE ? Double.NaN : t;
	}
}
