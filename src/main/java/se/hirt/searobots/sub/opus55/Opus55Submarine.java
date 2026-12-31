package se.hirt.searobots.sub.opus55;

import java.util.ArrayList;
import java.util.List;

import se.hirt.searobots.api.ContactEstimate;
import se.hirt.searobots.api.ExplosionEvent;
import se.hirt.searobots.api.FiringSolution;
import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.MatchContext;
import se.hirt.searobots.api.Purpose;
import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.StrategicWaypoint;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.SubmarineInput;
import se.hirt.searobots.api.SubmarineOutput;
import se.hirt.searobots.api.SubmarineState;
import se.hirt.searobots.api.ThermalLayer;
import se.hirt.searobots.api.TorpedoController;
import se.hirt.searobots.api.TorpedoLaunchCommand;
import se.hirt.searobots.api.Waypoint;

/**
 * Opus 5.5: a clean-room SeaRobots attack submarine.
 * <p>
 * Modes: {@code SEARCH} (no contact) → {@code STALK} (passive track, closing in) → {@code ATTACK}
 * (setting up and firing a salvo) → {@code ESCAPE} (running from the expected answer), with
 * {@code EVADE} taking over whenever a hostile torpedo, or the launch transient of one, is heard.
 * <p>
 * Doctrine:
 * <ul>
 * <li><b>Silence.</b> Move by sprint-and-drift glides with the clutch disengaged most of the time
 * (15 dB quieter), deep and below the thermocline when the bottom allows it. Close at engine speed
 * only while the enemy's own noise masks ours.</li>
 * <li><b>Listen first.</b> Track the enemy passively, with our own bearings-only motion analysis
 * on beam legs. Ping only when the shot can follow immediately, or to answer an enemy ping.</li>
 * <li><b>Shoot on the run.</b> Fire with the target on the quarter while accelerating away; the
 * torpedoes turn and find it with their own sonar. A counter-salvo then has to win a long tail
 * chase before its fuel runs out.</li>
 * <li><b>Outlast torpedoes.</b> Any torpedo our own weapons cannot explain triggers a full-power run
 * directly away from it, held for the weapon's whole fuel endurance.</li>
 * </ul>
 */
public class Opus55Submarine implements SubmarineController {

	enum Mode {
		SEARCH, STALK, ATTACK, ESCAPE, EVADE
	}

	private static final double DT = 0.02;
	private static final double ESCAPE_PROMISE_SPEED = 11;

	private final Tuning tune;
	private MatchConfig config;
	private Navigator nav;
	private Search search;
	private double lastObserve = Double.NEGATIVE_INFINITY;
	private String searchStatus = "SEARCH";
	private int searchVantage = -1;
	private double searchLegLimit = 900;
	/** Where our search pings went out (they found nothing, or we would not be searching). */
	private final double[] pingX = new double[64], pingY = new double[64];
	private int pingCount;
	private final Helm helm = new Helm();
	private final EnemyTrack enemy = new EnemyTrack();
	private final ThreatBoard threats = new ThreatBoard();
	private final List<StrategicWaypoint> objectives = new ArrayList<>();
	private int objectiveIndex;

	private Mode mode = Mode.SEARCH;
	private double modeSince;
	private double t;
	private double lastPing = -1000;
	private double lastSalvo = -1000;
	private int salvoLeft, salvoTotal;
	private double nextShot;
	private double salvoAimX, salvoAimY;
	private double egressHeading;
	private double evadeUntil = -1;
	private double evadeHeading;
	private double evadeThreat = Double.NaN, evadeChosen = Double.NEGATIVE_INFINITY;
	private double preferredDepth = -220;
	/** Depth that best hears boats at the usual shallower depths (for a long fruitless search). */
	private double bandDepth = -110;
	private double searchX = Double.NaN, searchY = Double.NaN, searchSince;
	private double sideSign = 1;
	private double lastEnemySe = Double.NaN;
	private double enemyPingTime = Double.NEGATIVE_INFINITY;
	private double enemyPingBearing = Double.NaN;
	private boolean freshEnemyPing;
	private double lastPingEscape = Double.NEGATIVE_INFINITY;
	private double lastPingResponse = Double.NEGATIVE_INFINITY;
	private double escapeHeading;
	private double lostX, lostY, lostVx, lostVy;
	private double lostTime = Double.NEGATIVE_INFINITY;
	private boolean lostSearched = true;
	private double enemyRl = Double.NaN;
	private double lastSubHeard = Double.NEGATIVE_INFINITY;
	private double blipStart = Double.NaN, blipBearing, blipMaxSe, blipLast;
	private boolean blipFromSilence;
	private double launchAlertTime = Double.NEGATIVE_INFINITY, launchAlertBearing;
	private double lastPreEvade = Double.NEGATIVE_INFINITY;
	private double enemyRlTime = Double.NEGATIVE_INFINITY;
	private double attackSide = 1;
	/** Firing envelope's outer limit for the current target (m). */
	private double fireMaxNow = 2750;
	private double recedingFireMax = Double.MAX_VALUE;
	private double yawRateNow, wMaxNow = 0.04;
	private double stuckSince = Double.NaN, backOffUntil = Double.NEGATIVE_INFINITY;
	private double lastBackOff = Double.NEGATIVE_INFINITY;

	// Diagnostics for development tools (read by tests; no effect on behaviour)
	double diagDesiredHeading, diagSafeHeading, diagSafeDepth, diagDesiredSpeed;
	String diagFixSource = "";
	String diagShot = "";
	int diagTorpsLeft;
	double diagLastSalvo;
	boolean diagSonar;
	String diagContacts = "";

	public Opus55Submarine() {
		this(new Tuning());
	}

	/** Development tools evaluate tactical variants through this constructor. */
	Opus55Submarine(Tuning tuning) {
		this.tune = tuning;
		enemy.tmaChi2Max = tuning.tmaChi2Max;
		enemy.tmaChi2Ref = tuning.tmaChi2Ref;
		enemy.tma.sigmaV = tuning.tmaSigmaV;
	}

	@Override
	public String name() {
		return "Opus 5.5";
	}

	@Override
	public String shortName() {
		return "O5";
	}

	@Override
	public TorpedoController createTorpedoController() {
		return new Opus55Torpedo(tune);
	}

	@Override
	public void onMatchStart(MatchContext context) {
		config = context.config();
		nav = new Navigator(context.terrain(), config.battleArea(), config.ratedDepth());
		nav.legacyEdgeCost = tune.legacyEdgeCost;
		search = tune.vantageSearch ? new Search(nav, config.battleArea().extent()) : null;
		threats.persistUnclassified = tune.persistUnclassified;
		threats.perTrackEndurance = tune.perTrackEndurance;
		enemy.reset();
		mode = Mode.SEARCH;
		t = 0;
		preferredDepth = switch (tune.depthMode) {
		case 1 -> tune.fixedDepth;
		case 2 -> enemyBandDepth(context.thermalLayers());
		default -> choosePreferredDepth(context.thermalLayers());
		};
		bandDepth = enemyBandDepth(context.thermalLayers());
	}

