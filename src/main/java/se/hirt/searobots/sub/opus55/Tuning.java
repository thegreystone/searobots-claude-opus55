package se.hirt.searobots.sub.opus55;

/**
 * Tactical parameters, gathered in one place so that development tools can evaluate variants side
 * by side. The league always uses the defaults through {@link Opus55Submarine}'s public
 * constructor; an instance is per submarine (no shared state).
 */
final class Tuning {
	/** Fire on a good passive solution without pinging first (the torpedoes find the target). */
	boolean passiveFire = true;
	/** Largest track uncertainty (m) accepted for a passive shot. */
	double passiveSigmaMax = 900;
	/** Within this estimated range (m) a passive shot accepts uncertainty up to passiveSigmaClose (0 = off). */
	double passiveCloseRange = 1800, passiveSigmaClose = 0;
	/** Longest time (s) since the last passive bearing accepted for a passive shot. */
	double passiveBearingAge = 20;
	/** Estimated range (m) below which stalking turns into an attack. */
	double attackTrigger = 2450;
	/** Firing envelope (m) for the measured or estimated range. */
	double fireMin = 500, fireMax = 2750;
	/** Shortest estimated range (m) at which a passive (no ping) shot is taken. */
	double passiveMinRange = 0;
	/** Speed (m/s) while setting up a shot on the run, and the least speed to fire at. */
	double runOutSpeed = 12, runOutMinSpeed = 7.5;
	/** Search from vantage points chosen by acoustic line of sight over unsearched water. */
	boolean vantageSearch = false;
	/** Quiet time (s) after which, and least time (s) between, pings from a reached vantage point. */
	double vantagePingSilence = 240, vantagePingGap = 200;
	/** Evade along the course that best combines chase time, room to run and turn (not straight away). */
	boolean evadeCourse = true;
	/** Unclassified (speed-only) torpedo tracks must persist before they count as hostile. */
	boolean persistUnclassified = true;
	/** An unclassified fast contact on the bearing of a distant known enemy is that enemy, not a torpedo. */
	boolean enemyBearingGuard = true;
	/** Evade until every live hostile track's weapon must have run dry (not per episode). */
	boolean perTrackEndurance = true;
	/** Silence (s) after which the search spreads away from where its pings found nothing (0 = never). */
	double spreadSearchAfter = 1500;
	/** Urgent shots (enemy just pinged, or close): full speed, and turn away between the salvo's shots. */
	boolean urgentRun = true;
	/** While evading, slow down (to 10, not 7 m/s) only for terrain danger within 20 s (not 45 s). */
	boolean fleeTerrainRisk = true;
	/** While evading, run on toward the edge and then along it instead of turning inward early. */
	boolean hugEdge = false;
	/** Apply {@link #fleeTerrainRisk} also while escaping after our own salvo. */
	boolean escapeTerrainRisk = false;
	/**
	 * Cruising depth policy: 0 below the deepest thermocline (stealthy, but terrain and the layer then
	 * hide shallow enemies too), 1 a fixed depth ({@link #fixedDepth}), 2 the band most enemies use
	 * (same side of the layers as depths of 60-140 m).
	 */
	int depthMode = 0;
	/** Cruising depth (m, negative) for depth mode 1. */
	double fixedDepth = -110;
	/** Depth mode 0: depth without layers, margin below the deepest layer, and deepest allowed (m). */
	double deepBase = -220, deepBelowLayer = 40, deepMax = -330;
	/** Silence (s) in search after which we cruise in the enemies' usual depth band to hear them (0 = never). */
	double shallowSearchAfter = 0;
	/** Search silence (s) after which search pings come every {@link #latePingGap} seconds instead of 360. */
	double latePingSilence = 1e9, latePingGap = 360;
	/** Predict our own torpedoes' first seconds with the swing they inherit from a turning boat. */
	boolean ownYawModel = false;
	/** Turning about to run, go the way that does not swing the bow across the threat (if not much longer). */
	boolean turnAwayFromThreat = false;
	/** Stalking or searching, turn under power at this speed (0 = glide) when the turn exceeds the angle (deg). */
	double turnPowerSpeed = 0, turnPowerAngle = 70;
	/** Which hostile track the evasion runs from: 0 the latest heard, 1 the longest held, 2 the loudest. */
	int evadeThreatPick = 0;
	/** Enemy speed (m/s) above which it counts as fast (0 = never), and the attack and firing ranges then. */
	double fastEnemySpeed = 0, fastAttackTrigger = 3200, fastFireMax = 3500;
	/** Least time (s) between salvos, and how long (s) we run after one. */
	double salvoCooldown = 150, escapeTime = 270;
	/** Gliding speed band (m/s): coast down to the low speed, power up to the high one. */
	double glideLow = 2.4, glideHigh = 4.8;
	/** Torpedoes per salvo. */
	int salvoSize = 2;
	/**
	 * Seconds between the torpedoes of a salvo. Since engine 0.1.5 a blast cripples torpedoes within
	 * ~27 m and sets off armed warheads within ~14 m, so the second weapon must trail well clear of the
	 * first to survive its detonation and finish the target.
	 */
	double salvoGap = 6.0;
	/** Passive shots require a fix or a bearings-only solution from the last 90 seconds. */
	boolean passiveNeedsRecentRange = true;
	/**
	 * Answer to a fresh enemy ping from inside 3.5 km: 0 shoots back when armed, 1 always runs, 2
	 * shoots back only with a ready passive solution and runs otherwise.
	 */
	int pingResponse = 0;
	/**
	 * If positive, any enemy ping counts as news once this many seconds have passed since we last
	 * answered one (0: only a ping after 90 s of silence). Constant pingers then get answered too.
	 */
	double pingRespondGap = 0;
	/** Estimated range (m) inside which an enemy ping is answered. */
	double pingResponseRange = 3500;
	/** Longest range (m) for an urgent shot (enemy just pinged us); 0 = the normal envelope. */
	double urgentFireMax = 4200;
	/** Answer an enemy ping with a shot out to {@link #urgentFireMax} (not just fireMax + 1000). */
	boolean pingShootRangeUrgent = false;
	/** Turn the way that comes round sooner given the yaw lag: 0 never, 1 evading/escaping/attacking, 2 always. */
	int yawAwareTurns = 0;
	/** The evasion course's turn cost uses the time to come round given the yaw lag (pair with yawAwareTurns). */
	boolean yawAwareCourse = false;
	/** Fire back while evading a torpedo (the boat keeps turning away; the torpedoes turn back). */
	boolean evadeShot = true;
	/** Largest track uncertainty (m) and range (m) for such a snap shot. */
	double evadeShotSigma = 1200, evadeShotMaxRange = 3300;
	/** Ping while evading when the track is too vague for a snap shot (the enemy has found us anyway). */
	boolean evadePing = false;
	/** Bearings-only solutions: ignore above this residual chi-square, or inflate their sigma by sqrt(chi2/ref) (off). */
	double tmaChi2Max = 1e9, tmaChi2Ref = 0;
	/** Bearings-only TMA prior on target speed (m/s). */
	double tmaSigmaV = 5.0;
	/** A target receding (aspect above the limit, degrees, faster than the speed) is only shot inside aspectFireMax (off). */
	double aspectLimit = 180, aspectMinSpeed = 2, aspectFireMax = 1800;
	/** Contact's angle off the bow (degrees) while stalking a contact of known range inside 4 km. */
	double stalkOffsetClose = 60;
	/** Least angle off the bow (degrees) of the aim point for a deliberate (not urgent) shot. */
	double shootMinRel = 70;
	/** Terrain-avoidance costs used before November 26 (wide boundary margin, light shoal penalty). */
	boolean legacyEdgeCost = false;
	/** Keep coasting (spent) torpedoes out of the enemy track and degenerate target motion out of launch orders. */
	boolean phantomGuards = true;
	/**
	 * Trust the sonar's TORPEDO / SUBMARINE classification (blade-rate tonal and echo extent since
	 * engine 0.1.4) and fall back to the speed estimate only for unclassified contacts. Fewer false
	 * evasions, but no measurable difference in results (November 29), so off.
	 */
	boolean trustClassification = false;
	/**
	 * Only an unclassified contact can be a spent torpedo: since engine 0.1.4 a coasting torpedo
	 * keeps its torpedo tonal, so a contact the sonar calls a submarine is one. Neutral, so off.
	 */
	boolean spentOnlyUnknown = false;
	/** Torpedoes pitch up as steeply as the ground ahead requires (not a fixed 20 degrees). */
	boolean torpedoClimb = true;
	/** Torpedoes steer around shoals that reach almost to the surface. */
	boolean torpedoShoals = true;
	/** Torpedoes home silently on a passive bearing until the predicted range is short (no pings). */
	boolean torpedoPassive = false;
	/** Seconds after launch before a torpedo starts pinging. */
	double torpedoHoldoff = 5;
	/** Predicted range (m) inside which a silently homing torpedo starts pinging. */
	double torpedoPingRange = 500;
	/** Smoothing time constant (s) for the passive line-of-sight rate. */
	double torpedoPassiveRateTau = 2.0;
	/** A silent torpedo runs without pinging for this long (s) on the launch estimate alone. */
	double torpedoSilentRun = 30;
	/** Passive homing only once this far (m) from our own boat's promised position. */
	double torpedoOwnerClear = 400;
}
