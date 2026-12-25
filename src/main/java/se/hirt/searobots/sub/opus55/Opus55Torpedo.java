package se.hirt.searobots.sub.opus55;

import se.hirt.searobots.api.BattleArea;
import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.TerrainMap;
import se.hirt.searobots.api.TorpedoController;
import se.hirt.searobots.api.TorpedoInput;
import se.hirt.searobots.api.TorpedoLaunchContext;
import se.hirt.searobots.api.TorpedoOutput;

/**
 * Homing torpedo for the Opus 5.5 submarine.
 * <p>
 * Active sonar on a torpedo sees every hull in line of sight, so the weapon pings once per second
 * from shortly after launch. The difficulty is identification: with no friend-or-foe information
 * it only accepts returns that are inside a gate around the predicted target position and outside
 * a corridor along the escape track its owner promised to follow. Fixes feed a short regression
 * for target velocity; guidance steers for the lead-corrected intercept point (yaw and pitch
 * through an inverse model of the fin dynamics), and if the run is going to pass outside the
 * proximity fuse the warhead is fired at the closest point of approach.
 * <p>
 * A torpedo detonates on touching the seabed. Fired from deep water it climbs as steeply as the
 * ground over the next ~12 s of run requires (along its heading and the heading it is turning
 * toward), and it steers around shoals that reach almost to the surface.
 */
public final class Opus55Torpedo implements TorpedoController {
	private static final double DT = 0.02;
	// Fin and inertia constants of VehicleConfig.torpedo() as used by the torpedo physics.
	private static final double FIN_GAIN = 0.5 * 1025 * 0.05 * 2.0;
	private static final double BASE_INERTIA = 400 * 8.0;
	private static final double SPEED_DAMPING = 0.4;
	private static final double STALL = Math.toRadians(30);
	private static final double MAX_FIN = STALL / (Math.PI / 4); // ~0.667, peak lift
	private static final double YAW_TAU = 10.0;
	private static final double PITCH_TAU = 6.0;
	private static final double SUB_MAX_SPEED = 15.0;
	private static final int HISTORY = 8;

	private final Tuning tune;
	private Mission m = new Mission();
	private TerrainMap terrain;
	private BattleArea area;
	private long ticks;

	// Target track
	private boolean track;
	private double kx, ky, kz, kvx, kvy;
	private double kTime = -100;
	private int fixes;
	private final double[] hT = new double[HISTORY], hX = new double[HISTORY], hY = new double[HISTORY];
	private int hN, hHead;
	private boolean detonated;
	// Passive homing: last active fix time, passive contact bearing and its rate
	private double kTimeActive = -100;
	private double lastPassive = -100, passiveBrg = Double.NaN, passiveRate;
	private boolean pinged;

	// Diagnostics read by development tools (no effect on behaviour)
	String phase = "RUN";
	double diagAimX, diagAimY;

	public Opus55Torpedo() {
		this(new Tuning());
	}

	/** The owner's tuning (read only; one instance per submarine). */
	Opus55Torpedo(Tuning tuning) {
		this.tune = tuning;
	}

	@Override
	public void onLaunch(TorpedoLaunchContext context) {
		terrain = context.terrain();
		area = context.config().battleArea();
		m = Mission.decode(context.missionData());
		if (!m.valid) {
			// No orders: assume a target 1500 m down the launch heading, owner standing still.
			var p = context.launchPosition();
			m.tx = p.x() + Math.sin(context.launchHeading()) * 1500;
			m.ty = p.y() + Math.cos(context.launchHeading()) * 1500;
			m.tz = p.z();
			m.ox = p.x();
			m.oy = p.y();
			m.oz = p.z();
			m.tu = 800;
		}
	}