	/**
	 * The depth that hears (and is heard by) boats at the usual 60-140 m best: a sound path that crosses a
	 * thermocline loses 5-12 dB, one that stays on the same side gains 2 dB, and a path high above the
	 * sea floor clears more ridges. Out of the surface noise band, a little deep rather than shallow.
	 */
	private static double enemyBandDepth(List<ThermalLayer> layers) {
		double best = -110, bestScore = Double.MAX_VALUE;
		for (double d = -70; d >= -180; d -= 5) {
			double score = 0;
			for (double e = -60; e >= -140; e -= 20) {
				score += layerLossDb(d, e, layers);
			}
			score += Math.abs(d + 110) * 0.01;
			if (score < bestScore) {
				bestScore = score;
				best = d;
			}
		}
		return best;
	}

	/** Thermocline loss (dB) between two depths, as in the engine's sound model. */
	static double layerLossDb(double z1, double z2, List<ThermalLayer> layers) {
		double loss = 0;
		for (ThermalLayer l : layers) {
			double top = l.top(), bottom = l.bottom();
			boolean above1 = z1 > top, below1 = z1 < bottom, above2 = z2 > top, below2 = z2 < bottom;
			double cross = Math.clamp(3 + 0.5 * l.gradient(), 5, 12);
			if ((above1 && above2) || (below1 && below2)) {
				loss -= 2;
			} else if (above1 != above2 && below1 != below2) {
				loss += cross;
			} else if (l.thickness() < 1) {
				loss += cross;
			} else {
				loss += cross * Math.abs(Math.clamp(z1, bottom, top) - Math.clamp(z2, bottom, top)) / l.thickness();
			}
		}
		return loss;
	}

	/** Below the deepest thermocline when possible (quieter to listeners above), never too deep. */
	private double choosePreferredDepth(List<ThermalLayer> layers) {
		double depth = tune.deepBase;
		for (ThermalLayer l : layers) {
			depth = Math.min(depth, l.bottom() - tune.deepBelowLayer);
		}
		return Math.max(depth, tune.deepMax);
	}

	@Override
	public void setObjectives(List<StrategicWaypoint> list) {
		objectives.clear();
		if (list != null) {
			objectives.addAll(list);
		}
		objectiveIndex = 0;
	}

	Navigator navigator() {
		return nav;
	}

	Mode mode() {
		return mode;
	}

	EnemyTrack enemyTrack() {
		return enemy;
	}

	ThreatBoard threatBoard() {
		return threats;
	}

