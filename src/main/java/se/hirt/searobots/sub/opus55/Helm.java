package se.hirt.searobots.sub.opus55;

import se.hirt.searobots.api.SubmarineInput;
import se.hirt.searobots.api.SubmarineOutput;

/**
 * Low-level autopilot: turns a desired heading, depth and speed into rudder, stern planes,
 * ballast, throttle and clutch commands.
 * <p>
 * Yaw and pitch of a SeaRobots submarine both follow a first-order lag of about 30 seconds toward
 * the rate the control surface can sustain, so a plain proportional controller overshoots badly.
 * The helm therefore chooses a desired turn (or pitch) rate that can still be stopped in time, and
 * inverts the hydrodynamic moment model to find the deflection that drives the actual rate toward
 * it within a few seconds. Depth uses the stern planes for large changes at speed and the ballast
 * tanks for fine trim and low-speed work.
 */
final class Helm {
	// Hydrodynamic constants of VehicleConfig.submarine() as used by the physics model.
	private static final double RHO = 1025.0;
	private static final double MASS_SURGE = 2_500_000 * 1.5;
	private static final double MASS_HEAVE = 2_500_000 * 2.25;
	private static final double ROT_INERTIA = 15.0;
	private static final double RUDDER_GAIN = 0.5 * RHO * 6.0 * 30.0; // area * arm
	private static final double PLANES_GAIN = 0.5 * RHO * 5.0 * 30.0;
	private static final double STALL = Math.toRadians(25);
	private static final double MAX_DEFLECTION = STALL / (Math.PI / 4); // ~0.556: peak lift
	private static final double CL_MAX = 2 * Math.PI * STALL;
	private static final double HYDROSTATIC = 2_500_000 * 9.81 * 1.0;
	private static final double HULL_PITCH = 0.5 * RHO * (4.0 * 37.5 * 6.0) * 0.10 * (37.5 / 3.0);
	private static final double BALLAST_FORCE = 0.03 * 2_500_000 * 9.81;
	private static final double HEAVE_DRAG = 0.5 * 1025 * 1.0 * 520 * 1.5;
	private static final double TAU = 30.0; // yaw and pitch rate lag (clamped value in the engine)
	static final double MAX_SPEED = 15.0;

	// Glide request for this tick (0 = off)
	private double glideLow, glideHigh;
	private boolean sprinting;

	/** Requests sprint-and-drift between two speeds for the next {@link #steer} call. */
	// Choose the turn direction by time to come round (yaw rate lag) instead of the shorter arc.
	private boolean yawAware;

	void yawAware(boolean on) {
		yawAware = on;
	}

	/**
	 * Seconds to turn through {@code delta} (signed) with full rudder that way, starting at yaw rate
	 * {@code w0}: the rate approaches the steady full-rudder rate {@code wMax} with the engine's
	 * 30 s lag, so a boat already swinging the other way first has to stop its swing.
	 */
	static double timeToTurn(double delta, double w0, double wMax) {
		double u = Math.signum(delta);
		double target = Math.abs(delta);
		double a = u * w0 - wMax;
		double lo = 0, hi = 900;
		for (int i = 0; i < 40; i++) {
			double mid = 0.5 * (lo + hi);
			double th = wMax * mid + a * TAU * (1 - Math.exp(-mid / TAU));
			if (th >= target) {
				hi = mid;
			} else {
				lo = mid;
			}
		}
		return hi;
	}

	void glide(double low, double high) {
		glideLow = low;
		glideHigh = high;
	}

	boolean sprinting() {
		return sprinting;
	}

	// Commands for this tick
	private double rudder;
	private double planes;
	private double ballast = 0.5;
	private double throttle;
	private boolean clutch = true;

	/** Last tick's diagnostics. */
	double lastHeadingError;

	/** Fraction of nominal control authority after damage (engine: 0.4 + 0.6 * hpRatio^2). */
	static double controlFactor(int hp, int maxHp) {
		double r = maxHp > 0 ? Math.clamp((double) hp / maxHp, 0, 1) : 1;
		return 0.4 + 0.6 * r * r;
	}

	/** Fraction of nominal thrust after damage (engine: 0.3 + 0.7 * hpRatio^2). */
	static double thrustFactor(int hp, int maxHp) {
		double r = maxHp > 0 ? Math.clamp((double) hp / maxHp, 0, 1) : 1;
		return 0.3 + 0.7 * r * r;
	}

	/** Maximum sustainable yaw rate (rad/s) at a given speed. */
	static double maxYawRate(double speed, double cf) {
		double v2 = speed * Math.abs(speed);
		return Math.abs(RUDDER_GAIN * v2 * CL_MAX * cf / (MASS_SURGE * ROT_INERTIA * (1 + 0.05 * speed * speed)));
	}

	/** Largest pitch angle that the planes can hold at a given speed. */
	static double maxEquilibriumPitch(double speed, double cf) {
		double v2 = speed * speed;
		double s = PLANES_GAIN * v2 * CL_MAX * cf / (HYDROSTATIC + HULL_PITCH * v2);
		return Math.asin(Math.min(1, s));
	}