	@Override
	public void onTick(TorpedoInput in, TorpedoOutput out) {
		ticks++;
		double t = ticks * DT;
		var pose = in.self();
		double x = pose.position().x(), y = pose.position().y(), z = pose.position().z();
		double heading = pose.heading(), pitch = pose.pitch();
		double speed = in.speed();
		out.setThrottle(1.0);

		boolean quiet = false, held = false;
		if (t >= m.holdoff) {
			processActive(in, x, y, z, t);
			if (tune.torpedoPassive && !pinged) {
				held = processPassive(in, x, y, t) && Double.isFinite(passiveBrg);
				double pr = predictedRange(x, y, t);
				// Silent while homing on a held passive bearing, and for the first part of the run
				// (clear of our own boat) on the launch estimate alone.
				quiet = pr > tune.torpedoPingRange && (held || t < tune.torpedoSilentRun);
			}
			if (!quiet && in.activeSonarCooldownTicks() == 0) {
				out.activeSonarPing();
				pinged = true;
			}
		}

		double age = t - kTime;
		double tgtX, tgtY, tgtZ, tvx, tvy;
		if (track) {
			tgtX = kx + kvx * age;
			tgtY = ky + kvy * age;
			tgtZ = kz;
			tvx = kvx;
			tvy = kvy;
		} else {
			tgtX = m.tx + m.tvx * t;
			tgtY = m.ty + m.tvy * t;
			tgtZ = m.tz;
			tvx = m.tvx;
			tvy = m.tvy;
		}
		double rx = tgtX - x, ry = tgtY - y, rz = tgtZ - z;
		double range = Math.sqrt(rx * rx + ry * ry + rz * rz);

		// Aim point: lead for the estimated target motion.
		double v = Math.max(speed, 14);
		double tI = Geo.interceptTime(rx, ry, tvx, tvy, v);
		if (!Double.isFinite(tI) || tI > 240) {
			tI = Math.hypot(rx, ry) / v;
		}
		double aimX = tgtX + tvx * tI;
		double aimY = tgtY + tvy * tI;
		if (!track && m.spread != 0) {
			// Salvo partners fan out across the estimate until something is found.
			double across = Geo.bearing(x, y, aimX, aimY) + Math.PI / 2;
			double fade = Geo.clamp(1 - t / 90.0, 0, 1);
			aimX += Math.sin(across) * m.spread * fade;
			aimY += Math.cos(across) * m.spread * fade;
		}
		if (track && age > 6) {
			// Lost the contact: search circles around the dead-reckoned position.
			phase = "SEARCH";
			double ang = t * 0.11;
			double rad = Math.min(400, 120 + age * 12);
			aimX = tgtX + Math.sin(ang) * rad;
			aimY = tgtY + Math.cos(ang) * rad;
		} else if (track) {
			phase = "HOME";
		} else {
			phase = t < m.holdoff ? "RUN" : "SEEK";
		}
		if (quiet && held) {
			// Silent run on a passive bearing: hold a collision course (lead angle from the
			// line-of-sight rate) so the target never hears a ping until it is too late to turn.
			phase = "PASSIVE";
			double r = Math.max(range, 50);
			var vel = in.velocity().linear();
			double nx = Math.cos(passiveBrg), ny = -Math.sin(passiveBrg);
			double vmn = vel.x() * nx + vel.y() * ny;
			double vtn = r * passiveRate + vmn;
			double lead = Math.asin(Geo.clamp(vtn / Math.max(speed, 10), -0.8, 0.8));
			double h = Geo.norm(passiveBrg + lead);
			aimX = x + Math.sin(h) * r;
			aimY = y + Math.cos(h) * r;
		}
		diagAimX = aimX;
		diagAimY = aimY;
		out.publishTarget(tgtX, tgtY, tgtZ);

		// Closest point of approach detonation; the proximity fuse handles anything closer.
		if (track && !detonated && age < 1.5 && t - kTimeActive < 1.5 && range < 45) {
			var vel = in.velocity().linear();
			double wx = tvx - vel.x(), wy = tvy - vel.y(), wz = -vel.z();
			double tc = Geo.timeOfClosestApproach(rx, ry, rz, wx, wy, wz);
			double cx = rx + wx * tc, cy = ry + wy * tc, cz = rz + wz * tc;
			double hull = hullDistance(cx, cy, cz, tvx, tvy);
			boolean ownerNear = Geo.dist(x, y, m.ownerX(t), m.ownerY(t)) < 120 + 2 * t;
			if (tc < DT * 1.5 && hull > 4 && hull < 24 && !ownerNear) {
				out.detonate();
				detonated = true;
			}
		}

		// Desired heading and depth with terrain and boundary safety.
		double desiredHeading = Geo.bearing(x, y, aimX, aimY);
		double hDist = Math.max(Geo.dist(x, y, aimX, aimY), 1);
		double look = Math.max(160, speed * 8);
		double floorMax = floorAhead(x, y, heading, look);
		double minZ = floorMax + 12;
		double desiredZ = Math.max(tgtZ, minZ);
		if (desiredZ > -5) {
			desiredZ = -5;
		}
		if (area.distanceToBoundary(x, y) < 300) {
			desiredHeading = Geo.bearing(x, y, 0, 0);
		}
		if (tune.torpedoShoals) {
			desiredHeading = aroundShoals(x, y, heading, desiredHeading, speed);
		}
		double desiredPitch = Math.atan2(desiredZ - z, Math.max(hDist, track && range < 400 ? 25 : 150));
		desiredPitch = Geo.clamp(desiredPitch, -Math.toRadians(40), Math.toRadians(40));
		if (z < minZ + 4) {
			desiredPitch = Math.max(desiredPitch, Math.toRadians(20));
		}
		if (tune.torpedoClimb) {
			desiredPitch = Math.max(desiredPitch, climbPitch(x, y, z, heading, desiredHeading, speed));
		}
		steer(in, out, desiredHeading, desiredPitch, speed, heading, pitch);
		out.publishDiagnostics(tgtX, tgtY, tgtZ, Math.atan2(tvx, tvy), Math.hypot(tvx, tvy), aimX, aimY, desiredZ,
				phase);
	}