	@Override
	public void onTick(SubmarineInput in, SubmarineOutput out) {
		t = in.tick() * DT;
		var self = in.self();
		var pos = self.pose().position();
		double x = pos.x(), y = pos.y(), z = pos.z();
		double heading = self.pose().heading();
		double speed = self.surgeSpeed();

		enemy.coast(DT);
		yawRateNow = self.velocity().angular().z();
		wMaxNow = Math.max(1e-4, Helm.maxYawRate(Math.max(Math.abs(speed), 6), Helm.controlFactor(self.hp(), 1000)) * 0.9);
		processSonar(in, x, y, z);

		if (enemy.valid && t - enemy.updateTime > 240) {
			// Remember where it was heading so the search can start there.
			lostX = enemy.x;
			lostY = enemy.y;
			lostVx = enemy.velocityKnown ? enemy.vx : 0;
			lostVy = enemy.velocityKnown ? enemy.vy : 0;
			lostTime = t;
			lostSearched = false;
			enemy.reset();
		}
		double enemyRange = enemy.valid ? Geo.dist(x, y, enemy.x, enemy.y) : Double.NaN;
		double enemyBearing = enemy.valid ? Geo.bearing(x, y, enemy.x, enemy.y) : Double.NaN;

		// ---------------- Mode transitions ----------------
		if (threats.anyHostileRecently(t, 2.0)) {
			double until = threats.liveUntil;
			if (mode != Mode.EVADE) {
				setMode(Mode.EVADE);
				evadeUntil = until;
			} else {
				evadeUntil = Math.max(evadeUntil, until);
			}
			double threat = switch (tune.evadeThreatPick) {
			case 1 -> threats.primaryHostileBearing(t);
			case 2 -> threats.loudestHostileBearing(t);
			default -> threats.hostileBearing;
			};
			if (!tune.evadeCourse) {
				evadeHeading = Geo.norm(threat + Math.PI);
			} else if (Double.isNaN(evadeThreat) || t - evadeChosen > 5
					|| Math.abs(Geo.diff(threat, evadeThreat)) > Math.toRadians(15)) {
				evadeHeading = evadeCourse(x, y, heading, threat);
				evadeThreat = threat;
				evadeChosen = t;
			}
		}
		// A suspected launch transient from inside striking range: turn away and start running
		// before the weapon is even classified. If no torpedo shows up the run is cut short.
		if (t - launchAlertTime < 0.05 && mode != Mode.EVADE && mode != Mode.ATTACK && mode != Mode.ESCAPE
				&& (!enemy.valid || enemyRange < 4500) && t - lastPreEvade > 180) {
			lastPreEvade = t;
			setMode(Mode.EVADE);
			evadeUntil = t + 45;
			evadeHeading = tune.evadeCourse ? evadeCourse(x, y, heading, launchAlertBearing)
					: Geo.norm(launchAlertBearing + Math.PI);
			evadeThreat = launchAlertBearing;
			evadeChosen = t;
		}
		if (mode == Mode.EVADE && t > evadeUntil) {
			setMode(enemy.valid ? Mode.STALK : Mode.SEARCH);
		}
		if (mode == Mode.ESCAPE && t - modeSince > tune.escapeTime) {
			setMode(enemy.valid ? Mode.STALK : Mode.SEARCH);
		}
		// A first enemy ping after a silence means it now knows where we are: shoot back if we
		// can, otherwise leave. (Some opponents ping constantly; only a fresh one is news.)
		if (t - enemyPingTime < 0.05 && freshEnemyPing && mode != Mode.EVADE && mode != Mode.ESCAPE
				&& mode != Mode.ATTACK && (!enemy.valid || enemyRange < tune.pingResponseRange)) {
			lastPingResponse = t;
			boolean canShoot = self.torpedoesRemaining() > 0 && t - lastSalvo > 30
					&& (!enemy.valid || enemyRange < (tune.pingShootRangeUrgent ? Math.max(tune.fireMax + 1000,
							tune.urgentFireMax) : tune.fireMax + 1000));
			if (tune.pingResponse == 1) {
				canShoot = false;
			} else if (tune.pingResponse == 2) {
				canShoot &= enemy.valid && enemy.sigma < tune.passiveSigmaMax;
			}
			if (canShoot) {
				setMode(Mode.ATTACK);
			} else if (t - lastPingEscape > 240) {
				lastPingEscape = t;
				escapeHeading = Geo.norm(enemyPingBearing + Math.PI);
				setMode(Mode.ESCAPE);
			}
		}
		if (mode == Mode.SEARCH && enemy.valid) {
			setMode(Mode.STALK);
		}
		if ((mode == Mode.STALK || mode == Mode.ATTACK) && !enemy.valid) {
			setMode(Mode.SEARCH);
		}
		boolean armed = self.torpedoesRemaining() > 0 && t - lastSalvo > salvoCooldown();
		diagTorpsLeft = self.torpedoesRemaining();
		diagLastSalvo = lastSalvo;
		// A fast-running enemy is deaf to our launch and to the torpedo until it is close, and is about
		// to start its own attack: engage it from further out.
		boolean fastEnemy = tune.fastEnemySpeed > 0 && enemy.valid && enemy.velocityKnown
				&& enemy.speed() > tune.fastEnemySpeed;
		double attackTrigger = fastEnemy ? tune.fastAttackTrigger : tune.attackTrigger;
		fireMaxNow = fastEnemy ? tune.fastFireMax : tune.fireMax;
		// A target running away from us only has to keep going when it hears the torpedo; one heading
		// our way has to turn round first. Shoot at a receding target only from closer in.
		recedingFireMax = Double.MAX_VALUE;
		if (tune.aspectLimit < 180 && enemy.valid && enemy.velocityKnown && enemy.speed() > tune.aspectMinSpeed
				&& Math.abs(Geo.diff(enemy.heading(), Geo.bearing(enemy.x, enemy.y, x, y))) > Math
						.toRadians(tune.aspectLimit)) {
			recedingFireMax = tune.aspectFireMax;
			attackTrigger = Math.min(attackTrigger, tune.aspectFireMax - 300);
		}
		if (mode == Mode.STALK && armed && enemy.valid && enemyRange > tune.fireMin + 100
				&& enemyRange < attackTrigger) {
			setMode(Mode.ATTACK);
		}
		if (mode == Mode.ATTACK && t == modeSince) {
			attackSide = chooseRunOutSide(x, y, heading, enemyBearing);
		}

		// ---------------- Behaviour ----------------
		double desiredHeading = heading;
		double desiredDepth = preferredDepth;
		double desiredSpeed = 4;
		boolean glide = true;
		boolean wantPing = false;

		switch (mode) {
		case SEARCH -> {
			out.setStatus(searchStatus);
			boolean recentLoss = t - lostTime < 900 && !lostSearched;
			if (objectiveIndex < objectives.size()) {
				// Mandatory navigation objectives (set by test harnesses) come first, in order.
				var o = objectives.get(objectiveIndex);
				if (Geo.dist(x, y, o.x(), o.y()) < o.arrivalRadius()) {
					objectiveIndex++;
				}
				searchX = o.x();
				searchY = o.y();
				searchSince = t;
				desiredDepth = o.preferredDepth();
			} else if (recentLoss) {
				// Head for where the lost contact should be by now, then ping there.
				double dt = Math.min(t - lostTime, 300);
				double px = lostX + lostVx * dt, py = lostY + lostVy * dt;
				double r = Math.hypot(px, py), lim = nav.boundaryDistance(0, 0) - 800;
				if (r > lim) {
					px *= lim / r;
					py *= lim / r;
				}
				searchX = px;
				searchY = py;
				searchSince = t;
				if (Geo.dist(x, y, px, py) < 900) {
					lostSearched = true;
					if (t - lastPing > 120) {
						wantPing = true;
					}
				}
			} else if (search != null && search.vantageCount() > 0) {
				// Vantage search: go where the most unsearched water is in acoustic line of sight, and
				// look around with a ping on arrival once it has been quiet for a while.
				double silence = t - Math.max(lostTime, 0);
				boolean arrived = !Double.isNaN(searchX) && Geo.dist(x, y, searchX, searchY) < 450;
				if (arrived && silence > tune.vantagePingSilence && t - lastPing > tune.vantagePingGap) {
					wantPing = true;
				}
				if (!arrived && searchVantage >= 0 && t - searchSince > searchLegLimit) {
					search.failed(searchVantage);
				}
				if (Double.isNaN(searchX) || arrived || t - searchSince > searchLegLimit) {
					int v = search.choose(t, x, y, 3.6);
					searchVantage = v;
					if (v >= 0) {
						searchX = search.vantageX(v);
						searchY = search.vantageY(v);
						searchSince = t;
						searchLegLimit = Math.max(600, 2.5 * search.travelDistance(x, y, v) / 3.6);
						searchStatus = "SEARCH " + Math.round(searchX) + "," + Math.round(searchY);
					} else {
						pickSearchPoint(x, y);
					}
				}
			} else if (Double.isNaN(searchX) || Geo.dist(x, y, searchX, searchY) < 400 || t - searchSince > 700) {
				pickSearchPoint(x, y);
			}
			double weave = Math.sin(t / 45.0) * Math.toRadians(25);
			desiredHeading = Geo.norm(nav.headingToward(x, y, searchX, searchY, t) + weave);
			// Long silence: a ping to find a quiet enemy (it may answer, so not too often).
			double silence = t - Math.max(lostTime, 0);
			// Deep water hides us, but ridges and the thermocline then hide a shallow enemy too
			// (even its pings): after a long silence, listen from its depth band instead.
			if (tune.shallowSearchAfter > 0 && silence > tune.shallowSearchAfter) {
				desiredDepth = bandDepth;
			}
			double gap = silence > tune.latePingSilence ? tune.latePingGap : 360;
			if (t > 600 && silence > 480 && t - lastPing > gap) {
				wantPing = true;
			}
		}
		case STALK -> {
			out.setStatus("STALK");
			// While the range is unknown, run beam legs (alternating sides) to build a triangulation
			// baseline; once it is known, close in with the contact off the bow.
			boolean rangeKnown = enemy.sigma < 600;
			double leg = rangeKnown ? 90 : 120;
			sideSign = ((long) ((t - modeSince) / leg)) % 2 == 1 ? -1 : 1;
			// Inside striking range keep the contact well off the bow: if it shoots, a short turn
			// puts its torpedoes astern.
			double offset = Math.toRadians(rangeKnown ? (enemyRange > 4000 ? 25 : tune.stalkOffsetClose) : 75) * sideSign;
			double dest = nav.headingToward(x, y, enemy.x, enemy.y, t);
			desiredHeading = Geo.norm(dest + offset);
			boolean weaponsRunning = threats.ownInWater(t) > 0;
			if (enemyRange < tune.fireMin || (weaponsRunning && enemyRange < 1800)) {
				desiredHeading = Geo.norm(enemyBearing + Math.PI * 0.75 * sideSign); // open the range
			}
			// A noisy enemy is deaf to us: close at engine speed instead of gliding.
			double masked = maskedSpeed(z, enemyRange);
			if (masked > 5.5) {
				glide = false;
				desiredSpeed = masked;
			}
		}
		case ATTACK -> {
			out.setStatus("ATTACK");
			glide = false;
			if (!enemy.valid || self.torpedoesRemaining() == 0) {
				setMode(Mode.STALK);
				break;
			}
			double tI = Geo.interceptTime(enemy.x - x, enemy.y - y, enemy.vx, enemy.vy, 20);
			if (!Double.isFinite(tI)) {
				tI = enemyRange / 20;
			}
			double aimX = enemy.x + enemy.vx * tI, aimY = enemy.y + enemy.vy * tI;
			double aimBearing = Geo.bearing(x, y, aimX, aimY);
			double rel = Math.abs(Geo.diff(aimBearing, heading));
			// Shoot on the run: the tubes are fixed forward but the torpedoes turn, so we fire with the
			// target on our quarter while already heading away. The enemy's answer then starts a long
			// tail chase that runs out of fuel, while the target itself still has to get going.
			boolean urgent = t - enemyPingTime < 15 || enemyRange < 1400;
			boolean shootable;
			if (urgent) {
				shootable = rel < Math.toRadians(160);
				desiredHeading = salvoLeft > 0 ? heading : Geo.norm(aimBearing + attackSide * Math.toRadians(125));
				desiredSpeed = tune.urgentRun ? 15 : 10;
				if (salvoLeft > 0 && tune.urgentRun) {
					// The enemy has just found us and its answer may already be running: turn for
					// the escape at once; the second torpedo turns back on its own.
					desiredHeading = escapeHeading;
				}
			} else {
				shootable = rel > Math.toRadians(tune.shootMinRel) && rel < Math.toRadians(160)
						&& speed > tune.runOutMinSpeed;
				desiredHeading = salvoLeft > 0 ? heading : Geo.norm(aimBearing + attackSide * Math.toRadians(125));
				desiredSpeed = tune.runOutSpeed;
			}
			boolean fresh = enemy.fixAge(t) < 3;
			// A good passive solution is enough: our torpedoes find the target with their own
			// pings, and not pinging ourselves gives the enemy nothing to shoot back at.
			boolean recentRange = !tune.passiveNeedsRecentRange || t - Math.max(enemy.fixTime, enemy.tmaTime) < 90;
			// Close in, the torpedo's own seeker covers a vague solution, and a ping would only draw an
			// instant answer at a range nobody can outrun.
			double sigmaMax = enemyRange < tune.passiveCloseRange ? Math.max(tune.passiveSigmaMax, tune.passiveSigmaClose)
					: tune.passiveSigmaMax;
			boolean passive = tune.passiveFire && enemy.sigma < sigmaMax && recentRange
					&& t - enemy.bearingTime < tune.passiveBearingAge && enemyRange > tune.passiveMinRange;
			boolean solution = fresh || passive;
			if (salvoLeft == 0 && !solution && shootable && t - lastPing > 5.2) {
				wantPing = true; // the fix and the shot follow each other immediately
			}
			if (salvoLeft == 0 && t - modeSince > 90 && !solution) {
				setMode(Mode.STALK); // could not line up a shot
				break;
			}
			double fireMaxHere = urgent ? Math.max(fireMaxNow, tune.urgentFireMax) : Math.min(fireMaxNow, recedingFireMax);
			if (salvoLeft == 0 && fresh && (enemyRange < tune.fireMin || enemyRange > fireMaxHere)) {
				setMode(Mode.STALK);
				break;
			}
			if (solution && shootable && salvoLeft == 0 && t - lastSalvo > salvoCooldown()
					&& enemyRange > tune.fireMin && enemyRange < fireMaxHere) {
				// After the salvo: put the enemy astern and run before its answer arrives.
				double away = Geo.norm(enemyBearing + Math.PI);
				escapeHeading = away;
				startSalvo(self, x, y, enemyRange, away);
			}
			if (fresh) {
				out.publishFiringSolution(new FiringSolution(enemy.x, enemy.y,
						enemy.velocityKnown ? enemy.heading() : Double.NaN, enemy.velocityKnown ? enemy.speed() : -1,
						Geo.clamp(1 - enemy.sigma / 400, 0, 1)));
			}
		}
		case ESCAPE -> {
			out.setStatus("ESCAPE");
			glide = false;
			desiredHeading = escapeHeading;
			desiredSpeed = 15;
			desiredDepth = Math.min(preferredDepth, -260);
		}
		case EVADE -> {
			out.setStatus("EVADE");
			glide = false;
			desiredHeading = evadeHeading;
			desiredSpeed = 15;
			desiredDepth = Math.min(preferredDepth, -260);
			// Snap shot: a real torpedo is coming, so the enemy knows where we are and launching
			// costs nothing in stealth. The tubes point wherever we happen to be heading while
			// the boat keeps turning away; the torpedoes turn back on their own.
			if (tune.evadeShot && salvoLeft == 0 && self.torpedoesRemaining() > 0 && t - lastSalvo > 30
					&& threats.ownInWater(t) == 0 && threats.anyHostileRecently(t, 2.0) && enemy.valid
					&& enemy.sigma < tune.evadeShotSigma && enemyRange > tune.fireMin
					&& enemyRange < tune.evadeShotMaxRange) {
				startSalvo(self, x, y, enemyRange, evadeHeading);
			} else if (tune.evadePing && salvoLeft == 0 && self.torpedoesRemaining() > 0 && t - lastSalvo > 30
					&& threats.ownInWater(t) == 0 && threats.anyHostileRecently(t, 2.0) && enemy.valid
					&& (enemy.sigma > 300 || enemy.fixAge(t) > 30) && enemyRange < tune.evadeShotMaxRange + 1500
					&& t - lastPing > 30) {
				// It knows where we are anyway: a ping costs nothing and turns a vague track into a
				// fix the snap shot can use.
				wantPing = true;
			}
		}
		}

		// Salvo in progress: fire on schedule (the torpedoes steer themselves after the tube).
		if (salvoLeft > 0 && t >= nextShot) {
			fire(out, self, x, y, z, salvoAimX, salvoAimY, salvoLeft);
			salvoLeft--;
			nextShot = t + tune.salvoGap;
			if (salvoLeft == 0 && mode == Mode.ATTACK) {
				setMode(Mode.ESCAPE);
			}
		}

		if (mode != Mode.EVADE && threats.anySuspicious(t) && t - lastPing > 12) {
			wantPing = true;
		}
		if (wantPing && in.activeSonarCooldownTicks() == 0) {
			out.activeSonarPing();
			lastPing = t;
			if (mode == Mode.SEARCH && pingCount < pingX.length) {
				pingX[pingCount] = x;
				pingY[pingCount++] = y;
			}
			if (search != null) {
				search.observe(t, x, y, true);
				lastObserve = t;
			}
		}
		if (search != null && t - lastObserve > 2) {
			search.observe(t, x, y, false);
			lastObserve = t;
		}

		// ---------------- Safety and helm ----------------
		boolean running = mode == Mode.EVADE && tune.evadeCourse;
		if (running && tune.hugEdge) {
			desiredHeading = hugEdge(x, y, desiredHeading);
		} else if (!running || nav.boundaryDistance(x, y) < 1000) {
			desiredHeading = nav.keepInside(x, y, heading, speed, desiredHeading);
		}
		double safeHeading = nav.safeHeading(in.tick(), x, y, z, heading, self.velocity().angular().z(), speed,
				desiredHeading);
		double safeDepth = nav.safeDepth(x, y, desiredDepth);
		if (tune.turnAwayFromThreat) {
			safeHeading = turnAwayFromThreat(x, y, heading, safeHeading, fleeThreat(desiredHeading));
		}
		// Broken terrain: when even the best path is unsafe, slow down to turn tighter and buy
		// time to climb; a fast grounding is lethal.
		// Outrunning a torpedo, every metre counts: brake only for an imminent grounding (the
		// danger horizon also flags marginal clearances the boat sails past).
		boolean fleeing = tune.fleeTerrainRisk && (running || (tune.escapeTerrainRisk && mode == Mode.ESCAPE));
		if (nav.timeToDanger() < (fleeing ? 20 : 45) && desiredSpeed > 7) {
			desiredSpeed = fleeing ? 10 : 7;
			glide = false;
		} else if (!running && nav.deviated() && Math.abs(Geo.diff(safeHeading, desiredHeading)) > Math.toRadians(50)
				&& desiredSpeed > 10) {
			desiredSpeed = 10;
		}
		// A big course change at gliding speed takes minutes (the rudder needs flow), with the
		// contact sliding through the deaf arc astern: power through it.
		if (tune.turnPowerSpeed > 0 && (mode == Mode.STALK || mode == Mode.SEARCH)
				&& Math.abs(Geo.diff(safeHeading, heading)) > Math.toRadians(tune.turnPowerAngle)) {
			glide = false;
			desiredSpeed = Math.max(desiredSpeed, tune.turnPowerSpeed);
		}
		if (glide) {
			helm.glide(tune.glideLow, tune.glideHigh);
		}
		helm.yawAware(tune.yawAwareTurns == 2 || (tune.yawAwareTurns == 1
				&& (mode == Mode.EVADE || mode == Mode.ESCAPE || mode == Mode.ATTACK)));
		helm.steer(in, safeHeading, safeDepth, desiredSpeed, glide);
		helm.apply(out);
		backOffIfAground(out, x, y, z, speed, desiredSpeed);
		diagDesiredHeading = desiredHeading;
		diagSafeHeading = safeHeading;
		diagSafeDepth = safeDepth;
		diagDesiredSpeed = desiredSpeed;

		if (enemy.valid) {
			double alive = Geo.clamp(1 - (t - enemy.updateTime) / 240, 0.05, 1);
			out.publishContactEstimate(new ContactEstimate(enemy.x, enemy.y,
					Geo.clamp(1 - enemy.sigma / 3000, 0, 1) * alive, alive, enemy.sigma,
					enemy.velocityKnown ? enemy.heading() : Double.NaN, enemy.velocityKnown ? enemy.speed() : -1,
					"enemy"));
			out.publishStrategicWaypoint(new Waypoint(enemy.x, enemy.y, enemy.z, true), Purpose.INTERCEPT);
		}
	}


