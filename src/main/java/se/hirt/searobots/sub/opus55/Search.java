package se.hirt.searobots.sub.opus55;

import se.hirt.searobots.api.TerrainMap;

/**
 * Area search for an enemy we have never heard (or lost long ago).
 * <p>
 * Sound does not pass through terrain: a ridge between two boats hides even an active ping. So the
 * search is planned over acoustic line of sight. At match start a grid of vantage points in
 * navigable water and a coarser grid of target cells are laid over the battle area, and for every
 * vantage point the set of cells it can see is recorded. A probability map of where the enemy may
 * be starts uniform over the water; cells in view lose most of their probability (all visible cells
 * when we ping, nearby visible ones while listening), and the map slowly diffuses as the enemy
 * moves. The next vantage point is the one that sees the most probability per minute of travel.
 */
final class Search {
	private static final double VANTAGE_STEP = 700;
	private static final double TARGET_STEP = 800;
	private static final double LISTEN_RANGE = 1500;
	private static final double DIFFUSE_PERIOD = 30;
	private static final double DIFFUSE_RATE = 0.12;

	private final double[] vx, vy;
	private final double[] tx, ty;
	private final long[][] visible;
	private final double[] prob;
	private final int[][] neighbours;
	private final double[] visitedAt;
	private final int[] failures;
	private final int[][] edges;
	private final int words;
	private double lastDiffuse;

	Search(Navigator nav, double areaRadius) {
		TerrainMap terrain = nav.terrain();
		double vr = areaRadius - 1150;
		int n = (int) Math.ceil(vr / VANTAGE_STEP);
		double[] bx = new double[(2 * n + 1) * (2 * n + 1)], by = new double[bx.length];
		int nv = 0;
		for (int i = -n; i <= n; i++) {
			for (int j = -n; j <= n; j++) {
				double x = i * VANTAGE_STEP, y = j * VANTAGE_STEP;
				if (Math.hypot(x, y) > vr || nav.maxFloorAt(x, y) > -110) {
					continue;
				}
				bx[nv] = x;
				by[nv] = y;
				nv++;
			}
		}
		vx = java.util.Arrays.copyOf(bx, nv);
		vy = java.util.Arrays.copyOf(by, nv);
		double tr = areaRadius - 300;
		int m = (int) Math.ceil(tr / TARGET_STEP);
		double[] cx = new double[(2 * m + 1) * (2 * m + 1)], cy = new double[cx.length];
		int nt = 0;
		for (int i = -m; i <= m; i++) {
			for (int j = -m; j <= m; j++) {
				double x = i * TARGET_STEP, y = j * TARGET_STEP;
				// A boat can only be where the water is deep enough to float it.
				if (Math.hypot(x, y) > tr || terrain.elevationAt(x, y) > -25) {
					continue;
				}
				cx[nt] = x;
				cy[nt] = y;
				nt++;
			}
		}
		tx = java.util.Arrays.copyOf(cx, nt);
		ty = java.util.Arrays.copyOf(cy, nt);
		neighbours = new int[nt][];
		for (int k = 0; k < nt; k++) {
			int[] nb = new int[4];
			int c = 0;
			for (int q = 0; q < nt; q++) {
				if (q != k && Math.abs(tx[q] - tx[k]) + Math.abs(ty[q] - ty[k]) < TARGET_STEP * 1.1) {
					nb[c++] = q;
				}
			}
			neighbours[k] = java.util.Arrays.copyOf(nb, c);
		}
		words = (nt + 63) / 64;
		visible = new long[nv][words];
		double[] tz = new double[nt];
		for (int k = 0; k < nt; k++) {
			tz[k] = Math.max(terrain.elevationAt(tx[k], ty[k]) + 30, -120);
		}
		for (int v = 0; v < nv; v++) {
			double z0 = Math.max(nav.maxFloorAt(vx[v], vy[v]) + 50, -220);
			for (int k = 0; k < nt; k++) {
				if (lineOfSight(terrain, vx[v], vy[v], z0, tx[k], ty[k], tz[k])) {
					visible[v][k >> 6] |= 1L << (k & 63);
				}
			}
		}
		prob = new double[nt];
		java.util.Arrays.fill(prob, nt > 0 ? 1.0 / nt : 0);
		visitedAt = new double[nv];
		java.util.Arrays.fill(visitedAt, Double.NEGATIVE_INFINITY);
		failures = new int[nv];
		// Travel graph: neighbouring vantage points joined by a straight leg in deep enough water.
		edges = new int[nv][];
		for (int v = 0; v < nv; v++) {
			int[] e = new int[8];
			int c = 0;
			for (int w = 0; w < nv; w++) {
				if (w != v && Math.hypot(vx[w] - vx[v], vy[w] - vy[v]) < VANTAGE_STEP * 1.5
						&& nav.clearLine(vx[v], vy[v], vx[w], vy[w], -90) && c < e.length) {
					e[c++] = w;
				}
			}
			edges[v] = java.util.Arrays.copyOf(e, c);
		}
	}