	/** Approximate distance from a relative point to the target hull (ellipsoid 38 x 5.5 x 4.5 m). */
	static double hullDistance(double rx, double ry, double rz, double tvx, double tvy) {
		double sp = Math.hypot(tvx, tvy);
		double along, across;
		if (sp > 0.5) {
			double ux = tvx / sp, uy = tvy / sp;
			along = rx * ux + ry * uy;
			across = rx * uy - ry * ux;
		} else {
			along = 0; // unknown orientation: assume end-on (conservative)
			across = Math.hypot(rx, ry);
		}
		double k = Math.sqrt((along / 38) * (along / 38) + (across / 5.5) * (across / 5.5) + (rz / 4.5) * (rz / 4.5));
		double len = Math.sqrt(along * along + across * across + rz * rz);
		return k <= 1 ? 0 : len * (1 - 1 / k);
	}

	private void processActive(TorpedoInput in, double x, double y, double z, double t) {
		var returns = in.activeSonarReturns();
		if (returns.isEmpty()) {
			return;
		}
		double predX, predY, gate;
		boolean locked = track && t - kTimeActive < 6;
		if (track) {
			double age = t - kTime;
			predX = kx + kvx * age;
			predY = ky + kvy * age;
			// A passive-only track knows the bearing, not the range.
			gate = kTimeActive > -50 ? 90 + 16 * (t - kTimeActive) : m.tu + 350 + Math.min(10.0 * t, 700);
		} else {
			predX = m.tx + m.tvx * t;
			predY = m.ty + m.tvy * t;
			gate = m.tu + 350 + Math.min(10.0 * t, 700);
		}
		double bestScore = Double.MAX_VALUE;
		double bx = 0, by = 0, bz = 0;
		boolean found = false;
		for (SonarContact c : returns) {
			if (c.range() <= 0) {
				continue;
			}
			if (Opus55Submarine.isTorpedo(c, 17.0, tune.trustClassification)) {
				continue;
			}
			double cz = Double.isFinite(c.estimatedDepth()) ? c.estimatedDepth() : m.tz;
			double dz = cz - z;
			double h = Math.sqrt(Math.max(0, c.range() * c.range() - dz * dz));
			double cx = x + Math.sin(c.bearing()) * h;
			double cy = y + Math.cos(c.bearing()) * h;
			if (!m.acceptable(cx, cy, predX, predY, t)) {
				continue;
			}
			// Our owner cannot be farther from the launch point than its top speed allows. A new
			// lock is only ever taken on a contact outside that disc, so a torpedo that has lost
			// its target can never pick up its own submarine instead.
			if (!locked && !m.beyondOwnerReach(cx, cy, t)) {
				continue;
			}
			double d = Geo.dist(cx, cy, predX, predY);
			if (d > gate) {
				continue;
			}
			if (d < bestScore) {
				bestScore = d;
				bx = cx;
				by = cy;
				bz = cz;
				found = true;
			}
		}
		if (!found) {
			return;
		}
		// History ring for a least-squares velocity estimate.
		hT[hHead] = t;
		hX[hHead] = bx;
		hY[hHead] = by;
		hHead = (hHead + 1) % HISTORY;
		hN = Math.min(hN + 1, HISTORY);
		double nvx = kvx, nvy = kvy;
		if (hN >= 3) {
			double mt = 0, mx = 0, my = 0;
			int n = 0;
			for (int i = 0; i < hN; i++) {
				if (t - hT[i] > 9) {
					continue;
				}
				mt += hT[i];
				mx += hX[i];
				my += hY[i];
				n++;
			}
			if (n >= 3) {
				mt /= n;
				mx /= n;
				my /= n;
				double stt = 0, stx = 0, sty = 0;
				for (int i = 0; i < hN; i++) {
					if (t - hT[i] > 9) {
						continue;
					}
					double dt = hT[i] - mt;
					stt += dt * dt;
					stx += dt * (hX[i] - mx);
					sty += dt * (hY[i] - my);
				}
				if (stt > 1e-6) {
					nvx = stx / stt;
					nvy = sty / stt;
					double sp = Math.hypot(nvx, nvy);
					if (sp > SUB_MAX_SPEED + 2) {
						nvx *= (SUB_MAX_SPEED + 2) / sp;
						nvy *= (SUB_MAX_SPEED + 2) / sp;
					}
					// Position: regression line evaluated now (smooths the ping noise).
					bx = mx + nvx * (t - mt);
					by = my + nvy * (t - mt);
				}
			}
		} else if (!track) {
			nvx = m.tvx;
			nvy = m.tvy;
		}
		kvx = nvx;
		kvy = nvy;
		kx = bx;
		ky = by;
		kz = bz;
		kTime = t;
		kTimeActive = t;
		track = true;
		fixes++;
	}