	/**
	 * A boat pressed against the bottom, or sitting on a shoal at the surface, makes no headway
	 * and cannot turn. Go astern for a while so the navigator gets room to pick a way out.
	 */
	private void backOffIfAground(SubmarineOutput out, double x, double y, double z, double speed, double desiredSpeed) {
		double floor = nav.floorAt(x, y);
		boolean touching = z - floor < 12 || (z > -8 && floor > -40);
		if (touching && speed < 0.8 && desiredSpeed >= 2) {
			if (Double.isNaN(stuckSince)) {
				stuckSince = t;
			}
		} else {
			stuckSince = Double.NaN;
		}
		if (!Double.isNaN(stuckSince) && t - stuckSince > 6 && t - lastBackOff > 60) {
			lastBackOff = t;
			backOffUntil = t + 25;
		}
		if (t < backOffUntil) {
			out.setEngineClutch(true);
			out.setThrottle(-1);
			out.setRudder(0);
			out.setSternPlanes(0);
			out.setStatus("BACK OFF");
		}
	}

	/** Bearing of the threat we are running from, or NaN when not running. */
	private double fleeThreat(double desiredHeading) {
		if (mode == Mode.EVADE) {
			return Double.isNaN(evadeThreat) ? threats.hostileBearing : evadeThreat;
		}
		if (mode == Mode.ESCAPE || (mode == Mode.ATTACK && desiredHeading == escapeHeading)) {
			return Geo.norm(escapeHeading + Math.PI);
		}
		return Double.NaN;
	}

