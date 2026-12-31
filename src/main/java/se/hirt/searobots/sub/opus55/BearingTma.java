package se.hirt.searobots.sub.opus55;

/**
 * Our own bearings-only target motion analysis over a sliding window of passive bearings taken
 * from different positions along our track.
 * <p>
 * The state is the target position and velocity (X, Y, Vx, Vy) at the reference time. It is fitted
 * by damped Gauss-Newton (Levenberg-Marquardt) iterations on the angular bearing residuals, started
 * from the current track estimate. Working in angles avoids the degenerate "target rides along
 * with the observer" solution of the pseudo-linear estimator. Older bearings fade out, velocity is
 * regularized toward zero, and a weak range prior keeps an unobservable solution near its starting
 * guess. The engine's bearing errors are correlated over tens of seconds, so samples are taken
 * every two seconds with an inflated variance. The solved covariance gives an honest range
 * uncertainty: without own-ship cross-track motion it stays large.
 */
final class BearingTma {
	private static final int CAP = 96;
	private static final double SAMPLE_INTERVAL = 2.0;
	private static final double WINDOW = 200;
	private static final double FADE = 120;
	/** Prior on target speed (m/s): a tight prior pulls moving targets in close (bearing rate = v / r). */
	double sigmaV = 5.0;
	private static final double INFLATION = 2.0;

	private final double[] ts = new double[CAP], xs = new double[CAP], ys = new double[CAP], bs = new double[CAP],
			sigs = new double[CAP];
	private int n, head;
	private double lastSample = Double.NEGATIVE_INFINITY;

	// Last solution
	boolean valid;
	double x, y, vx, vy;
	/** One-sigma uncertainty along our line of sight (range) and across it (metres). */
	double sigmaRange, sigmaCross;
	double solvedAt = Double.NEGATIVE_INFINITY;
	/** Weighted mean of the squared normalized bearing residuals of the last solution (1 = as expected). */
	double chi2;
	/** Why the last solve failed (diagnostics only). */
	String failure = "";

	// Scratch
	private final double[][] a = new double[4][4];
	private final double[] g = new double[4];

	void reset() {
		n = 0;
		head = 0;
		valid = false;
		lastSample = Double.NEGATIVE_INFINITY;
	}

	/** Offers a passive bearing; it is kept if enough time has passed since the last sample. */
	void add(double t, double ox, double oy, double bearing, double sigmaBearing) {
		if (t - lastSample < SAMPLE_INTERVAL) {
			return;
		}
		lastSample = t;
		ts[head] = t;
		xs[head] = ox;
		ys[head] = oy;
		bs[head] = bearing;
		sigs[head] = Math.max(sigmaBearing, Math.toRadians(0.4));
		head = (head + 1) % CAP;
		n = Math.min(n + 1, CAP);
	}

	int samples() {
		return n;
	}