	/**
	 * Passive homing while the target cannot hear us: a boat running fast drowns a torpedo's own
	 * noise in its self-noise, but not the torpedo's pings. Takes the passive contact nearest the
	 * predicted bearing (never one toward our owner), slides the estimate onto that bearing at the
	 * predicted range and keeps the line-of-sight rate for a collision course. Returns true to stay
	 * silent: a contact is held and the predicted range is still beyond the terminal ping range.
	 */
	private boolean processPassive(TorpedoInput in, double x, double y, double t) {
		double predX, predY;
		if (track) {
			double age = t - kTime;
			predX = kx + kvx * age;
			predY = ky + kvy * age;
		} else {
			predX = m.tx + m.tvx * t;
			predY = m.ty + m.tvy * t;
		}
		double predRange = Math.max(Geo.dist(x, y, predX, predY), 1);
		double predBrg = Geo.bearing(x, y, predX, predY);
		double ownX = m.ownerX(t), ownY = m.ownerY(t);
		double ownBrg = Geo.bearing(x, y, ownX, ownY);
		double ownDist = Geo.dist(x, y, ownX, ownY);
		double posSigma = kTimeActive > -50 ? 60 + 12 * (t - kTimeActive)
				: (t - lastPassive < 3 ? 150 : m.tu + 200 + 8 * t);
		double gate = Math.min(Math.atan2(posSigma, predRange) + Math.toRadians(6), Math.toRadians(50));
		SonarContact best = null;
		double bestOff = Double.MAX_VALUE;
		for (SonarContact c : in.sonarContacts()) {
			if (c.classification() == SonarContact.Classification.TORPEDO
					|| (c.classification() == SonarContact.Classification.UNKNOWN && c.estimatedSpeed() > 19)) {
				continue;
			}
			double off = Math.abs(Geo.diff(c.bearing(), predBrg));
			if (off > gate) {
				continue;
			}
			if (ownDist < tune.torpedoOwnerClear
					|| (ownDist < predRange + 600 && Math.abs(Geo.diff(c.bearing(), ownBrg)) < Math.toRadians(30))) {
				continue; // could be our own boat
			}
			if (off < bestOff) {
				bestOff = off;
				best = c;
			}
		}
		if (best == null) {
			return t - lastPassive < 1.0;
		}
		double b = best.bearing();
		if (t - lastPassive < 0.5 && Double.isFinite(passiveBrg)) {
			double dt = t - lastPassive;
			double rate = Geo.diff(b, passiveBrg) / Math.max(dt, DT);
			passiveRate += (rate - passiveRate) * Math.min(1, dt / tune.torpedoPassiveRateTau);
		} else {
			passiveRate = 0;
		}
		passiveBrg = b;
		lastPassive = t;
		// The estimate slides onto the bearing; its range keeps coasting on the predicted motion.
		kx = x + Math.sin(b) * predRange;
		ky = y + Math.cos(b) * predRange;
		if (!track) {
			kvx = m.tvx;
			kvy = m.tvy;
		}
		kTime = t;
		track = true;
		return true;
	}