	/**
	 * Turning about to run: the shorter way round can swing the bow across the threat's bearing, so
	 * the boat first closes on it at full speed. When the other way is not much longer, take it and
	 * keep the threat on the quarter that is already turning away.
	 */
	private double turnAwayFromThreat(double x, double y, double heading, double command, double threat) {
		if (Double.isNaN(threat)) {
			return command;
		}
		double err = Geo.diff(command, heading);
		double rel = Geo.diff(threat, heading);
		boolean sweeps = Math.signum(rel) == Math.signum(err) && Math.abs(rel) < Math.abs(err);
		if (!sweeps || Math.abs(err) < Math.toRadians(135)) {
			return command;
		}
		double dir = -Math.signum(err);
		// The long way round must have water to turn in.
		for (int k = 1; k <= 3; k++) {
			if (nav.runLength(x, y, Geo.norm(heading + dir * Math.toRadians(45 * k)), 1200, 600, -70) < 900) {
				return command;
			}
		}
		return Geo.norm(heading + dir * Math.toRadians(150));
	}

	/**
	 * Course to outrun a torpedo coming from {@code threat}. Running straight away makes the chase
	 * longest (a 23 m/s weapon gains only 8 m/s on us); every degree off that costs time, slowly at
	 * first (30 degrees off loses 9%) and fast beyond 60 degrees. But a run that soon meets the
	 * boundary or a shoal forces a turn across the threat, so candidates within 70 degrees of
	 * straight away are scored by chase time, room to run, and the turn needed to get onto them.
	 */
	private double evadeCourse(double x, double y, double heading, double threat) {
		double away = Geo.norm(threat + Math.PI);
		double best = away, bestScore = Double.NEGATIVE_INFINITY;
		final double v = 15, u = 23;
		double t0 = 1 / (u - v);
		boolean keep = mode == Mode.EVADE && t - evadeChosen < 30;
		for (int k = -7; k <= 7; k++) {
			double off = Math.toRadians(10 * k);
			double h = Geo.norm(away + off);
			double c = Math.cos(off);
			double chase = (v * c + Math.sqrt(v * v * c * c + u * u - v * v)) / (u * u - v * v) / t0;
			double run = nav.runLength(x, y, h, 3500, 600, -70);
			double turn = Math.abs(Geo.diff(h, heading));
			if (tune.yawAwareCourse) {
				// Turn cost as the angle a full-rate turn covers in the time it really takes (either way).
				double e = Geo.diff(h, heading), eLong = e - Math.copySign(2 * Math.PI, e);
				double tShort = Helm.timeToTurn(e, yawRateNow, wMaxNow);
				turn = (tune.yawAwareTurns > 0 ? Math.min(tShort, Helm.timeToTurn(eLong, yawRateNow, wMaxNow)) : tShort)
						* wMaxNow;
			}
			double score = chase * Math.min(1, run / 3000) - 0.12 * turn;
			// Stick with the course already chosen: flip-flopping between two similar courses on
			// either side leaves the rudder swinging while the torpedo closes.
			if (keep && Math.abs(Geo.diff(h, evadeHeading)) < Math.toRadians(25)) {
				score += 0.2;
			}
			if (score > bestScore) {
				bestScore = score;
				best = h;
			}
		}
		return best;
	}

