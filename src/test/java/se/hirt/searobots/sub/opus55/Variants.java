package se.hirt.searobots.sub.opus55;

/** Tactical variants for side-by-side evaluation in the lab (not part of the submission). */
public final class Variants {
	private Variants() {
	}

	/** Always pings for a fix before shooting. */
	public static final class PingFire extends Opus55Submarine {
		public PingFire() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.passiveFire = false;
			return t;
		}
	}

	/** Long-range shot on the run: ping-fix from ~3 km, fire between 1.9 and 3.3 km. */
	public static final class LongShot extends Opus55Submarine {
		public LongShot() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.passiveFire = false;
			t.attackTrigger = 3200;
			t.fireMin = 1500;
			t.fireMax = 3400;
			return t;
		}
	}

	/** Passive shots only from beyond 2 km; closer in, ping first. */
	public static final class PassiveFar extends Opus55Submarine {
		public PassiveFar() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.passiveMinRange = 2000;
			t.attackTrigger = 2900;
			t.fireMax = 3200;
			return t;
		}
	}

	/** Sets up shots on the run at a quieter 6 m/s. */
	public static final class QuietRunOut extends Opus55Submarine {
		public QuietRunOut() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.runOutSpeed = 6;
			t.runOutMinSpeed = 3.5;
			return t;
		}
	}

	/** Three torpedoes per salvo. */
	public static final class Salvo3 extends Opus55Submarine {
		public Salvo3() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.salvoSize = 3;
			return t;
		}
	}

	/** Sets up shots on the run at full speed. */
	public static final class FastRunOut extends Opus55Submarine {
		public FastRunOut() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.runOutSpeed = 15;
			t.runOutMinSpeed = 10;
			return t;
		}
	}

	/** Attacks from closer in. */
	public static final class CloseShot extends Opus55Submarine {
		public CloseShot() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.attackTrigger = 2000;
			t.fireMax = 2400;
			return t;
		}
	}

	/** Demands a tighter passive solution before shooting without a ping. */
	public static final class PassiveTight extends Opus55Submarine {
		public PassiveTight() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.passiveSigmaMax = 550;
			return t;
		}
	}

	/** Accepts a looser passive solution before shooting without a ping. */
	public static final class PassiveLoose extends Opus55Submarine {
		public PassiveLoose() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.passiveSigmaMax = 1400;
			return t;
		}
	}

	/** Passive shots on any sufficiently tight track, however old its last range evidence. */
	public static final class NoRecentRange extends Opus55Submarine {
		public NoRecentRange() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.passiveNeedsRecentRange = false;
			return t;
		}
	}

	/** Never shoots back at a fresh enemy ping: runs instead. */
	public static final class PingRun extends Opus55Submarine {
		public PingRun() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.pingResponse = 1;
			return t;
		}
	}

	/** Shoots back at a fresh enemy ping only with a ready passive solution. */
	public static final class PingSolution extends Opus55Submarine {
		public PingSolution() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.pingResponse = 2;
			return t;
		}
	}

	/** Does not fire back while evading a torpedo (the default before November 26). */
	public static final class NoEvadeShot extends Opus55Submarine {
		public NoEvadeShot() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.evadeShot = false;
			return t;
		}
	}

	/** Stalks with the contact on the beam inside 4 km. */
	public static final class Stalk90 extends Opus55Submarine {
		public Stalk90() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.stalkOffsetClose = 90;
			return t;
		}
	}

	/** Stalks with the contact abaft the beam inside 4 km. */
	public static final class Stalk105 extends Opus55Submarine {
		public Stalk105() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.stalkOffsetClose = 105;
			return t;
		}
	}

	/** Deliberate shots only with the aim point abaft the beam. */
	public static final class ShootAft extends Opus55Submarine {
		public ShootAft() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.shootMinRel = 100;
			return t;
		}
	}

	/** Deliberate shots from 45 degrees off the bow. */
	public static final class Shoot45 extends Opus55Submarine {
		public Shoot45() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.shootMinRel = 45;
			return t;
		}
	}

	/** Deliberate shots at any angle off the bow, as soon as the boat is up to speed. */
	public static final class Shoot0 extends Opus55Submarine {
		public Shoot0() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.shootMinRel = 0;
			return t;
		}
	}

	/** Attacks from a little further out (passive fire kept). */
	public static final class Reach extends Opus55Submarine {
		public Reach() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.attackTrigger = 2800;
			t.fireMax = 3100;
			return t;
		}
	}

	/** Terrain avoidance with the costs used before November 26. */
	public static final class OldNav extends Opus55Submarine {
		public OldNav() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.legacyEdgeCost = true;
			return t;
		}
	}

	/** Without the spent-torpedo and degenerate-motion guards (before November 26). */
	public static final class NoPhantomGuards extends Opus55Submarine {
		public NoPhantomGuards() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.phantomGuards = false;
			return t;
		}
	}

	/** Trusts the sonar's classification (engine 0.1.4+); speed decides only for unclassified contacts. */
	public static final class TrustClass extends Opus55Submarine {
		public TrustClass() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.trustClassification = true;
			return t;
		}
	}

	/** {@link TrustClass}, and only unclassified contacts may be taken for spent torpedoes. */
	public static final class TrustClassSpent extends Opus55Submarine {
		public TrustClassSpent() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.trustClassification = true;
			t.spentOnlyUnknown = true;
			return t;
		}
	}

	/** Torpedo terrain handling before November 29: a fixed 20 degree climb, no shoal avoidance. */
	public static final class OldTorpedoTerrain extends Opus55Submarine {
		public OldTorpedoTerrain() {
			super(tuning());
		}

		private static Tuning tuning() {
			var t = new Tuning();
			t.torpedoClimb = false;
			t.torpedoShoals = false;
			return t;
		}
	}
}
