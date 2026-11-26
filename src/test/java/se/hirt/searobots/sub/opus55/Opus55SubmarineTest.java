package se.hirt.searobots.sub.opus55;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;

import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.engine.SimulationListener;
import se.hirt.searobots.engine.SimulationListeners;
import se.hirt.searobots.engine.SimulationLoop;
import se.hirt.searobots.engine.SimulationLoop.ControllerLimits;
import se.hirt.searobots.engine.SubmarineSnapshot;
import se.hirt.searobots.engine.TorpedoSnapshot;
import se.hirt.searobots.engine.WorldGenerator;
import se.hirt.searobots.engine.replay.ReplayWriter;
import se.hirt.searobots.engine.ships.DefaultAttackSub;

/**
 * Local checks for the Opus 5.5 submarine: league-style compilation, safe solo navigation and a
 * recorded practice match.
 */
class Opus55SubmarineTest {

	/**
	 * src/main/java must compile with bare javac (--release 25 -proc:none) against searobots-api
	 * alone, exactly like the league builds submissions.
	 */
	@Test
	void compilesStandaloneWithOnlySeaRobotsApi() throws Exception {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull(compiler, "Tests must run on a JDK (not a JRE)");

		Path apiLocation = Path
				.of(SubmarineController.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		Path sourceRoot = Path.of("src", "main", "java");
		List<String> sources;
		try (var stream = Files.walk(sourceRoot)) {
			sources = stream.filter(p -> p.toString().endsWith(".java")).map(Path::toString).toList();
		}
		assertFalse(sources.isEmpty(), "Expected Java sources under src/main/java");

		Path outDir = Files.createTempDirectory("opus55-javac-check");
		var args = new ArrayList<String>();
		args.add("--release");
		args.add("25");
		args.add("-proc:none");
		args.add("-cp");
		args.add(apiLocation.toString());
		args.add("-d");
		args.add(outDir.toString());
		args.addAll(sources);

		var err = new ByteArrayOutputStream();
		int exitCode = compiler.run(null, null, err, args.toArray(String[]::new));
		assertEquals(0, exitCode,
				"Standalone javac against searobots-api only failed:\n" + err.toString(StandardCharsets.UTF_8));
	}

	/** Twenty minutes alone on several maps: no damage, no forfeit, no guardrail trips. */
	@Test
	void navigatesSafelyAlone() {
		for (long seed : new long[] {0x2cL, 0x13L, 0x5eedL}) {
			var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(20 * 60 * 50);
			var world = new WorldGenerator().generate(config);
			var sim = new SimulationLoop();
			sim.setSpeedMultiplier(1e9);
			sim.setControllerLimits(ControllerLimits.leagueDefaults());
			var survived = new AtomicBoolean(true);
			var finalHp = new AtomicInteger();
			sim.run(world, List.of(new Opus55Submarine()), List.of(VehicleConfig.submarine()),
					new SimulationListener() {
						@Override
						public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
							var self = subs.getFirst();
							finalHp.set(self.hp());
							if (self.hp() <= 0 || self.forfeited()) {
								survived.set(false);
								sim.stop();
							}
						}

						@Override
						public void onMatchEnd() {
						}
					});
			assertEquals("", sim.forfeitReason(0), "Seed " + seed + ": controller tripped a league guardrail");
			assertTrue(survived.get(), "Seed " + seed + ": should survive solo navigation");
			assertEquals(1000, finalHp.get(), "Seed " + seed + ": should not take terrain damage");
		}
	}

	/** A recorded practice match against the reference submarine (target/replays). */
	@Test
	void recordsPracticeMatch() throws Exception {
		long seed = 0x13L;
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(20 * 60 * 50);
		var world = new WorldGenerator().generate(config);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		sim.setControllerLimits(ControllerLimits.leagueDefaults());
		sim.setTicksAfterDecision(10 * 50);
		Path replay = Path.of("target", "replays", "opus55-vs-default.srl");
		var frames = new AtomicInteger();
		var counter = new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
				frames.incrementAndGet();
			}

			@Override
			public void onMatchEnd() {
			}
		};
		try (var writer = new ReplayWriter(config, world.spawnPoints(), replay)) {
			sim.run(world, List.of(new Opus55Submarine(), new DefaultAttackSub()),
					List.of(VehicleConfig.submarine(), VehicleConfig.submarine()),
					SimulationListeners.composite(counter, writer));
		}
		assertEquals("", sim.forfeitReason(0), "Opus 5.5 must not violate league guardrails");
		assertTrue(frames.get() > 100, "Expected the simulation to run");
		assertTrue(Files.isRegularFile(replay) && Files.size(replay) > 0, "Expected replay at " + replay);
	}
}