	/**
	 * Evading near the edge of the area: run on toward it, then along it. Turning inward early (as
	 * the ordinary margin of almost 2 km does at full speed) swings the boat across the torpedo's
	 * path; following the edge keeps it astern far longer. Inside 900 m of the edge an outward
	 * course is bent onto the edge's tangent nearest to it, leaning inward the closer we get.
	 */
	private double hugEdge(double x, double y, double desired) {
		double bd = nav.boundaryDistance(x, y);
		if (bd > 900) {
			return desired;
		}
		// Inward normal from the gradient of the distance to the boundary (any convex area).
		double gx = nav.boundaryDistance(x + 10, y) - nav.boundaryDistance(x - 10, y);
		double gy = nav.boundaryDistance(x, y + 10) - nav.boundaryDistance(x, y - 10);
		if (gx == 0 && gy == 0) {
			return desired;
		}
		double inward = Math.atan2(gx, gy);
		if (Math.abs(Geo.diff(desired, inward)) <= Math.PI / 2) {
			return desired; // already heading inward or along the edge
		}
		double t1 = Geo.norm(inward + Math.PI / 2), t2 = Geo.norm(inward - Math.PI / 2);
		boolean first = Math.abs(Geo.diff(desired, t1)) < Math.abs(Geo.diff(desired, t2));
		double lean = Math.toRadians(45) * Geo.clamp((900 - bd) / 600, 0, 1);
		return first ? Geo.norm(t1 - lean) : Geo.norm(t2 + lean);
	}

	/** Schedules a salvo at the lead-corrected enemy position; {@code egress} is our promised escape. */
	private void startSalvo(SubmarineState self, double x, double y, double enemyRange, double egress) {
		double tI = Geo.interceptTime(enemy.x - x, enemy.y - y, enemy.vx, enemy.vy, 20);
		if (!Double.isFinite(tI)) {
			tI = enemyRange / 20;
		}
		salvoAimX = enemy.x + enemy.vx * tI;
		salvoAimY = enemy.y + enemy.vy * tI;
		salvoLeft = Math.min(salvoSize(), self.torpedoesRemaining());
		salvoTotal = salvoLeft;
		nextShot = t;
		lastSalvo = t;
		egressHeading = egress;
		diagShot = mode + " estR=" + Math.round(enemyRange) + " sig=" + Math.round(enemy.sigma) + " fixAge="
				+ Math.round(t - enemy.fixTime) + " brgAge=" + Math.round(t - enemy.bearingTime) + " tmaAge="
				+ Math.round(t - enemy.tmaTime) + " chi2=" + Math.round(enemy.tma.chi2 * 100) / 100.0 + " tmaR="
				+ Math.round(Geo.dist(x, y, enemy.tma.x, enemy.tma.y)) + " tsr=" + Math.round(enemy.tma.sigmaRange)
				+ " n=" + enemy.tma.samples();
	}

	private double salvoCooldown() {
		return tune.salvoCooldown;
	}

	private int salvoSize() {
		return tune.salvoSize;
	}

	/**
	 * Fastest engine speed at which the enemy should not hear us, judged from how loud it is (its
	 * own noise masks ours). Returns 0 when we cannot hear it. Errs on the cautious side: the
	 * nearer edge of the range estimate and a margin for the uncertain passive level.
	 */
	private double maskedSpeed(double z, double enemyRange) {
		if (!enemy.valid || t - enemyRlTime > 8 || !Double.isFinite(enemyRl)) {
			return 0;
		}
		double r = Math.max(250, enemyRange - enemy.sigma);
		double tl = 10 * Math.log10(r);
		double enemySl = enemyRl + tl;
		double enemyNl = Math.max(55, enemySl - 35);
		double allowed = tl + enemyNl + 5 - 9;
		double v = (allowed - 90) / 2;
		double cavitation = 5 + 0.02 * (-z);
		return Geo.clamp(Math.min(v, cavitation), 0, 10);
	}

	/**
	 * Picks which way to put the target on our quarter for a shot on the run: the side needing the
	 * smaller turn, unless that heading runs us toward the edge of the battle area.
	 */
	private double chooseRunOutSide(double x, double y, double heading, double enemyBearing) {
		double best = 1, bestScore = Double.MAX_VALUE;
		for (int s = -1; s <= 1; s += 2) {
			double h = Geo.norm(enemyBearing + s * Math.toRadians(125));
			double turn = Math.abs(Geo.diff(h, heading));
			double px = x + Math.sin(h) * 2500, py = y + Math.cos(h) * 2500;
			double room = nav.boundaryDistance(px, py);
			double score = turn * 600 + (room < 1500 ? (1500 - room) : 0);
			if (score < bestScore) {
				bestScore = score;
				best = s;
			}
		}
		return best;
	}

