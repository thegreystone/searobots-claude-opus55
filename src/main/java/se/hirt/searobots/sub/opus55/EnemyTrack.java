package se.hirt.searobots.sub.opus55;

import se.hirt.searobots.api.SonarContact;

/**
 * Our estimate of the enemy submarine: horizontal position and velocity, depth and an uncertainty
 * radius. Fed by active sonar fixes (precise), passive bearings with the engine's TMA range
 * (bearing-accurate, range-poor), and explosion fixes. Between updates the estimate coasts on its
 * velocity while the uncertainty grows.
 */
final class EnemyTrack {
	private static final double MAX_SPEED = 15.0;

	boolean valid;
	double x, y, z = -150;
	double vx, vy;
	boolean velocityKnown;
	/** Position uncertainty radius (metres, roughly two sigma). */
	double sigma = 5000;
	/** Simulation time (s) of the last precise fix, or -inf. */
	double fixTime = Double.NEGATIVE_INFINITY;
	double fixX, fixY;
	/** Simulation time of the last passive bearing. */
	double bearingTime = Double.NEGATIVE_INFINITY;
	double lastBearing = Double.NaN;
	double lastBearingSE;
	/** Simulation time of the last update of any kind. */
	double updateTime = Double.NEGATIVE_INFINITY;
	double depthTime = Double.NEGATIVE_INFINITY;
	private double prevFixTime = Double.NEGATIVE_INFINITY;
	private double prevFixX, prevFixY;
	/** Our own bearings-only motion analysis, used between active fixes. */
	final BearingTma tma = new BearingTma();
	private double lastSolve = Double.NEGATIVE_INFINITY;
	/** Time the last position came from the bearings-only solution. */
	double tmaTime = Double.NEGATIVE_INFINITY;
	/** A bearings-only solution whose residuals are worse than this (chi-square per sample) is ignored. */
	double tmaChi2Max = 1e9;
	/** If positive, solution uncertainty is inflated by sqrt(chi2 / tmaChi2Ref) when the fit is poor. */
	double tmaChi2Ref = 0;

	void reset() {
		valid = false;
		velocityKnown = false;
		sigma = 5000;
		vx = vy = 0;
		fixTime = bearingTime = updateTime = prevFixTime = depthTime = tmaTime = Double.NEGATIVE_INFINITY;
		lastBearing = Double.NaN;
		tma.reset();
		lastSolve = Double.NEGATIVE_INFINITY;
	}

	/** Advance the estimate by dt seconds. */
	void coast(double dt) {
		if (!valid) {
			return;
		}
		x += vx * dt;
		y += vy * dt;
		double growth = velocityKnown ? 4.5 : 7.0;
		sigma = Math.min(8000, sigma + growth * dt);
	}

	double speed() {
		return Math.hypot(vx, vy);
	}

	double heading() {
		return Geo.norm(Math.atan2(vx, vy));
	}

	double fixAge(double now) {
		return now - fixTime;
	}

	double bearingAge(double now) {
		return now - bearingTime;
	}

	/** Precise position fix (active return or explosion). */
	void fix(double now, double fx, double fy, double fz, double accuracy, double estSpeed) {
		if (Double.isFinite(fz)) {
			z = fz;
			depthTime = now;
		}
		boolean haveVelocity = false;
		if (fixTime > Double.NEGATIVE_INFINITY && now - fixTime > 2.0 && now - fixTime < 90) {
			double dt = now - fixTime;
			double nvx = (fx - fixX) / dt;
			double nvy = (fy - fixY) / dt;
			double sp = Math.hypot(nvx, nvy);
			if (sp > MAX_SPEED) {
				nvx *= MAX_SPEED / sp;
				nvy *= MAX_SPEED / sp;
			}
			// Longer baselines give better velocity estimates; recent ones reflect manoeuvres.
			double w = velocityKnown ? Geo.clamp(dt / 30.0, 0.35, 0.8) : 1.0;
			vx = velocityKnown ? vx + (nvx - vx) * w : nvx;
			vy = velocityKnown ? vy + (nvy - vy) * w : nvy;
			velocityKnown = true;
			haveVelocity = true;
		}
		if (!haveVelocity && !velocityKnown && estSpeed >= 0 && Double.isFinite(estSpeed)) {
			// No heading yet; keep zero velocity but widen uncertainty accordingly.
			vx = vy = 0;
		}
		prevFixTime = fixTime;
		prevFixX = fixX;
		prevFixY = fixY;
		x = fx;
		y = fy;
		fixX = fx;
		fixY = fy;
		fixTime = now;
		updateTime = now;
		sigma = Math.max(15, accuracy);
		valid = true;
	}

