package se.hirt.searobots.sub.opus55;

import java.util.List;

import se.hirt.searobots.api.BattleArea;
import se.hirt.searobots.api.PathPlanner;
import se.hirt.searobots.api.TerrainMap;
import se.hirt.searobots.api.Vec3;

/**
 * Terrain and boundary safety for the submarine.
 * <p>
 * A conservative coarse grid (the shallowest floor within each 40 m cell and its neighbours) is
 * built once per match. To choose a heading, the navigator rolls out the boat's own turning
 * dynamics (the same lagged yaw model the helm controls) for each candidate heading and checks
 * that the floor along the curved path can be cleared with the climb rate available at the
 * current speed. The safe candidate closest to the requested heading wins. It also returns the
 * shallowest depth the chosen path needs, so the helm starts climbing early, and keeps the boat
 * well inside the battle area (leaving it forfeits the match).
 */
final class Navigator {
	/** Planning clearance between the hull centre and the sea floor. */
	static final double CLEARANCE = 42.0;
	/** Shallowest depth the boat is willing to run at (surface noise starts at -50 m). */
	static final double SHALLOWEST = -30.0;
	/** Hard clearance over the conservative floor that must never be violated. */
	static final double HARD_CLEARANCE = 16.0;
	/** Conservative floor above which the water is treated as land. */
	static final double IMPASSABLE = -80.0;
	private static final double CELL = 40.0;
	private static final int CANDIDATES = 18; // each side, 10 degree steps
	private static final double STEP = Math.toRadians(10);
	private static final double YAW_TAU = 30.0;

	private final TerrainMap terrain;
	private final BattleArea area;
	private final double areaRadius;
	private final double deepest;
	private final float[] maxFloor;
	private final int cols, rows;
	private final double ox, oy;
	private PathPlanner planner;
	/** Development comparison only (see {@link Tuning#legacyEdgeCost}). */
	boolean legacyEdgeCost;

	// Cached decision
	private long lastEvalTick = Long.MIN_VALUE / 2;
	private double cachedDesired = Double.NaN;
	private double chosen = Double.NaN;
	private double requiredZ = -10000;
	private boolean deviated;
	private double timeToDanger = Double.MAX_VALUE;

	// Rollout outputs
	private double rolloutRequiredZ;

	Navigator(TerrainMap terrain, BattleArea area, double ratedDepth) {
		this.terrain = terrain;
		this.area = area;
		this.areaRadius = area.extent();
		this.deepest = ratedDepth + 30;
		this.ox = terrain.getOriginX();
		this.oy = terrain.getOriginY();
		this.cols = (int) Math.ceil(terrain.worldWidth() / CELL) + 1;
		this.rows = (int) Math.ceil(terrain.worldHeight() / CELL) + 1;
		this.maxFloor = buildMaxFloor();
	}

	private float[] buildMaxFloor() {
		int tc = terrain.getCols(), tr = terrain.getRows();
		double cs = terrain.getCellSize();
		float[] cell = new float[cols * rows];
		java.util.Arrays.fill(cell, (float) terrain.getMinElevation());
		// Max of the fine grid inside each coarse cell.
		for (int r = 0; r < tr; r++) {
			int cr = (int) ((r * cs) / CELL);
			if (cr >= rows) {
				continue;
			}
			for (int c = 0; c < tc; c++) {
				int cc = (int) ((c * cs) / CELL);
				if (cc >= cols) {
					continue;
				}
				float e = (float) terrain.elevationAtGrid(c, r);
				int i = cr * cols + cc;
				if (e > cell[i]) {
					cell[i] = e;
				}
			}
		}
		// Dilate by one coarse cell so a sample anywhere in a cell sees its neighbours' peaks.
		float[] out = new float[cols * rows];
		for (int r = 0; r < rows; r++) {
			for (int c = 0; c < cols; c++) {
				float m = cell[r * cols + c];
				for (int dr = -1; dr <= 1; dr++) {
					int rr = r + dr;
					if (rr < 0 || rr >= rows) {
						continue;
					}
					for (int dc = -1; dc <= 1; dc++) {
						int c2 = c + dc;
						if (c2 < 0 || c2 >= cols) {
							continue;
						}
						float v = cell[rr * cols + c2];
						if (v > m) {
							m = v;
						}
					}
				}
				out[r * cols + c] = m;
			}
		}
		return out;
	}