	private void setMode(Mode m) {
		if (m != mode) {
			mode = m;
			modeSince = t;
		}
	}

	/** Chooses the next search point: deep water, toward the middle of the map, not too close. */
	private void pickSearchPoint(double x, double y) {
		double bestScore = Double.MAX_VALUE;
		double bx = 0, by = 0;
		// After a long fruitless search, spread out: the pings so far have shown that the enemy
		// is not in sight of where they went out (islands and ridges hide much of the map).
		boolean spread = tune.spreadSearchAfter > 0 && t - Math.max(lostTime, 0) > tune.spreadSearchAfter;
		for (int ring = 0; ring < (spread ? 4 : 3); ring++) {
			double radius = 1200 + ring * 1300;
			for (int k = 0; k < 16; k++) {
				double a = k * Math.PI / 8 + ring * 0.2;
				double px = Math.sin(a) * radius, py = Math.cos(a) * radius;
				double d = Geo.dist(x, y, px, py);
				if (d < 900 || radius > nav.boundaryDistance(0, 0) - 1500) {
					continue;
				}
				double floor = nav.maxFloorAt(px, py);
				if (floor > -160) {
					continue;
				}
				double score = d + radius * 0.6 + (floor > -300 ? 400 : 0);
				if (spread) {
					score = d * 0.5 + (floor > -300 ? 400 : 0);
					for (int i = 0; i < pingCount; i++) {
						score += Math.max(0, 2500 - Geo.dist(px, py, pingX[i], pingY[i])) * 1.5;
					}
				}
				if (score < bestScore) {
					bestScore = score;
					bx = px;
					by = py;
				}
			}
		}
		searchX = bestScore == Double.MAX_VALUE ? 0 : bx;
		searchY = bestScore == Double.MAX_VALUE ? 0 : by;
		searchSince = t;
	}

	private void fire(
		SubmarineOutput out, SubmarineState self, double x, double y, double z, double aimX, double aimY,
		int remainingInSalvo) {
		Mission m = new Mission();
		double age = Math.max(0, t - enemy.fixTime);
		m.tx = enemy.x;
		m.ty = enemy.y;
		m.tz = enemy.z;
		m.tvx = enemy.velocityKnown ? enemy.vx : 0;
		m.tvy = enemy.velocityKnown ? enemy.vy : 0;
		// A contact that seems to move just like us is the classic degenerate bearings-only
		// solution (or something trailing us). A target point riding along with our own track
		// would lead the torpedo straight to us: aim at where it is instead.
		var ownVel = self.velocity().linear();
		if (tune.phantomGuards && Math.hypot(m.tvx - ownVel.x(), m.tvy - ownVel.y()) < 3
				&& Math.hypot(m.tvx, m.tvy) > 4) {
			m.tvx = 0;
			m.tvy = 0;
		}
		m.tu = Math.max(80, enemy.sigma + age * 4);
		m.ox = x;
		m.oy = y;
		m.oz = z;
		m.oh = egressHeading;
		m.os = ESCAPE_PROMISE_SPEED;
		m.oRadius = 500;
		m.oGrowth = 4.0;
		m.holdoff = tune.torpedoHoldoff;
		int shot = salvoTotal - remainingInSalvo; // 0 for the first torpedo of the salvo
		m.spread = shot == 0 ? 0 : (shot % 2 == 1 ? 150 : -150);
		double bearing = Geo.bearing(x, y, aimX, aimY);
		out.launchTorpedo(new TorpedoLaunchCommand(bearing, 0, 5.0, m.encode()));
		threats.addOwn(t, x, y, self.pose().heading(), bearing, Math.max(self.surgeSpeed(), 0) + 2,
				tune.ownYawModel ? self.velocity().angular().z() : Double.NaN);
	}

