package se.hirt.searobots.sub.opus55;

import java.util.ArrayList;
import java.util.List;

import se.hirt.searobots.api.SonarContact;

/**
 * Bookkeeping for torpedoes in the water.
 * <p>
 * Heard torpedo contacts are associated into bearing tracks. Ownership is decided by continuity,
 * not by dead reckoning (a homing torpedo goes wherever its target really is): a track that
 * appears close to us shortly after one of our launches, roughly along the launch heading, is
 * ours and keeps that tag while it is tracked. Any other track that persists is hostile, as is one
 * of our own whose received level keeps climbing (a weapon coming back toward us). Received level
 * is the reported signal excess plus our own estimated noise, so our speed changes do not look
 * like a closing torpedo. Active fixes refine both.
 */
final class ThreatBoard {
	/** A torpedo we launched. */
	static final class Own {
		double launchTime;
		double lx, ly;
		double subHeading;
		double aimBearing;
		double launchSpeed;
		boolean claimed;
		/** Predicted track, one point per {@link #PRED_STEP} seconds after launch. */
		double[] px, py;

		/** Predicted position {@code age} seconds after launch (the last point beyond the table). */
		double predX(double age) {
			int i = (int) Math.clamp(Math.round(age / PRED_STEP), 0, px.length - 1);
			return px[i];
		}

		double predY(double age) {
			int i = (int) Math.clamp(Math.round(age / PRED_STEP), 0, py.length - 1);
			return py[i];
		}
	}

	private static final double PRED_STEP = 0.5;
	private static final double PRED_SPAN = 40;

	/** A heard torpedo contact. */
	static final class Track {
		double firstSeen, lastSeen;
		double bearing;
		double rate; // rad/s
		double rl = Double.NaN; // smoothed received level (signal excess + own noise)
		double minRl = Double.NaN;
		boolean own;
		boolean hostile;
		double unexplainedSince = Double.NaN;
		int updates;
		/** The sonar classified it as a torpedo at least once (not just a fast speed estimate). */
		boolean classified;
		double fixX = Double.NaN, fixY = Double.NaN, fixTime = Double.NEGATIVE_INFINITY;
	}

	final List<Own> own = new ArrayList<>();
	final List<Track> tracks = new ArrayList<>();
	private final List<Track> lostOwn = new ArrayList<>();
	/**
	 * Torpedoes that ran out of fuel. A weapon coasting to a stop can turn into a slow
	 * "submarine" right where its torpedo track ends (engine 0.1.3 classified by speed alone; since
	 * 0.1.4 a coasting weapon keeps its torpedo tonal until it is too faint to classify). Followed by
	 * continuity.
	 */
	private final List<Track> spent = new ArrayList<>();
	/** Time of the last hostile detection (any track). */
	double lastHostile = Double.NEGATIVE_INFINITY;
	/** Start of the current hostile episode. */
	double hostileSince = Double.NEGATIVE_INFINITY;
	double hostileBearing = Double.NaN;
	double hostileRange = Double.NaN;
	/** Time and bearing of the last suspected enemy launch transient. */
	double alertTime = Double.NEGATIVE_INFINITY;
	double alertBearing = Double.NaN;

	void addOwn(double now, double x, double y, double subHeading, double aimBearing) {
		addOwn(now, x, y, subHeading, aimBearing, 5);
	}

	/**
	 * Records one of our launches. The weapon leaves the bow along the boat's heading and turns
	 * toward its aim bearing at the rate its fins allow while it accelerates; the predicted track is
	 * what identifies it among the torpedo contacts that appear in the next seconds.
	 */
	void addOwn(double now, double x, double y, double subHeading, double aimBearing, double launchSpeed) {
		addOwn(now, x, y, subHeading, aimBearing, launchSpeed, Double.NaN);
	}