	/** Travel distances over the vantage graph from the vantage point nearest to (x, y). */
	private double[] travel(double x, double y) {
		int n = vx.length;
		double[] dist = new double[n];
		java.util.Arrays.fill(dist, Double.POSITIVE_INFINITY);
		boolean[] done = new boolean[n];
		int src = nearest(x, y);
		if (src < 0) {
			return dist;
		}
		dist[src] = Math.hypot(vx[src] - x, vy[src] - y);
		for (int iter = 0; iter < n; iter++) {
			int u = -1;
			for (int i = 0; i < n; i++) {
				if (!done[i] && (u < 0 || dist[i] < dist[u])) {
					u = i;
				}
			}
			if (u < 0 || dist[u] == Double.POSITIVE_INFINITY) {
				break;
			}
			done[u] = true;
			for (int w : edges[u]) {
				double nd = dist[u] + Math.hypot(vx[w] - vx[u], vy[w] - vy[u]);
				if (nd < dist[w]) {
					dist[w] = nd;
				}
			}
		}
		return dist;
	}

	/** A leg toward this vantage point took far too long: it is probably hard to reach. */
	void failed(int v) {
		if (v >= 0 && v < failures.length) {
			failures[v]++;
		}
	}

	/**
	 * Rough acoustic line of sight: the engine charges 15 dB per 10 m of ridge that rises 50 m or
	 * more above the sound path (proportionally less for lower ones) and 30 dB per 10 m of island.
	 * Sampled every 60 m; true if the estimated occlusion stays below 40 dB.
	 */
	private static boolean lineOfSight(TerrainMap terrain, double x0, double y0, double z0, double x1, double y1,
			double z1) {
		double d = Math.hypot(x1 - x0, y1 - y0);
		int n = Math.max(2, (int) (d / 60));
		double step = d / n;
		double db = 0;
		for (int i = 1; i < n; i++) {
			double f = (double) i / n;
			double floor = terrain.elevationAt(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f);
			double excess = floor - (z0 + (z1 - z0) * f);
			if (excess > 0) {
				db += floor >= 0 ? 3.0 * step : 1.5 * step * Math.min(excess / 50, 1);
				if (db > 40) {
					return false;
				}
			}
		}
		return true;
	}

	int vantageCount() {
		return vx.length;
	}

	double vantageX(int v) {
		return vx[v];
	}

	double vantageY(int v) {
		return vy[v];
	}

	/** Nearest vantage point to a position (the best stand-in for its view). */
	int nearest(double x, double y) {
		int best = -1;
		double bd = Double.MAX_VALUE;
		for (int v = 0; v < vx.length; v++) {
			double d = (vx[v] - x) * (vx[v] - x) + (vy[v] - y) * (vy[v] - y);
			if (d < bd) {
				bd = d;
				best = v;
			}
		}
		return best;
	}

	/**
	 * Updates the probability map from our position: cells in view lose most of their probability
	 * (an echo comes back from anything in line of sight after a ping; while just listening only
	 * nearby boats are heard). Between observations the map diffuses as the enemy moves.
	 */
	void observe(double now, double x, double y, boolean pinged) {
		while (now - lastDiffuse >= DIFFUSE_PERIOD) {
			lastDiffuse += DIFFUSE_PERIOD;
			diffuse();
		}
		int v = nearest(x, y);
		if (v < 0) {
			return;
		}
		if (Math.hypot(vx[v] - x, vy[v] - y) < VANTAGE_STEP * 0.6) {
			visitedAt[v] = now;
		}
		long[] vis = visible[v];
		double total = 0;
		for (int k = 0; k < tx.length; k++) {
			if ((vis[k >> 6] & (1L << (k & 63))) != 0) {
				if (pinged) {
					prob[k] *= 0.1;
				} else if (Math.hypot(tx[k] - x, ty[k] - y) < LISTEN_RANGE) {
					prob[k] *= 0.97;
				}
			}
			total += prob[k];
		}
		if (total > 0) {
			for (int k = 0; k < tx.length; k++) {
				prob[k] /= total;
			}
		}
	}

	private void diffuse() {
		double[] next = new double[prob.length];
		for (int k = 0; k < prob.length; k++) {
			int[] nb = neighbours[k];
			if (nb.length == 0) {
				next[k] += prob[k];
				continue;
			}
			double out = prob[k] * DIFFUSE_RATE;
			next[k] += prob[k] - out;
			for (int q : nb) {
				next[q] += out / nb.length;
			}
		}
		System.arraycopy(next, 0, prob, 0, prob.length);
	}

	/**
	 * Best vantage point to search from next: probability in view per unit of travel, never one we
	 * just stood on. Returns -1 if there are no vantage points at all.
	 */
	/** Expected travel distance (m) to a vantage point over the graph, or infinity. */
	double travelDistance(double x, double y, int v) {
		return travel(x, y)[v];
	}

	int choose(double now, double x, double y, double speed) {
		int best = -1;
		double bestScore = -1;
		double[] route = travel(x, y);
		for (int v = 0; v < vx.length; v++) {
			double d = route[v];
			if (Math.hypot(vx[v] - x, vy[v] - y) < 900 || now - visitedAt[v] < 900 || !Double.isFinite(d)) {
				continue;
			}
			double gain = 0;
			long[] vis = visible[v];
			for (int w = 0; w < words; w++) {
				long bits = vis[w];
				while (bits != 0) {
					int b = Long.numberOfTrailingZeros(bits);
					bits &= bits - 1;
					gain += prob[(w << 6) + b];
				}
			}
			double score = gain / (d / Math.max(speed, 2) + 900) * Math.pow(0.3, failures[v]);
			if (score > bestScore) {
				bestScore = score;
				best = v;
			}
		}
		return best;
	}
}