	/** Conservative (shallowest nearby) floor elevation at a world position. */
	double maxFloorAt(double x, double y) {
		int c = (int) ((x - ox) / CELL);
		int r = (int) ((y - oy) / CELL);
		if (c < 0 || r < 0 || c >= cols || r >= rows) {
			return 0;
		}
		return maxFloor[r * cols + c];
	}

	TerrainMap terrain() {
		return terrain;
	}

	double floorAt(double x, double y) {
		return terrain.elevationAt(x, y);
	}

	PathPlanner planner() {
		if (planner == null) {
			planner = new PathPlanner(terrain, -150.0, 300.0, 100.0);
		}
		return planner;
	}

	List<Vec3> route(double x0, double y0, double x1, double y1, double depth) {
		return planner().findPath(x0, y0, x1, y1, depth, 0.12, 250.0);
	}

	// Route following state
	private List<Vec3> route = List.of();
	private int routeIndex;
	private double routeDestX = Double.NaN, routeDestY = Double.NaN;
	private double routePlannedAt = Double.NEGATIVE_INFINITY;

	/**
	 * Heading toward a destination along a terrain-aware A* route. The route is replanned when the
	 * destination moves, periodically, or when we have strayed from it. Short or clear legs are
	 * flown directly.
	 */
	double headingToward(double x, double y, double destX, double destY, double now) {
		// Cheap per-tick path: reuse the last answer for half a second unless the destination moved.
		if (now - towardTime < 0.5 && Geo.dist(destX, destY, towardDestX, towardDestY) < 50) {
			return towardHeading;
		}
		towardTime = now;
		towardDestX = destX;
		towardDestY = destY;
		towardHeading = computeHeadingToward(x, y, destX, destY, now);
		return towardHeading;
	}

	private double towardTime = Double.NEGATIVE_INFINITY, towardDestX, towardDestY, towardHeading;

	private double computeHeadingToward(double x, double y, double destX, double destY, double now) {
		double direct = Geo.bearing(x, y, destX, destY);
		double dist = Geo.dist(x, y, destX, destY);
		if (dist < 700 || clearLine(x, y, destX, destY, -170)) {
			route = List.of();
			return direct;
		}
		boolean replan = route.isEmpty() || Double.isNaN(routeDestX)
				|| Geo.dist(destX, destY, routeDestX, routeDestY) > 400 || now - routePlannedAt > 90;
		if (!replan && routeIndex < route.size()) {
			var wp = route.get(routeIndex);
			if (Geo.dist(x, y, wp.x(), wp.y()) > 900) {
				replan = true;
			}
		}
		// A* is the most expensive thing we do: never more often than every 20 seconds.
		if (replan && now - routePlannedAt > 20) {
			route = planner().findPath(x, y, destX, destY, -200, 0.12, 250.0);
			routeIndex = 0;
			routeDestX = destX;
			routeDestY = destY;
			routePlannedAt = now;
		}
		if (route.isEmpty()) {
			return direct;
		}
		while (routeIndex < route.size() - 1) {
			var wp = route.get(routeIndex);
			var next = route.get(routeIndex + 1);
			if (Geo.dist(x, y, wp.x(), wp.y()) < 260 || clearLine(x, y, next.x(), next.y(), -150)) {
				routeIndex++;
			} else {
				break;
			}
		}
		var wp = route.get(Math.min(routeIndex, route.size() - 1));
		return Geo.bearing(x, y, wp.x(), wp.y());
	}

	List<Vec3> currentRoute() {
		return route;
	}

	int currentRouteIndex() {
		return routeIndex;
	}