	/**
	 * Solves for the target state at time {@code now} seen from (ox, oy), starting from the guess
	 * (gx, gy, gvx, gvy) with a weak prior on its range (sigma {@code rangePriorSigma}).
	 */
	boolean solve(double now, double ox, double oy, double gx, double gy, double gvx, double gvy,
			double rangePriorSigma) {
		int used = 0;
		double first = Double.MAX_VALUE, last = -Double.MAX_VALUE;
		for (int i = 0; i < n; i++) {
			double age = now - ts[i];
			if (age <= WINDOW && age >= 0) {
				used++;
				first = Math.min(first, ts[i]);
				last = Math.max(last, ts[i]);
			}
		}
		if (used < 8 || last - first < 30) {
			valid = false;
			failure = "samples " + used + " span " + (last - first);
			return false;
		}
		double[] th = {gx, gy, gvx, gvy};
		double priorRange = Math.max(200, Geo.dist(ox, oy, gx, gy));
		double lambda = 1e-3;
		double cost = cost(now, th, ox, oy, priorRange, rangePriorSigma);
		for (int iter = 0; iter < 8; iter++) {
			buildNormal(now, th, ox, oy, priorRange, rangePriorSigma);
			// Levenberg-Marquardt: damp the diagonal, accept the step only if it lowers the cost.
			double[][] damped = new double[4][4];
			for (int j = 0; j < 4; j++) {
				System.arraycopy(a[j], 0, damped[j], 0, 4);
				damped[j][j] *= 1 + lambda;
			}
			double[][] inv = invert4(damped);
			if (inv == null) {
				valid = false;
				failure = "singular";
				return false;
			}
			double[] step = new double[4];
			for (int j = 0; j < 4; j++) {
				for (int k = 0; k < 4; k++) {
					step[j] += inv[j][k] * g[k];
				}
			}
			double[] trial = {th[0] + step[0], th[1] + step[1], th[2] + step[2], th[3] + step[3]};
			double trialCost = cost(now, trial, ox, oy, priorRange, rangePriorSigma);
			if (trialCost < cost) {
				th = trial;
				cost = trialCost;
				lambda = Math.max(1e-6, lambda * 0.3);
			} else {
				lambda *= 10;
			}
			if (Math.abs(step[0]) + Math.abs(step[1]) < 1 && iter > 1) {
				break;
			}
		}
		buildNormal(now, th, ox, oy, priorRange, rangePriorSigma);
		double[][] cov = invert4(a);
		if (cov == null) {
			valid = false;
			failure = "singular covariance";
			return false;
		}
		double brg = Geo.bearing(ox, oy, th[0], th[1]);
		double ux = Math.sin(brg), uy = Math.cos(brg);
		double varRange = ux * ux * cov[0][0] + 2 * ux * uy * cov[0][1] + uy * uy * cov[1][1];
		double varCross = uy * uy * cov[0][0] - 2 * ux * uy * cov[0][1] + ux * ux * cov[1][1];
		double solvedRange = Geo.dist(ox, oy, th[0], th[1]);
		double lastBearing = bs[(head - 1 + CAP) % CAP];
		if (!Double.isFinite(th[0]) || !Double.isFinite(th[1]) || solvedRange < 150 || solvedRange > 15000
				|| Math.abs(Geo.diff(brg, lastBearing)) > Math.toRadians(25)) {
			valid = false;
			failure = "rejected range " + solvedRange;
			return false;
		}
		x = th[0];
		y = th[1];
		vx = th[2];
		vy = th[3];
		double sp = Math.hypot(vx, vy);
		if (sp > 15) {
			vx *= 15 / sp;
			vy *= 15 / sp;
		}
		chi2 = residualChi2(now, th);
		sigmaRange = Math.sqrt(Math.max(varRange, 0));
		sigmaCross = Math.sqrt(Math.max(varCross, 0));
		solvedAt = now;
		valid = true;
		failure = "";
		return true;
	}

	private double residualChi2(double now, double[] th) {
		double c = 0, wsum = 0;
		for (int i = 0; i < n; i++) {
			double age = now - ts[i];
			if (age > WINDOW || age < 0) {
				continue;
			}
			double tau = -age;
			double pred = Math.atan2(th[0] + th[2] * tau - xs[i], th[1] + th[3] * tau - ys[i]);
			double r = Geo.diff(bs[i], pred);
			double s = sigs[i] * INFLATION;
			double w = Math.exp(-age / FADE);
			c += w * r * r / (s * s);
			wsum += w;
		}
		return wsum > 0 ? c / wsum : 0;
	}

	private double cost(double now, double[] th, double ox, double oy, double priorRange, double rangePriorSigma) {
		double c = 0;
		for (int i = 0; i < n; i++) {
			double age = now - ts[i];
			if (age > WINDOW || age < 0) {
				continue;
			}
			double tau = -age;
			double tx = th[0] + th[2] * tau, ty = th[1] + th[3] * tau;
			double pred = Math.atan2(tx - xs[i], ty - ys[i]);
			double r = Geo.diff(bs[i], pred);
			double s = sigs[i] * INFLATION;
			c += Math.exp(-age / FADE) * r * r / (s * s);
		}
		c += (th[2] * th[2] + th[3] * th[3]) / (sigmaV * sigmaV);
		double dr = Geo.dist(ox, oy, th[0], th[1]) - priorRange;
		c += dr * dr / (rangePriorSigma * rangePriorSigma);
		return c;
	}

