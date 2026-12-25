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
	/** Fire back while evading a torpedo (the boat keeps turning away; the torpedoes turn back). */
	boolean evadeShot = true;
	/** Largest track uncertainty (m) and range (m) for such a snap shot. */
	double evadeShotSigma = 1200, evadeShotMaxRange = 3300;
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
}