	/**
	 * As above, for a boat turning at {@code yawRate} (rad/s, NaN if unknown): the weapon leaves the
	 * tube still turning with the boat and needs seconds to check that swing before it can turn
	 * toward its aim.
	 */
	void addOwn(double now, double x, double y, double subHeading, double aimBearing, double launchSpeed,
			double yawRate) {
		Own o = new Own();
		o.launchTime = now;
		o.lx = x;
		o.ly = y;
		o.subHeading = subHeading;
		o.aimBearing = aimBearing;
		o.launchSpeed = launchSpeed;
		int n = (int) (PRED_SPAN / PRED_STEP) + 1;
		o.px = new double[n];
		o.py = new double[n];
		double h = subHeading, v = Math.max(launchSpeed, 2);
		double cx = x + Math.sin(subHeading) * 40, cy = y + Math.cos(subHeading) * 40;
		boolean inertia = Double.isFinite(yawRate);
		double w = inertia ? yawRate : 0;
		for (int i = 0; i < n; i++) {
			o.px[i] = cx;
			o.py[i] = cy;
			double authority = Math.min(1, (v / 20) * (v / 20));
			double maxTurn = 0.11 * authority * PRED_STEP;
			if (inertia) {
				double wCmd = Geo.clamp(Geo.diff(aimBearing, h) * 0.22, -0.11 * authority, 0.11 * authority);
				double dw = 0.015 * authority * PRED_STEP;
				w += Geo.clamp(wCmd - w, -dw, dw);
				h = Geo.norm(h + w * PRED_STEP);
			} else {
				h = Geo.norm(h + Geo.clamp(Geo.diff(aimBearing, h), -maxTurn, maxTurn));
			}
			v += (23 - v) * (1 - Math.exp(-PRED_STEP / 3.5));
			cx += Math.sin(h) * v * PRED_STEP;
			cy += Math.cos(h) * v * PRED_STEP;
		}
		own.add(o);
	}

	int ownInWater(double now) {
		int n = 0;
		for (Own o : own) {
			if (now - o.launchTime < 250) {
				n++;
			}
		}
		return n;
	}

	/**
	 * Claims an unclaimed recent launch for a new track appearing on this bearing: the launch whose
	 * predicted position lies closest to the bearing, within a tolerance that grows with the
	 * prediction's age. (A hostile weapon launched at the same moment from elsewhere must not
	 * take over our claim, or our own torpedo would then look hostile.)
	 */
	private boolean claimLaunch(double now, double x, double y, double bearing) {
		Own best = null;
		double bestScore = 1;
		for (Own o : own) {
			double age = now - o.launchTime;
			if (o.claimed || age < 0 || age > 30) {
				continue;
			}
			double pb = Geo.bearing(x, y, o.predX(age), o.predY(age));
			double tol = Math.toRadians(15 + 1.2 * age);
			double score = Math.abs(Geo.diff(bearing, pb)) / tol;
			if (score < bestScore) {
				bestScore = score;
				best = o;
			}
		}
		if (best != null) {
			best.claimed = true;
			return true;
		}
		return false;
	}

	/**
	 * A new track right next to one of our young tracked weapons is that weapon (or its salvo
	 * partner) after a track split. Older weapons are far down range, where an incoming torpedo
	 * would share their bearing.
	 */
	private boolean nearOwnTrack(double now, double bearing) {
		for (Track tr : tracks) {
			if (tr.own && !tr.hostile && now - tr.firstSeen < 30
					&& Math.abs(Geo.diff(bearing, tr.bearing)) < Math.toRadians(15)) {
				return true;
			}
		}
		return false;
	}

	/** A new track close to where a lost own track was heading is the same weapon. */
	private boolean reacquireOwn(double now, double bearing) {
		for (Track tr : lostOwn) {
			double gap = now - tr.lastSeen;
			if (gap > 45) {
				continue;
			}
			double predicted = tr.bearing + tr.rate * Math.min(gap, 15);
			if (Math.abs(Geo.diff(bearing, predicted)) < Math.toRadians(12 + gap * 0.5)) {
				lostOwn.remove(tr);
				return true;
			}
		}
		return false;
	}

	/**
	 * @param noiseLevel
	 *            our own estimated noise level (dB) outside the baffles
	 * @param heading
	 *            our heading, for the baffle check
	 */
	void update(double now, double heading, double noiseLevel, List<SonarContact> torpedoContacts) {
		update(now, Double.NaN, Double.NaN, heading, noiseLevel, torpedoContacts);
	}

