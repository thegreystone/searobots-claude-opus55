package se.hirt.searobots.sub.opus55;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.SonarContact.Classification;

/** The sonar classifies by speed: a torpedo out of fuel coasts on as a "submarine". */
class ThreatBoardTest {

	private static SonarContact contact(double bearingDeg, double speed, Classification c) {
		return new SonarContact(Math.toRadians(bearingDeg), 30, 0, false, speed, Math.toRadians(1), 0, Double.NaN,
				0, Double.NaN, Double.NaN, c);
	}

	/** A torpedo heard for a minute on a slowly drifting bearing; returns the time of its last report. */
	private static double runTorpedo(ThreatBoard board) {
		double t = 0;
		for (int i = 0; i < 3000; i++) {
			t = i * 0.02;
			board.update(t, 0, 60, List.of(contact(40 + t * 0.03, 22, Classification.TORPEDO)));
		}
		return t;
	}

	@Test
	void coastingTorpedoIsNotTakenForTheEnemy() {
		ThreatBoard board = new ThreatBoard();
		double t = runTorpedo(board) + 0.02;
		// Out of fuel: no torpedo contact any more, a decelerating "submarine" where it was.
		assertTrue(board.spentTorpedo(t, contact(41.8, 15, Classification.SUBMARINE), List.of()));
		board.update(t, 0, 60, List.of());
		// Followed by continuity as it slows and drifts on, after the torpedo track itself is gone.
		for (int i = 1; i < 4000; i++) {
			double tt = t + i * 0.02;
			var c = contact(41.8 + i * 0.002, Math.max(1.5, 15 - i * 0.01), Classification.SUBMARINE);
			assertTrue(board.spentTorpedo(tt, c, List.of()), "lost at " + tt);
			board.update(tt, 0, 60, List.of());
		}
		// ...but never longer than a coasting torpedo can last.
		double late = t + 101;
		board.update(late, 0, 60, List.of());
		assertFalse(board.spentTorpedo(late + 0.02, contact(42.6, 1.5, Classification.SUBMARINE), List.of()));
	}

	@Test
	void slowBoatWhereATorpedoWasIsKept() {
		ThreatBoard board = new ThreatBoard();
		double t = runTorpedo(board) + 0.02;
		// A gliding boat far slower than any torpedo that just ran out of fuel.
		assertFalse(board.spentTorpedo(t, contact(41.8, 3, Classification.SUBMARINE), List.of()));
	}

	@Test
	void submarineNextToARunningTorpedoIsKept() {
		ThreatBoard board = new ThreatBoard();
		double t = runTorpedo(board) + 0.02;
		// The launching boat on the same bearing as its weapon, which is still running.
		var torpedo = contact(41.8, 22, Classification.TORPEDO);
		assertFalse(board.spentTorpedo(t, contact(41.9, 12, Classification.SUBMARINE), List.of(torpedo)));
	}

	@Test
	void unrelatedSubmarineIsKept() {
		ThreatBoard board = new ThreatBoard();
		double t = runTorpedo(board) + 0.02;
		assertFalse(board.spentTorpedo(t, contact(120, 12, Classification.SUBMARINE), List.of()));
	}
}
