package se.hirt.searobots.sub.opus55;

import java.util.Locale;

/**
 * The launch order handed from the submarine to its torpedo through
 * {@code TorpedoLaunchCommand.missionData}: the target estimate and the owner's escape plan, so
 * the torpedo can avoid homing on its own submarine (there is no friend-or-foe identification).
 * Encoded as {@code key=value} pairs separated by semicolons, using {@link Locale#ROOT} numbers.
 */
final class Mission {
	/** Target position estimate at launch (world metres). */
	double tx, ty, tz = -150;
	/** Target velocity estimate (m/s); zero if unknown. */
	double tvx, tvy;
	/** Uncertainty of the target position at launch (metres). */
	double tu = 300;
	/** Owner position at launch. */
	double ox, oy, oz;
	/** Owner's promised escape: heading (radians) and speed (m/s) from the launch point. */
	double oh, os;
	/** Owner exclusion: base radius (m) and growth (m/s) around the promised escape track. */
	double oRadius = 400, oGrowth = 3.0;
	/** Minimum time (s) before the torpedo may accept any contact (lets it clear its owner). */
	double holdoff = 6;
	/** Shots after the first of a salvo aim slightly off the estimate to spread the search. */
	double spread;
	boolean valid;

	String encode() {
		return String.format(Locale.ROOT,
				"v=2;tx=%.1f;ty=%.1f;tz=%.1f;tvx=%.2f;tvy=%.2f;tu=%.0f;ox=%.1f;oy=%.1f;oz=%.1f;oh=%.4f;os=%.2f;"
						+ "or=%.0f;og=%.2f;ho=%.1f;sp=%.1f",
				tx, ty, tz, tvx, tvy, tu, ox, oy, oz, oh, os, oRadius, oGrowth, holdoff, spread);
	}

	static Mission decode(String data) {
		Mission m = new Mission();
		if (data == null || data.isBlank()) {
			return m;
		}
		try {
			for (String part : data.split(";")) {
				int eq = part.indexOf('=');
				if (eq <= 0) {
					continue;
				}
				String k = part.substring(0, eq).trim();
				double v = Double.parseDouble(part.substring(eq + 1).trim());
				if (!Double.isFinite(v)) {
					continue;
				}
				switch (k) {
				case "tx" -> m.tx = v;
				case "ty" -> m.ty = v;
				case "tz" -> m.tz = v;
				case "tvx" -> m.tvx = v;
				case "tvy" -> m.tvy = v;
				case "tu" -> m.tu = v;
				case "ox" -> m.ox = v;
				case "oy" -> m.oy = v;
				case "oz" -> m.oz = v;
				case "oh" -> m.oh = v;
				case "os" -> m.os = v;
				case "or" -> m.oRadius = v;
				case "og" -> m.oGrowth = v;
				case "ho" -> m.holdoff = v;
				case "sp" -> m.spread = v;
				default -> {
				}
				}
			}
			m.valid = true;
		} catch (NumberFormatException e) {
			m.valid = false;
		}
		return m;
	}

	/** Where the owner promised to be {@code t} seconds after launch. */
	double ownerX(double t) {
		return ox + Math.sin(oh) * os * t;
	}

	double ownerY(double t) {
		return oy + Math.cos(oh) * os * t;
	}

	/** True if a contact at (x, y) could be the owner at time t after launch. */
	boolean couldBeOwner(double x, double y, double t) {
		double r = oRadius + oGrowth * t;
		if (Geo.dist(x, y, ownerX(t), ownerY(t)) < r) {
			return true;
		}
		// Also protect the launch point itself for the first minute (the owner may not have moved).
		return t < 60 && Geo.dist(x, y, ox, oy) < oRadius;
	}

	/** Top speed of any submarine (m/s); the owner cannot outrun this. */
	static final double OWNER_MAX_SPEED = 15.0;

	/** True if (x, y) is farther from the launch point than the owner could possibly be by time t. */
	boolean beyondOwnerReach(double x, double y, double t) {
		return Geo.dist(x, y, ox, oy) > OWNER_MAX_SPEED * (t + 3) + 100;
	}

	/**
	 * Identification test for a contact at (x, y): it must be clearly nearer the predicted target
	 * position (px, py) than the owner's promised position, and outside the owner zone.
	 */
	boolean acceptable(double x, double y, double px, double py, double t) {
		if (couldBeOwner(x, y, t)) {
			return false;
		}
		double toTarget = Geo.dist(x, y, px, py);
		double toOwner = Math.min(Geo.dist(x, y, ownerX(t), ownerY(t)), t < 90 ? Geo.dist(x, y, ox, oy) : 1e9);
		return toTarget < toOwner * 0.6;
	}
}
