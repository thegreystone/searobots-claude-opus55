package se.hirt.searobots.sub.opus55;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Launch orders and the torpedo's own-ship identification rules. */
class MissionTest {

	private static Mission sample() {
		Mission m = new Mission();
		m.tx = 2000;
		m.ty = 0;
		m.tz = -150;
		m.tvx = 0;
		m.tvy = 3;
		m.tu = 200;
		m.ox = 0;
		m.oy = 0;
		m.oz = -200;
		m.oh = Math.PI; // owner escapes south
		m.os = 11;
		m.oRadius = 500;
		m.oGrowth = 4;
		return m;
	}

	@Test
	void roundTripsThroughMissionData() {
		Mission m = sample();
		Mission d = Mission.decode(m.encode());
		assertTrue(d.valid);
		assertEquals(m.tx, d.tx, 0.1);
		assertEquals(m.tvy, d.tvy, 0.01);
		assertEquals(m.oh, d.oh, 1e-4);
		assertEquals(m.os, d.os, 0.01);
		assertEquals(m.oRadius, d.oRadius, 0.5);
	}

	@Test
	void garbageIsNotValid() {
		assertFalse(Mission.decode("tx=abc;ty=1").valid);
		assertFalse(Mission.decode(null).valid);
		assertFalse(Mission.decode("").valid);
	}

	@Test
	void ownerIsNeverAccepted() {
		Mission m = sample();
		for (double t = 0; t <= 240; t += 10) {
			double ownerX = m.ownerX(t), ownerY = m.ownerY(t);
			double predX = m.tx + m.tvx * t, predY = m.ty + m.tvy * t;
			assertFalse(m.acceptable(ownerX, ownerY, predX, predY, t), "owner accepted at t=" + t);
			assertFalse(m.acceptable(m.ox, m.oy, predX, predY, Math.min(t, 50)), "launch point accepted at t=" + t);
		}
	}

	@Test
	void targetIsAccepted() {
		Mission m = sample();
		for (double t = 5; t <= 240; t += 10) {
			double predX = m.tx + m.tvx * t, predY = m.ty + m.tvy * t;
			assertTrue(m.acceptable(predX + 50, predY - 30, predX, predY, t), "target rejected at t=" + t);
		}
	}

	@Test
	void contactsMidwayAreRejected() {
		// Halfway between the owner and the target is ambiguous: never home on it.
		Mission m = sample();
		assertFalse(m.acceptable(1000, 0, 2000, 0, 10));
	}
}