	void update(double now, double x, double y, double heading, double noiseLevel, List<SonarContact> torpedoContacts) {
		for (SonarContact c : torpedoContacts) {
			Track best = null;
			double bestOff = Math.toRadians(9);
			for (Track tr : tracks) {
				double predicted = tr.bearing + tr.rate * Math.min(now - tr.lastSeen, 3);
				double off = Math.min(Math.abs(Geo.diff(c.bearing(), predicted)),
						Math.abs(Geo.diff(c.bearing(), tr.bearing)));
				if (off < bestOff) {
					bestOff = off;
					best = tr;
				}
			}
			if (best == null) {
				best = new Track();
				best.firstSeen = now;
				best.bearing = c.bearing();
				best.own = (Double.isFinite(x) && claimLaunch(now, x, y, c.bearing())) || reacquireOwn(now, c.bearing())
						|| nearOwnTrack(now, c.bearing());
				tracks.add(best);
			} else {
				double dt = now - best.lastSeen;
				if (dt > 0.2) {
					double r = Geo.diff(c.bearing(), best.bearing) / dt;
					best.rate = best.updates < 3 ? r : best.rate * 0.8 + r * 0.2;
				}
				best.bearing = c.bearing();
			}
			best.lastSeen = now;
			boolean baffled = Math.abs(Geo.diff(c.bearing(), heading)) > Math.toRadians(130);
			double rl = c.signalExcess() + noiseLevel + (baffled ? 20 : 0);
			best.rl = Double.isNaN(best.rl) ? rl : best.rl * 0.97 + rl * 0.03;
			// Baseline only once the weapon is up to speed (it gets ~14 dB louder while accelerating).
			if (now - best.firstSeen > 20 && (Double.isNaN(best.minRl) || best.rl < best.minRl)) {
				best.minRl = best.rl;
			}
			best.updates++;
			best.classified |= c.classification() == SonarContact.Classification.TORPEDO;

			if (!best.hostile) {
				boolean explained = best.own;
				boolean alerted = now - alertTime < 25 && Math.abs(Geo.diff(c.bearing(), alertBearing)) < Math.toRadians(25);
				if (explained) {
					best.unexplainedSince = Double.NaN;
				} else if (Double.isNaN(best.unexplainedSince)) {
					best.unexplainedSince = now;
				} else if (now - best.unexplainedSince > confirmTime(best, alerted)) {
					best.hostile = true;
				}
			}
			if (best.hostile) {
				hostileUpdate(now, best, c.bearing());
			}
		}
		for (int i = tracks.size() - 1; i >= 0; i--) {
			Track tr = tracks.get(i);
			if (now - tr.lastSeen > 4) {
				if (tr.own && !tr.hostile) {
					lostOwn.add(tr);
				}
				tracks.remove(i);
			}
		}
		lostOwn.removeIf(tr -> now - tr.lastSeen > 45);
		spent.removeIf(tr -> now - tr.lastSeen > 6 || now - tr.firstSeen > 100);
		own.removeIf(o -> now - o.launchTime > 300);
	}

	/**
	 * Seconds an unexplained torpedo track must persist before it counts as hostile. A faint
	 * contact too weak to classify is a torpedo only by its speed estimate, which is off by up to
	 * half on such contacts: a boat sprinting several kilometres away flickers in and out of the
	 * torpedo speed band. A real weapon keeps coming and soon classifies, so an unclassified track
	 * must hold for longer and with several updates.
	 */
	private double confirmTime(Track tr, boolean alerted) {
		if (!persistUnclassified || tr.classified) {
			return alerted ? 0.3 : 1.5;
		}
		return tr.updates < 4 ? Double.MAX_VALUE : (alerted ? 2 : 5);
	}

	/** Require persistence from unclassified torpedo tracks (see {@link #confirmTime}). */
	boolean persistUnclassified = true;

	/**
	 * True if a contact that the sonar calls a submarine is really a torpedo coasting after its fuel
	 * ran out. It must take over from a long-held torpedo track at the moment that track stops, at a
	 * speed only a decelerating torpedo has (a quiet boat glides far slower), with no torpedo contact
	 * still on that bearing. It is then followed by continuity for as long as a coasting torpedo can
	 * last. Call before {@link #update} in the same tick.
	 */
	boolean spentTorpedo(double now, SonarContact contact, List<SonarContact> torpedoContacts) {
		double bearing = contact.bearing();
		double tol = Math.toRadians(5);
		for (Track tr : spent) {
			double predicted = tr.bearing + tr.rate * Math.min(now - tr.lastSeen, 3);
			if (Math.abs(Geo.diff(bearing, predicted)) < tol) {
				follow(tr, now, bearing);
				return true;
			}
		}
		if (contact.estimatedSpeed() < 7) {
			return false;
		}
		for (Track tr : tracks) {
			if (tr.updates < 10 || now - tr.lastSeen > 1.5 || now - tr.firstSeen < 30) {
				continue;
			}
			double predicted = tr.bearing + tr.rate * Math.min(now - tr.lastSeen, 3);
			if (Math.abs(Geo.diff(bearing, predicted)) >= tol) {
				continue;
			}
			boolean stillTorpedo = false;
			for (SonarContact c : torpedoContacts) {
				if (Math.abs(Geo.diff(c.bearing(), predicted)) < Math.toRadians(4)) {
					stillTorpedo = true;
					break;
				}
			}
			if (stillTorpedo) {
				continue; // the weapon is still running: this is something else on its bearing
			}
			Track s = new Track();
			s.firstSeen = now;
			s.bearing = tr.bearing;
			s.rate = tr.rate;
			s.lastSeen = tr.lastSeen;
			follow(s, now, bearing);
			spent.add(s);
			return true;
		}
		return false;
	}