	private double predictedRange(double x, double y, double t) {
		if (track) {
			double age = t - kTime;
			return Geo.dist(x, y, kx + kvx * age, ky + kvy * age);
		}
		return Geo.dist(x, y, m.tx + m.tvx * t, m.ty + m.tvy * t);
	}

	/**
	 * Pitch needed to stay clear of rising ground over the next ~12 s of run: the steepest climb
	 * angle to a point 10 m above the floor, sampled along the current heading, the desired heading
	 * and between them (a turning weapon runs over the ground it is turning toward). A fixed 20
	 * degrees cannot out-climb a steep slope, and the pitch lags several seconds behind the planes,
	 * so a little margin is added. Negative infinity when nothing ahead needs a climb (it never
	 * limits a dive).
	 */
	private double climbPitch(double x, double y, double z, double heading, double desiredHeading, double speed) {
		double look = Math.max(200, speed * 12);
		double mid = heading + Geo.diff(desiredHeading, heading) / 2;
		double need = Double.NEGATIVE_INFINITY;
		for (double d = 20; d <= look; d += 20) {
			double f = Math.max(elevation(x, y, heading, d),
					Math.max(elevation(x, y, mid, d), elevation(x, y, desiredHeading, d)));
			need = Math.max(need, Math.atan2(f + 10 - z, d));
		}
		return need <= 0 ? Double.NEGATIVE_INFINITY : Math.min(need + Math.toRadians(5), Math.toRadians(50));
	}