	/**
	 * Computes actuator commands.
	 *
	 * @param desiredHeading
	 *            heading to steer, radians
	 * @param desiredDepth
	 *            depth (z, negative) to hold
	 * @param desiredSpeed
	 *            water speed to hold (m/s); the engine is declutched while coasting above it when
	 *            {@code quiet} is set
	 * @param quiet
	 *            prefer coasting with the clutch disengaged over braking or holding power
	 */
	void steer(SubmarineInput in, double desiredHeading, double desiredDepth, double desiredSpeed, boolean quiet) {
		var self = in.self();
		var pose = self.pose();
		double v = self.surgeSpeed();
		int hp = self.hp();
		double cf = controlFactor(hp, 1000);
		double tf = thrustFactor(hp, 1000);
		var ang = self.velocity().angular();
		double yawRate = ang.z();
		double pitchRate = ang.y();

		// ---------- Heading ----------
		double err = Geo.diff(desiredHeading, pose.heading());
		double vEff = Math.max(Math.abs(v), 0.3);
		double wMax = Math.max(1e-4, maxYawRate(vEff, cf) * 0.9);
		if (yawAware && Math.abs(err) > Math.toRadians(60)) {
			double errLong = err - Math.copySign(2 * Math.PI, err);
			if (timeToTurn(errLong, yawRate, wMax) + 3 < timeToTurn(err, yawRate, wMax)) {
				err = errLong; // keep swinging the way we already are: quicker than stopping the swing
			}
		}
		lastHeadingError = err;
		double ae = Math.abs(err);
		// Rate we can still stop within the remaining error, and a damped linear tail near zero.
		double rStop = 0.8 * Math.sqrt(2 * wMax * ae / TAU);
		double rTarget = Math.copySign(Math.min(wMax, Math.min(rStop, 0.06 * ae)), err);
		double wSteady = yawRate + (rTarget - yawRate) * (TAU / 4.0);
		double effInertiaYaw = MASS_SURGE * ROT_INERTIA * (1 + 0.05 * v * v);
		double moment = wSteady * effInertiaYaw;
		double denom = RUDDER_GAIN * v * Math.abs(v) * cf;
		if (Math.abs(denom) < 1) {
			rudder = Math.copySign(MAX_DEFLECTION, err);
		} else {
			double cl = moment / denom;
			double alpha = cl / (2 * Math.PI);
			rudder = Geo.clamp(alpha / (Math.PI / 4), -MAX_DEFLECTION, MAX_DEFLECTION);
		}

		// ---------- Depth ----------
		double z = pose.position().z();
		double pitch = pose.pitch();
		double depthErr = desiredDepth - z; // positive: climb
		double vzTarget = Geo.clamp(depthErr * 0.025, -2.5, 2.5);
		double pMax = Math.min(Math.toRadians(14), 0.75 * maxEquilibriumPitch(Math.abs(v), cf));
		double pitchTarget = 0;
		if (v > 1.5) {
			pitchTarget = Geo.clamp(Math.asin(Geo.clamp(vzTarget / v, -1, 1)), -pMax, pMax);
		}
		double qTarget = Geo.clamp((pitchTarget - pitch) * 0.08, -0.02, 0.02);
		double qSteady = pitchRate + (qTarget - pitchRate) * (TAU / 4.0);
		double effInertiaPitch = MASS_HEAVE * ROT_INERTIA * (1 + 0.05 * v * v);
		double restoring = (HYDROSTATIC + HULL_PITCH * v * v) * Math.sin(pitch);
		double pDenom = PLANES_GAIN * v * Math.abs(v) * cf;
		if (Math.abs(pDenom) < 1) {
			planes = 0;
		} else {
			double cl = (qSteady * effInertiaPitch + restoring) / pDenom;
			planes = Geo.clamp(cl / (2 * Math.PI) / (Math.PI / 4), -MAX_DEFLECTION, MAX_DEFLECTION);
		}
		// Ballast supplies whatever vertical speed the pitch does not.
		double vzTotal = self.velocity().linear().z();
		double vzPitch = v * Math.sin(pitch);
		double vzHeave = vzTotal - vzPitch;
		double heaveTarget = Geo.clamp(vzTarget - vzPitch, -1.2, 1.2);
		double force = HEAVE_DRAG * heaveTarget * Math.abs(heaveTarget);
		ballast = Geo.clamp(0.5 + force / (2 * BALLAST_FORCE) + 0.9 * (heaveTarget - vzHeave), 0, 1);

		// ---------- Speed ----------
		double target = Math.max(0, desiredSpeed);
		if (glideLow > 0) {
			// Sprint-and-drift: brief full-power bursts, then coast declutched (15 dB quieter).
			if (v < glideLow) {
				sprinting = true;
			} else if (v >= glideHigh) {
				sprinting = false;
			}
			if (sprinting) {
				clutch = true;
				throttle = 1.0;
			} else {
				clutch = false;
				throttle = 0;
			}
			glideLow = 0;
			trackQuiet(in);
			return;
		}
		sprinting = false;
		if (quiet && v > target + 0.25) {
			clutch = false;
			throttle = 0;
		} else if (target <= 0.01) {
			clutch = !quiet;
			throttle = 0;
		} else {
			clutch = true;
			double steady = (target / MAX_SPEED) * (target / MAX_SPEED) / tf;
			throttle = Geo.clamp(steady + 0.35 * (target - v), 0, 1);
		}
		trackQuiet(in);
	}

	private double quietSince = Double.NEGATIVE_INFINITY;
	private boolean wasQuiet;

	private void trackQuiet(SubmarineInput in) {
		boolean q = !clutch && throttle == 0;
		if (q && !wasQuiet) {
			quietSince = in.tick() * 0.02;
		}
		wasQuiet = q;
	}

	/** Time (s) since the engine was last declutched at zero throttle. */
	double quietSince() {
		return wasQuiet ? quietSince : Double.POSITIVE_INFINITY;
	}

	void apply(SubmarineOutput out) {
		out.setRudder(rudder);
		out.setSternPlanes(planes);
		out.setBallast(ballast);
		out.setEngineClutch(clutch);
		out.setThrottle(throttle);
	}

	double rudder() {
		return rudder;
	}

	double throttle() {
		return throttle;
	}

	boolean clutch() {
		return clutch;
	}
}