	private static void follow(Track tr, double now, double bearing) {
		double dt = now - tr.lastSeen;
		if (dt > 0.2) {
			tr.rate = Geo.clamp(Geo.diff(bearing, tr.bearing) / dt, -0.05, 0.05);
		}
		tr.bearing = bearing;
		tr.lastSeen = now;
	}

	/**
	 * Active return classified as a torpedo at (px, py): if it is closing on us (two fixes), or no
	 * own torpedo can be anywhere near it, it is hostile.
	 */
	void activeTorpedo(double now, double x, double y, double px, double py, double bearing) {
		Track best = null;
		double bestOff = Math.toRadians(10);
		for (Track tr : tracks) {
			double off = Math.abs(Geo.diff(bearing, tr.bearing));
			if (off < bestOff) {
				bestOff = off;
				best = tr;
			}
		}
		if (best == null) {
			return;
		}
		double range = Geo.dist(x, y, px, py);
		if (!Double.isNaN(best.fixX) && now - best.fixTime > 2 && now - best.fixTime < 30) {
			double before = Geo.dist(x, y, best.fixX, best.fixY);
			double closing = (before - range) / (now - best.fixTime);
			if (closing > 6 && range < 3500) {
				best.hostile = true;
			} else if (closing < -3) {
				best.hostile = false; // running away from us: not a threat to us
				best.own = true;
			}
		}
		best.fixX = px;
		best.fixY = py;
		best.fixTime = now;
		if (best.hostile) {
			if (hostileUpdate(now, best, bearing)) {
				hostileRange = range;
			}
		}
	}

	/**
	 * A hostile track was heard. Only a weapon that can still be running counts: a track first
	 * heard longer ago than a torpedo's endurance is a spent one coasting to a stop (it keeps its
	 * torpedo tonal), and must neither prolong the evasion nor mask a fresh salvo behind it. Each
	 * live track keeps the evasion going until it too must have run dry.
	 *
	 * @return true if the track is live
	 */
	private boolean hostileUpdate(double now, Track tr, double bearing) {
		if (perTrackEndurance && now - tr.firstSeen > ENDURANCE) {
			return false;
		}
		if (lastHostile < now - 60) {
			hostileSince = now;
		}
		lastHostile = now;
		hostileBearing = bearing;
		liveUntil = Math.max(liveUntil, perTrackEndurance ? tr.firstSeen + ENDURANCE : hostileSince + ENDURANCE);
		return true;
	}

	/** Seconds from first hearing a weapon until it must have run out of fuel (240 s, with margin). */
	static final double ENDURANCE = 265;
	/** Time until which some live hostile weapon may still be running. */
	double liveUntil = Double.NEGATIVE_INFINITY;
	/** Evasion lasts per hostile track (not per episode, which a spent weapon can keep open). */
	boolean perTrackEndurance = true;

	/** Records a suspected enemy launch transient on a bearing. */
	void alert(double now, double bearing) {
		alertTime = now;
		alertBearing = bearing;
	}

	/**
	 * Bearing of the longest-held live hostile track heard in the last 3 s (the weapon that started
	 * the evasion), falling back to the latest hostile bearing. A track born later is more often one
	 * of our own torpedoes re-acquired after the turn away.
	 */
	double primaryHostileBearing(double now) {
		Track best = null;
		for (Track tr : tracks) {
			if (tr.hostile && now - tr.lastSeen < 3 && now - tr.firstSeen <= ENDURANCE
					&& (best == null || tr.firstSeen < best.firstSeen)) {
				best = tr;
			}
		}
		return best != null ? best.bearing : hostileBearing;
	}

	/** Bearing of the loudest live hostile track heard in the last 3 s (the nearest weapon, roughly). */
	double loudestHostileBearing(double now) {
		Track best = null;
		for (Track tr : tracks) {
			if (tr.hostile && now - tr.lastSeen < 3 && now - tr.firstSeen <= ENDURANCE && Double.isFinite(tr.rl)
					&& (best == null || tr.rl > best.rl)) {
				best = tr;
			}
		}
		return best != null ? best.bearing : hostileBearing;
	}

	boolean anyHostileRecently(double now, double window) {
		return now - lastHostile < window;
	}

	/** True if some own-tagged torpedo is getting louder (possibly turning back toward us). */
	boolean anySuspicious(double now) {
		for (Track tr : tracks) {
			if (tr.own && !tr.hostile && now - tr.firstSeen > 40 && tr.rl > tr.minRl + 6 && now - tr.lastSeen < 3) {
				return true;
			}
		}
		return false;
	}
}