	/** Gauss-Newton normal matrix and gradient (stored in a and g) at state th. */
	private void buildNormal(double now, double[] th, double ox, double oy, double priorRange, double rangePriorSigma) {
		for (int j = 0; j < 4; j++) {
			g[j] = 0;
			for (int k = 0; k < 4; k++) {
				a[j][k] = 0;
			}
		}
		double[] h = new double[4];
		for (int i = 0; i < n; i++) {
			double age = now - ts[i];
			if (age > WINDOW || age < 0) {
				continue;
			}
			double tau = -age;
			double dx = th[0] + th[2] * tau - xs[i], dy = th[1] + th[3] * tau - ys[i];
			double d2 = Math.max(dx * dx + dy * dy, 100);
			double pred = Math.atan2(dx, dy);
			double r = Geo.diff(bs[i], pred);
			// d(atan2(dx, dy))/d(dx) = dy/d2, d/d(dy) = -dx/d2
			h[0] = dy / d2;
			h[1] = -dx / d2;
			h[2] = h[0] * tau;
			h[3] = h[1] * tau;
			double s = sigs[i] * INFLATION;
			double w = Math.exp(-age / FADE) / (s * s);
			for (int j = 0; j < 4; j++) {
				g[j] += w * h[j] * r;
				for (int k = 0; k < 4; k++) {
					a[j][k] += w * h[j] * h[k];
				}
			}
		}
		// Velocity prior toward zero.
		double lv = 1.0 / (sigmaV * sigmaV);
		a[2][2] += lv;
		a[3][3] += lv;
		g[2] -= lv * th[2];
		g[3] -= lv * th[3];
		// Weak range prior along the current line of sight.
		double dx = th[0] - ox, dy = th[1] - oy;
		double d = Math.max(Math.hypot(dx, dy), 1);
		double lr = 1.0 / (rangePriorSigma * rangePriorSigma);
		double[] hr = {dx / d, dy / d};
		double rr = priorRange - d;
		for (int j = 0; j < 2; j++) {
			g[j] += lr * hr[j] * rr;
			for (int k = 0; k < 2; k++) {
				a[j][k] += lr * hr[j] * hr[k];
			}
		}
	}

	/** Gauss-Jordan inverse of a 4x4 matrix, or null if singular. */
	private static double[][] invert4(double[][] m) {
		int size = 4;
		double[][] aug = new double[size][2 * size];
		for (int i = 0; i < size; i++) {
			System.arraycopy(m[i], 0, aug[i], 0, size);
			aug[i][size + i] = 1;
		}
		for (int col = 0; col < size; col++) {
			int pivot = col;
			for (int row = col + 1; row < size; row++) {
				if (Math.abs(aug[row][col]) > Math.abs(aug[pivot][col])) {
					pivot = row;
				}
			}
			if (Math.abs(aug[pivot][col]) < 1e-30) {
				return null;
			}
			double[] tmp = aug[col];
			aug[col] = aug[pivot];
			aug[pivot] = tmp;
			double dd = aug[col][col];
			for (int k = 0; k < 2 * size; k++) {
				aug[col][k] /= dd;
			}
			for (int row = 0; row < size; row++) {
				if (row == col) {
					continue;
				}
				double f = aug[row][col];
				if (f == 0) {
					continue;
				}
				for (int k = 0; k < 2 * size; k++) {
					aug[row][k] -= f * aug[col][k];
				}
			}
		}
		double[][] inv = new double[size][size];
		for (int i = 0; i < size; i++) {
			System.arraycopy(aug[i], size, inv[i], 0, size);
		}
		return inv;
	}
}