	/**
	 * Passive bearing (with optional TMA range) from our position. Pulls the estimate onto the
	 * bearing line and blends in range when the TMA solution looks trustworthy.
	 */
	void bearing(double now, double ox, double oy, SonarContact c) {
		double b = c.bearing();
		tma.add(now, ox, oy, b, c.bearingUncertainty());
		bearingTime = now;
		lastBearing = b;
		lastBearingSE = c.signalExcess();
		updateTime = now;
		double tmaRange = c.range();
		double tmaErr = c.rangeUncertainty();
		// The engine's own TMA starts with a huge bias that only shrinks with real geometry: trust
		// it only once its reported quality says the solution has converged.
		boolean tmaUseful = tmaRange > 0 && tmaErr < Double.MAX_VALUE && c.solutionQuality() >= 0.5
				&& tmaErr < tmaRange * 0.3;
		if (!valid) {
			double r = tmaUseful ? tmaRange : 3000;
			x = ox + Math.sin(b) * r;
			y = oy + Math.cos(b) * r;
			sigma = tmaUseful ? Math.max(tmaErr * 2, 300) : 3000;
			vx = vy = 0;
			velocityKnown = false;
			valid = true;
			return;
		}
		double r = Geo.dist(ox, oy, x, y);
		double predicted = Geo.bearing(ox, oy, x, y);
		double off = Geo.diff(b, predicted);
		// Lateral correction: trust the bearing in proportion to how uncertain our position is.
		double lateralSigma = Math.max(r * Math.max(c.bearingUncertainty(), Math.toRadians(0.5)) * 1.5, 10);
		double w = sigma * sigma / (sigma * sigma + lateralSigma * lateralSigma);
		double newBearing = predicted + off * w;
		double newRange = r;
		if (tmaUseful) {
			double rangeSigma = Math.max(tmaErr, tmaRange * 0.05);
			double wr = sigma * sigma / (sigma * sigma + rangeSigma * rangeSigma) * 0.15;
			newRange = r + (tmaRange - r) * wr;
		}
		x = ox + Math.sin(newBearing) * newRange;
		y = oy + Math.cos(newBearing) * newRange;
		if (!velocityKnown && Double.isFinite(c.estimatedHeading()) && c.estimatedSpeed() >= 0) {
			double sp = Math.min(c.estimatedSpeed(), MAX_SPEED);
			vx = Math.sin(c.estimatedHeading()) * sp;
			vy = Math.cos(c.estimatedHeading()) * sp;
		}
		// The bearing shrinks the lateral part of the uncertainty a little.
		sigma = Math.max(Math.min(sigma, 8000), Math.min(sigma, Math.max(lateralSigma, sigma * 0.995)));
		applyTma(now, ox, oy);
	}

	/** Periodically solves the bearings-only TMA and adopts it when it beats the current estimate. */
	private void applyTma(double now, double ox, double oy) {
		if (now - lastSolve < 5) {
			return;
		}
		lastSolve = now;
		if (now - fixTime < 25) {
			return; // a recent active fix is better than anything passive
		}
		if (!tma.solve(now, ox, oy, x, y, vx, vy, Math.max(1500, sigma))) {
			return;
		}
		if (tma.chi2 > tmaChi2Max) {
			return; // the bearings do not fit a steady course: the target is manoeuvring
		}
		double tmaSigma = 2 * Math.max(tma.sigmaRange, tma.sigmaCross) + 40;
		if (tmaChi2Ref > 0 && tma.chi2 > tmaChi2Ref) {
			tmaSigma *= Math.sqrt(tma.chi2 / tmaChi2Ref);
		}
		if (tmaSigma < sigma * 0.9 || tmaSigma < 400) {
			double w = Geo.clamp(sigma * sigma / (sigma * sigma + tmaSigma * tmaSigma), 0.3, 0.9);
			x += (tma.x - x) * w;
			y += (tma.y - y) * w;
			vx += (tma.vx - vx) * w;
			vy += (tma.vy - vy) * w;
			velocityKnown = velocityKnown || tma.sigmaRange < 400;
			sigma = Math.min(sigma, Math.max(tmaSigma, 60));
			tmaTime = now;
		}
	}

	/** True if the estimate is good enough to shoot at. */
	boolean firingQuality(double now) {
		return valid && fixAge(now) < 12 && sigma < 250;
	}
}