	private void processSonar(SubmarineInput in, double x, double y, double z) {
		// Explosions: a hit by one of our torpedoes pins the enemy down.
		for (ExplosionEvent e : in.explosionEvents()) {
			if (e.ownTorpedo() && e.submarineHit() && e.rangeMetres() > 80) {
				double ex = x + Math.sin(e.bearing()) * e.rangeMetres();
				double ey = y + Math.cos(e.bearing()) * e.rangeMetres();
				enemy.fix(t, ex, ey, Double.NaN, 40, -1);
				diagFixSource = "explosion r=" + Math.round(e.rangeMetres());
			}
		}
		// Active returns: precise fixes for the submarine, positions for torpedoes. A spent torpedo
		// coasting below torpedo speed echoes like a submarine, so a candidate must agree with the
		// predicted track or with the enemy's latest passive bearing.
		var active = in.activeSonarReturns();
		if (!active.isEmpty()) {
			SonarContact best = null;
			double bestScore = Double.MAX_VALUE;
			double bx = 0, by = 0;
			boolean recentBearing = enemy.valid && t - enemy.bearingTime < 20;
			for (SonarContact c : active) {
				double dz = Double.isFinite(c.estimatedDepth()) ? c.estimatedDepth() - z : 0;
				double h = Math.sqrt(Math.max(0, c.range() * c.range() - dz * dz));
				double cx = x + Math.sin(c.bearing()) * h;
				double cy = y + Math.cos(c.bearing()) * h;
				if (isTorpedo(c)) {
					threats.activeTorpedo(t, x, y, cx, cy, c.bearing());
					continue;
				}
				double score = 0;
				boolean supported = false;
				if (enemy.valid) {
					double gate = Math.max(400, 2.5 * enemy.sigma);
					double d = Geo.dist(cx, cy, enemy.x, enemy.y);
					score += d / gate;
					supported = d < gate;
				}
				if (recentBearing) {
					double off = Math.abs(Geo.diff(c.bearing(), enemy.lastBearing));
					score += off / Math.toRadians(6);
					supported |= off < Math.toRadians(6);
				}
				if (enemy.valid && !supported) {
					continue; // inconsistent with everything we know: probably a spent torpedo
				}
				if (!enemy.valid) {
					score = -c.signalExcess();
				}
				if (score < bestScore) {
					bestScore = score;
					best = c;
					bx = cx;
					by = cy;
				}
			}
			if (best != null) {
				enemy.fix(t, bx, by, best.estimatedDepth(), best.range() * 0.03 + 10, best.estimatedSpeed());
				diagFixSource = "active r=" + Math.round(best.range()) + " se=" + Math.round(best.signalExcess()) + " cls="
						+ best.classification() + " spd=" + Math.round(best.estimatedSpeed()) + " n=" + active.size();
			}
		}
		if (diagSonar) {
			StringBuilder sb = new StringBuilder();
			for (SonarContact c : in.sonarContacts()) {
				sb.append(" {").append(Math.round(Math.toDegrees(c.bearing()) + 360) % 360).append(" se=")
						.append(Math.round(c.signalExcess())).append(" v=").append(Math.round(c.estimatedSpeed())).append(' ')
						.append(c.classification().name().charAt(0)).append('}');
			}
			diagContacts = sb.toString();
		}
		// Passive contacts
		List<SonarContact> torps = new ArrayList<>(4);
		for (SonarContact c : in.sonarContacts()) {
			if (isTorpedoPassive(c, x, y)) {
				torps.add(c);
			}
		}
		SonarContact sub = null;
		double bestOff = Double.MAX_VALUE;
		for (SonarContact c : in.sonarContacts()) {
			boolean mayBeSpent = !tune.spentOnlyUnknown || c.classification() == SonarContact.Classification.UNKNOWN;
			if (isTorpedoPassive(c, x, y) || (tune.phantomGuards && mayBeSpent && threats.spentTorpedo(t, c, torps))) {
				continue;
			}
			double off = enemy.valid ? Math.abs(Geo.diff(c.bearing(), Geo.bearing(x, y, enemy.x, enemy.y)))
					: -c.signalExcess();
			if (off < bestOff) {
				bestOff = off;
				sub = c;
			}
		}
		if (sub != null && sub.signalExcess() > 85) {
			// Only an active ping is this loud: the enemy now knows where we are.
			freshEnemyPing = tune.pingRespondGap > 0 ? t - lastPingResponse > tune.pingRespondGap
					: t - enemyPingTime > 90;
			enemyPingTime = t;
			enemyPingBearing = sub.bearing();
		}
		// A torpedo launch makes a 1.5 second transient. Heard out of silence it is a short blip;
		// heard over a contact we already hold it is a sudden jump in level. Either way a weapon is
		// probably on its way, seconds before the torpedo itself is loud enough to classify.
		// A launch transient lasts 1.5 s: a single loud tick is a ping, anything much longer is a
		// sprint. Out of silence it is a short blip; over a contact we already hear it is a short
		// jump in level.
		boolean heard = sub != null && sub.signalExcess() <= 85;
		boolean loudNow = false;
		if (heard) {
			boolean jump = Double.isFinite(lastEnemySe) && sub.signalExcess() > lastEnemySe + 12;
			if (Double.isNaN(blipStart) && (t - lastSubHeard > 4 || jump)) {
				blipStart = t;
				blipFromSilence = t - lastSubHeard > 4;
				blipBearing = sub.bearing();
				blipMaxSe = sub.signalExcess();
			}
			if (!Double.isNaN(blipStart) && (blipFromSilence || jump)) {
				blipLast = t;
				blipMaxSe = Math.max(blipMaxSe, sub.signalExcess());
				loudNow = true;
			}
			lastSubHeard = t;
		}
		if (!Double.isNaN(blipStart) && blipLast - blipStart > 2.4) {
			blipStart = Double.NaN; // too long for a launch: a sprint or a new steady contact
			loudNow = false;
		}
		if (!Double.isNaN(blipStart) && t - blipLast > 0.3) {
			double duration = blipLast - blipStart;
			if (duration >= 1.0 && duration <= 2.4 && blipMaxSe >= 8.5) {
				launchAlert(blipBearing);
			}
			blipStart = Double.NaN;
		}
		if (sub != null) {
			// The baseline level is frozen while a candidate transient (or a ping) is being heard.
			if (!loudNow && sub.signalExcess() <= 85) {
				lastEnemySe = Double.isFinite(lastEnemySe) ? lastEnemySe * 0.9 + sub.signalExcess() * 0.1
						: sub.signalExcess();
			}
			if (sub.signalExcess() < 85) {
				boolean baffled = Math.abs(Geo.diff(sub.bearing(), in.self().pose().heading())) > Math.toRadians(130);
				double rl = sub.signalExcess() + ownNoiseLevel(in) + (baffled ? 20 : 0);
				enemyRl = t - enemyRlTime < 5 && Double.isFinite(enemyRl) ? enemyRl * 0.9 + rl * 0.1 : rl;
				enemyRlTime = t;
			}
			enemy.bearing(t, x, y, sub);
		}
		threats.update(t, x, y, in.self().pose().heading(), ownNoiseLevel(in), torps);
	}

	private void launchAlert(double bearing) {
		threats.alert(t, bearing);
		launchAlertTime = t;
		launchAlertBearing = bearing;
	}

	/** Our own estimated noise level (dB) outside the baffles: the engine's self-noise model. */
	private double ownNoiseLevel(SubmarineInput in) {
		double v = Math.abs(in.self().surgeSpeed());
		double sl = 90 + 2 * v;
		if (!helm.clutch() && helm.throttle() == 0 && t - helm.quietSince() > 4.5) {
			sl -= 15;
		}
		double cav = 5 + 0.02 * (-in.self().pose().position().z());
		if (v > cav) {
			sl += 15 * Math.min((v - cav) / cav, 1);
		}
		sl += (1 - Math.clamp(in.self().hp() / 1000.0, 0, 1)) * 10;
		return Math.max(55, sl - 35);
	}

	private boolean isTorpedo(SonarContact c) {
		return isTorpedo(c, 17.5, tune.trustClassification);
	}

	/**
	 * Passive torpedo test. A distant boat sprinting (and cavitating) is as loud as a torpedo, and
	 * too faint to classify its speed estimate often reads 16-22 m/s: an unclassified fast contact
	 * right on the bearing of an enemy known to be far off is that enemy.
	 */
	private boolean isTorpedoPassive(SonarContact c, double x, double y) {
		if (!isTorpedo(c)) {
			return false;
		}
		if (tune.enemyBearingGuard && c.classification() != SonarContact.Classification.TORPEDO && enemy.valid
				&& enemy.sigma < 1500) {
			double r = Geo.dist(x, y, enemy.x, enemy.y);
			if (r > 3500 && Math.abs(Geo.diff(c.bearing(), Geo.bearing(x, y, enemy.x, enemy.y))) < Math.toRadians(8)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * True for a torpedo contact: classified as one, or faster than {@code speedThreshold}. Since
	 * engine 0.1.4 the sonar classifies by blade-rate tonal (passive) and echo extent (active), which
	 * is reliable whenever it classifies at all; with {@code trustClassification} the noisy speed
	 * estimate (up to 50% error on faint contacts) only decides for contacts too faint to classify.
	 */
	static boolean isTorpedo(SonarContact c, double speedThreshold, boolean trustClassification) {
		var cls = c.classification();
		if (cls == SonarContact.Classification.TORPEDO) {
			return true;
		}
		if (trustClassification && cls != SonarContact.Classification.UNKNOWN) {
			return false;
		}
		return c.estimatedSpeed() > speedThreshold;
	}
}