	/**
	 * Applies boundary keeping to a desired heading. Within the soft margin the outward component
	 * is progressively removed; deeper in, the boat turns back toward the centre.
	 */
	double keepInside(double x, double y, double heading, double speed, double desired) {
		double r = Math.hypot(x, y);
		double margin = 900 + 70 * Math.max(speed, 3);
		double soft = areaRadius - margin;
		if (r < soft) {
			return desired;
		}
		double outward = Geo.bearing(0, 0, x, y);
		double inward = Geo.norm(outward + Math.PI);
		double depth = Geo.clamp((r - soft) / (margin * 0.6), 0, 1);
		double off = Geo.diff(desired, outward);
		if (Math.abs(off) >= Math.PI / 2 + depth * Math.PI / 3) {
			return desired;
		}
		double side = Math.abs(off) < 1e-3 ? Math.copySign(1, Geo.diff(heading, outward)) : Math.signum(off);
		double h = Geo.norm(outward + side * (Math.PI / 2 + depth * Math.PI / 3));
		return depth >= 1 ? Geo.lerpAngle(h, inward, 0.5) : h;
	}

	/**
	 * Picks the heading closest to {@code desired} whose rolled-out path stays clear of the floor.
	 * Candidates are scored by collision time (hard clearance), soft-clearance deficit and
	 * deviation. Re-evaluated every 25 ticks, or sooner if the desired heading moves by more than 8
	 * degrees.
	 */
	double safeHeading(
		long tick, double x, double y, double z, double heading, double yawRate, double speed, double desired) {
		boolean stale = tick - lastEvalTick >= 25 || Double.isNaN(cachedDesired)
				|| Math.abs(Geo.diff(desired, cachedDesired)) > Math.toRadians(8);
		if (!stale) {
			return chosen;
		}
		lastEvalTick = tick;
		cachedDesired = desired;
		double v = Math.max(speed, 2.5);
		double bestCost = Double.MAX_VALUE, bestH = desired, bestReq = z, bestDanger = Double.MAX_VALUE;
		for (int k = 0; k <= CANDIDATES; k++) {
			for (int s = (k == 0 ? 1 : -1); s <= 1; s += 2) {
				double h = Geo.norm(desired + s * k * STEP);
				double cost = rollout(x, y, z, heading, yawRate, v, h) + k * STEP * 30;
				if (!Double.isNaN(chosen)) {
					cost += Math.abs(Geo.diff(h, chosen)) * 10;
				}
				if (cost < bestCost) {
					bestCost = cost;
					bestH = h;
					bestReq = rolloutRequiredZ;
					bestDanger = rolloutDanger;
				}
			}
			if (k == 0 && bestCost == 0) {
				break; // the requested heading is perfectly safe
			}
		}
		chosen = bestH;
		requiredZ = bestReq;
		deviated = Math.abs(Geo.diff(bestH, desired)) > 1e-6;
		timeToDanger = bestDanger;
		return chosen;
	}

	private double rolloutDanger;

	/**
	 * Simulates the turn toward {@code target} and the run beyond it, returning a cost: large if the
	 * hard clearance is violated (earlier is worse), otherwise the accumulated soft-clearance deficit.
	 * Sets {@link #rolloutRequiredZ} to the shallowest depth the path needs soon and
	 * {@link #rolloutDanger} to the collision time (MAX_VALUE if none).
	 */
	private double rollout(double x, double y, double z, double heading, double yawRate, double v, double target) {
		double wMax = Helm.maxYawRate(v, 1.0) * 0.85;
		double climb = climbRate(v);
		double horizon = Math.max(700 / v, Math.min(110, 1300 / v));
		double dt = horizon > 120 ? 2.0 : 1.0;
		double h = heading, r = yawRate;
		double px = x, py = y;
		double needSoon = -10000;
		double deficit = 0;
		double hard = 0;
		double decay = dt / YAW_TAU;
		rolloutDanger = Double.MAX_VALUE;
		for (double t = dt; t <= horizon; t += dt) {
			double e = Geo.diff(target, h);
			double ae = Math.abs(e);
			double rTarget = Math.copySign(Math.min(wMax, Math.min(0.8 * Math.sqrt(2 * wMax * ae / YAW_TAU), 0.06 * ae)),
					e);
			double wSteady = Geo.clamp(r + (rTarget - r) * (YAW_TAU / 4.0), -wMax, wMax);
			r += (wSteady - r) * decay;
			h += r * dt;
			px += Math.sin(h) * v * dt;
			py += Math.cos(h) * v * dt;
			double floor = maxFloorAt(px, py);
			double reachable = Math.min(SHALLOWEST, z + climb * t + 4);
			// Leaving the area forfeits the match, so any predicted exit is prohibitive. The margin
			// around the edge grows with the prediction's age (the rollout's error grows too) but
			// stays narrow enough that a U-turn near the edge still beats running into a shoal.
			double edge = area.distanceToBoundary(px, py);
			double edgeMargin = legacyEdgeCost ? 500 : Math.min(400, 120 + 2 * t);
			double shoalWeight = legacyEdgeCost ? 1 : 3;
			double violation = Math.max(0, floor + HARD_CLEARANCE - reachable)
					+ shoalWeight * Math.max(0, floor - IMPASSABLE) + Math.max(0, edgeMargin - edge) * 3
					+ (edge < 0 ? 5000 : 0);
			if (violation > 0) {
				if (rolloutDanger == Double.MAX_VALUE) {
					rolloutDanger = t;
				}
				hard += (5 + violation) * dt * (2 - t / horizon);
			}
			double need = floor + CLEARANCE;
			if (need > reachable) {
				deficit += (need - reachable) * dt / 100.0;
			}
			if (floor > -160) {
				deficit += (floor + 160) * dt / 4000.0; // prefer deep water
			}
			// Depth to hold now so floors in the next minute can be cleared at a relaxed climb rate.
			if (t <= 60) {
				double holdNow = need - climb * t * 0.5;
				if (holdNow > needSoon) {
					needSoon = holdNow;
				}
			}
		}
		rolloutRequiredZ = needSoon;
		return hard > 0 ? 1000 + hard * 4 + deficit : deficit;
	}