	/**
	 * A shoal that reaches almost to the surface cannot be climbed over: if one lies on the desired
	 * heading within ~12 s of run, take the nearest clear heading instead (trying the side the
	 * weapon is already turning toward first). Unchanged if nothing nearby is clear.
	 */
	private double aroundShoals(double x, double y, double heading, double desiredHeading, double speed) {
		double look = Math.max(200, speed * 12);
		if (clearOfShoals(x, y, desiredHeading, look)) {
			return desiredHeading;
		}
		double side = Geo.diff(heading, desiredHeading) >= 0 ? 1 : -1;
		for (int step = 1; step <= 8; step++) {
			for (double s : new double[] {side, -side}) {
				double h = Geo.norm(desiredHeading + s * step * Math.toRadians(15));
				if (clearOfShoals(x, y, h, look)) {
					return h;
				}
			}
		}
		return desiredHeading;
	}

	private boolean clearOfShoals(double x, double y, double heading, double look) {
		for (double d = 20; d <= look; d += 20) {
			if (elevation(x, y, heading, d) > -10) {
				return false;
			}
		}
		return true;
	}

	private double elevation(double x, double y, double heading, double d) {
		return terrain.elevationAt(x + Math.sin(heading) * d, y + Math.cos(heading) * d);
	}

	/** Shallowest sea floor elevation ahead along the heading. */
	private double floorAhead(double x, double y, double heading, double dist) {
		double sinH = Math.sin(heading), cosH = Math.cos(heading);
		double worst = terrain.elevationAt(x, y);
		for (double d = 20; d <= dist; d += 20) {
			double f = terrain.elevationAt(x + sinH * d, y + cosH * d);
			if (f > worst) {
				worst = f;
			}
		}
		return worst;
	}

	private static void steer(
		TorpedoInput in, TorpedoOutput out, double desiredHeading, double desiredPitch, double speed, double heading,
		double pitch) {
		var ang = in.velocity().angular();
		double yawRate = ang.z();
		double pitchRate = ang.y();
		double v = Math.max(speed, 0.5);
		double v2 = v * v;
		double inertia = BASE_INERTIA + BASE_INERTIA * SPEED_DAMPING * v2;
		double peakCl = 2 * Math.PI * Math.sin(STALL);
		double wMax = Math.max(1e-3, FIN_GAIN * v2 * peakCl / inertia * 0.92);

		// Yaw: choose a turn rate that can still be stopped in time, then invert the lagged model.
		double err = Geo.diff(desiredHeading, heading);
		double ae = Math.abs(err);
		double rStop = 0.85 * Math.sqrt(2 * wMax * ae / YAW_TAU);
		double rTarget = Math.copySign(Math.min(wMax, Math.min(rStop, 0.22 * ae)), err);
		double wSteady = yawRate + (rTarget - yawRate) * (YAW_TAU / 1.5);
		double clY = wSteady * inertia / (FIN_GAIN * v2);
		out.setRudder(Geo.clamp(finFromCl(clY), -MAX_FIN, MAX_FIN));

		// Pitch
		double pitchInertia = BASE_INERTIA * 1.5 + BASE_INERTIA * SPEED_DAMPING * v2;
		double pErr = desiredPitch - pitch;
		double qMax = Math.max(1e-3, FIN_GAIN * v2 * peakCl / pitchInertia * 0.9);
		double qTarget = Geo.clamp(pErr * 0.6, -qMax, qMax);
		double qSteady = pitchRate + (qTarget - pitchRate) * (PITCH_TAU / 1.2);
		double clP = qSteady * pitchInertia / (FIN_GAIN * v2);
		out.setSternPlanes(Geo.clamp(finFromCl(clP), -MAX_FIN, MAX_FIN));
	}

	/** Inverse of the attached-flow lift curve Cl = 2 pi sin(alpha), as a fin command (-1..1). */
	private static double finFromCl(double cl) {
		double s = Geo.clamp(cl / (2 * Math.PI), -Math.sin(STALL), Math.sin(STALL));
		return Math.asin(s) / (Math.PI / 4);
	}
}
