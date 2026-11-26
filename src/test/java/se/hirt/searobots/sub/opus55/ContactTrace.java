package se.hirt.searobots.sub.opus55;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.List;
import java.util.Locale;

import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.SubmarineInput;
import se.hirt.searobots.api.SubmarineOutput;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.engine.ControllerLoader;
import se.hirt.searobots.engine.SimulationListener;
import se.hirt.searobots.engine.SimulationLoop;
import se.hirt.searobots.engine.SubmarineSnapshot;
import se.hirt.searobots.engine.TorpedoSnapshot;
import se.hirt.searobots.engine.WorldGenerator;

/** Development tool: prints Opus's raw passive contacts every second in a time window. Args: seedHex opp swap from to. */
public final class ContactTrace {
	public static void main(String[] args) {
		PrintStream out = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		long seed = Long.parseUnsignedLong(args[0], 16);
		var opp = ControllerLoader.resolve(args[1]);
		boolean swap = Boolean.parseBoolean(args[2]);
		double from = Double.parseDouble(args[3]), to = Double.parseDouble(args[4]);
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks((int) (to * 50) + 10);
		var world = new WorldGenerator().generate(config);
		var inner = new Opus55Submarine();
		SubmarineController mine = new SubmarineController() {
			@Override
			public String name() {
				return inner.name();
			}

			@Override
			public void onMatchStart(se.hirt.searobots.api.MatchContext c) {
				inner.onMatchStart(c);
			}

			@Override
			public se.hirt.searobots.api.TorpedoController createTorpedoController() {
				return inner.createTorpedoController();
			}

			@Override
			public void onTick(SubmarineInput in, SubmarineOutput o) {
				double t = in.tick() / 50.0;
				if (t >= from && t <= to && in.tick() % 25 == 0) {
					StringBuilder sb = new StringBuilder(String.format(Locale.ROOT, "t=%6.1f hdg=%3.0f v=%4.1f mode=%s |", t,
							Math.toDegrees(in.self().pose().heading()), in.self().surgeSpeed(), inner.mode()));
					for (SonarContact c : in.sonarContacts()) {
						sb.append(String.format(Locale.ROOT, " [b=%3.0f se=%5.1f spd=%4.1f %s r=%.0f]", Math.toDegrees(c.bearing()),
								c.signalExcess(), c.estimatedSpeed(), c.classification().name().substring(0, 3), c.range()));
					}
					out.println(sb);
				}
				inner.onTick(in, o);
			}
		};
		int me = swap ? 1 : 0;
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		List<SubmarineController> subs = swap ? List.of(opp.factory().get(), mine) : List.of(mine, opp.factory().get());
		sim.run(world, subs, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> s, List<TorpedoSnapshot> torps) {
			}

			@Override
			public void onMatchEnd() {
			}
		});
	}
}