	/** Vertical speed available for climbing at a given forward speed (planes plus ballast). */
	static double climbRate(double v) {
		double p = Math.min(Math.toRadians(14), 0.75 * Helm.maxEquilibriumPitch(v, 1.0));
		return 0.5 * v * Math.sin(p) + 0.55;
	}

	boolean deviated() {
		return deviated;
	}

	/** Time (s) until the chosen path becomes unsafe, MAX_VALUE if safe over the horizon. */
	double timeToDanger() {
		return timeToDanger;
	}

	/**
	 * Clamps a desired depth for safety: above the floor needed by the chosen path, above the
	 * local floor, below the surface noise band and above the rated depth.
	 */
	double safeDepth(double x, double y, double desired) {
		double local = maxFloorAt(x, y) + CLEARANCE;
		double d = Math.max(desired, Math.max(local, requiredZ));
		d = Math.max(d, deepest);
		return Math.min(d, SHALLOWEST);
	}

	/** True if a straight line between two points stays in water deeper than {@code minFloor}. */
	boolean clearLine(double x0, double y0, double x1, double y1, double minFloor) {
		double d = Geo.dist(x0, y0, x1, y1);
		int n = Math.max(2, (int) (d / CELL));
		for (int i = 1; i < n; i++) {
			double t = (double) i / n;
			if (maxFloorAt(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t) > minFloor) {
				return false;
			}
		}
		return true;
	}

	/** Acoustic line of sight: true if no terrain rises above the straight 3D path. */
	boolean acousticLineOfSight(double x0, double y0, double z0, double x1, double y1, double z1) {
		double d = Geo.dist(x0, y0, x1, y1);
		int n = Math.max(2, (int) (d / 30));
		for (int i = 1; i < n; i++) {
			double t = (double) i / n;
			double floor = terrain.elevationAt(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t);
			if (floor > z0 + (z1 - z0) * t) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Length (m) of a straight run along a heading before it comes within {@code edgeMargin} of the
	 * boundary or over ground shallower than {@code minFloor}, sampled every 100 m up to {@code max}.
	 */
	double runLength(double x, double y, double heading, double max, double edgeMargin, double minFloor) {
		double sx = Math.sin(heading), sy = Math.cos(heading);
		for (double d = 100; d <= max; d += 100) {
			double px = x + sx * d, py = y + sy * d;
			if (area.distanceToBoundary(px, py) < edgeMargin || maxFloorAt(px, py) > minFloor) {
				return d - 100;
			}
		}
		return max;
	}

	double boundaryDistance(double x, double y) {
		return area.distanceToBoundary(x, y);
	}

	double deepest() {
		return deepest;
	}
}
