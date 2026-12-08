/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.commons.PowsyblException;
import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.transformer.TransformerSaturation;
import com.powsybl.simuemt.extensions.transformer.TransformerSaturationCurve;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * Upstream's two-bus bench ({@code ExampleNetworks#createTwoBusNetworkWithInfiniteBusGenerator}: an infinite bus of 20 GVA, X/R 10,
 * on B1, a 4 + j40 ohm line to B2 and its 100 MW, 20 Mvar load) as an EMTP netlist, at 50 Hz and 20 us: the circuit upstream's ATP
 * deck of it has, value for value (its deck generated 2026-11-13); and - tagged {@code emtp} - run, every bus on the load flow, in
 * EMTP's own steady-state solution and in its first period as in its last.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
class EmtpNetlistWriterTest {

    private static final EmtpSimulationSettings SETTINGS = new EmtpSimulationSettings(20.0e-6, 0.2, 50.0);
    private static final double FREQUENCY = 50.0;
    private static final double SQRT_TWO_THIRDS = Math.sqrt(2.0 / 3.0);

    @Test
    void writesTheCircuitAtpsDeckHas(@TempDir Path tempDir) throws IOException {
        Path netlist = EmtpNetlistWriter.write(twoBus(), tempDir, SETTINGS);

        assertThat(netlist.getFileName()).hasToString("two_bus.net");
        Map<String, double[]> devices = devices(netlist);
        // ATP's deck: L1_2 4 ohm and 127.323954473516 mH, DIVIDEDELTAT 2.0372 across it (16L/DELTAT).
        assertValues(devices.get("L1_2_a"), 4.0, 0.127323954473516);
        assertValues(devices.get("L1_2_Da"), 16.0 * 0.127323954473516 / 20.0e-6, 0.0);
        // The load: 1514.35853991255 ohm, then 964.070588962029 mH to earth, 16L/DELTAT across it.
        assertValues(devices.get("LOAD_Ra"), 1514.35853991255, 0.0);
        assertValues(devices.get("LOAD_La"), 0.0, 0.964070588962029);
        assertValues(devices.get("LOAD_Da"), 16.0 * 0.964070588962029 / 20.0e-6, 0.0);
        // The source: .796029752167991 ohm and 25.3384139811504 mH behind its EMF, 327134 V crest at .278852 degrees on phase a.
        assertValues(devices.get("GEN_Za"), 0.796029752167991, 0.0253384139811504);
        double[] emf = devices.get("GEN_a");
        assertThat(emf[0]).isCloseTo(327134.0, within(0.5));
        assertThat(emf[1]).isEqualTo(50.0);
        assertThat(emf[2]).isCloseTo(0.278852, within(1.0e-6));
        assertThat(devices.get("GEN_b")[2]).isCloseTo(0.278852 - 120.0, within(1.0e-6));
        assertThat(devices.get("GEN_c")[2]).isCloseTo(0.278852 + 120.0, within(1.0e-6));
        // Each part in one block, as EMTP reads a netlist: every _RLC, then every _Vsine.
        List<String> parts = Files.readAllLines(netlist, StandardCharsets.ISO_8859_1).stream().filter(l -> l.startsWith("_"))
                .map(l -> l.substring(0, l.indexOf(';'))).toList();
        assertThat(parts.stream().distinct()).containsExactly("_RLC", "_Vsine");
        assertThat(parts.subList(parts.indexOf("_Vsine"), parts.size())).containsOnly("_Vsine");
        // Every bus phase its 1 Gohm earth reference.
        assertThat(devices).containsKeys("REF_B1a", "REF_B1b", "REF_B1c", "REF_B2a", "REF_B2b", "REF_B2c");
        assertThat(Files.readString(netlist)).contains("Dt=2.000000000000000E-05;", "tmax=0.2000000000000000;",
                "_RLC;L1_2_a;2;2;B1a,B2a,", "_RLC;LOAD_La;1;1;ZLOADa,", "_Vsine;GEN_a;1;1;EGENa,", "_RLC;REF_B2a;1;1;B2a,");
    }

    /** An infinite bus anchored on a load ({@code InfiniteBusLoadModel}): its EMF behind its Thevenin impedance, as on a generator - no
     * load impedance. */
    @Test
    void writesAnInfiniteBusOnALoadAsOnAGenerator(@TempDir Path tempDir) throws IOException {
        Network network = ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithInfiniteBusLoad());
        List<String> lines = Files.readAllLines(EmtpNetlistWriter.write(network, tempDir, SETTINGS), StandardCharsets.ISO_8859_1);
        assertThat(lines).contains("_Vsine;LOAD_a;1;1;ELOADa,", "_RLC;LOAD_Za;2;2;ELOADa,B2a,").noneMatch(l -> l.startsWith("_RLC;LOAD_Ra;"));
    }

    /** A capacitive load (Q0 &lt; 0): per phase its capacitance in series with its resistance, to earth on one branch - no inductance, no
     * node of its own. */
    @Test
    void writesACapacitiveLoadAsItsResistanceInSeriesWithItsCapacitance(@TempDir Path tempDir) throws IOException {
        Network network = ExampleNetworks.createTwoBusNetworkWithEmtExtensions();
        network.getLoad("LOAD").setQ0(-20.0);
        ExampleNetworks.withLoadFlow(network);
        List<String> lines = Files.readAllLines(EmtpNetlistWriter.write(network, tempDir, SETTINGS), StandardCharsets.ISO_8859_1);
        assertThat(lines).contains("_RLC;LOAD_Ca;1;1;B2a,").noneMatch(l -> l.startsWith("_RLC;LOAD_La;") || l.startsWith("_RLC;LOAD_Ra;"));
    }

    @Test
    void refusesWhatItDoesNotWriteYet(@TempDir Path tempDir) {
        Network network = twoBus();
        network.getLine("L1_2").setG1(1.0e-6);

        assertThatThrownBy(() -> EmtpNetlistWriter.write(network, tempDir, SETTINGS)).isInstanceOf(PowsyblException.class)
                .hasMessageContaining("line 'L1_2' has a shunt conductance");
        assertThatThrownBy(() -> EmtpNetlistWriter.write(twoBus(), tempDir, SETTINGS, List.of(new BusFault("F", "B9", 'A', 0.2, 0.3))))
                .isInstanceOf(PowsyblException.class).hasMessageContaining("fault 'F' is on bus 'B9', which the network has not");
    }

    /** A transformer's saturable core (upstream's {@code transformerSaturation}, {@code 3f8bfe36}) as EMTP's non-linear inductance in
     * place of the linear one, on EMTDC's {@code TSAT21} curve, A and Wb on winding 1's base - a three-winding transformer's on each
     * unit's star point, its leg closed by three switches; one it does not write yet - on a three-limb core - refused by name as
     * upstream's backends refuse theirs, never written linear, and the extension on a line, which has no core. */
    @Test
    void writesASaturableCoreOnEmtdcsCurveAndRefusesOneItDoesNotWriteYet(@TempDir Path tempDir) throws IOException {
        Network bench = ExampleNetworks.withLoadFlow(ExampleNetworks.createSaturableTransformerBehindOpenSwitch());
        String netlist = Files.readString(EmtpNetlistWriter.write(bench, tempDir.resolve("bench"), SETTINGS), StandardCharsets.UTF_8);
        assertThat(netlist).contains("_Lnonl;T2B_3_LMa;2;2;TT2B_3_1a,,", "_Lnonl;T2B_3_LMc;2;2;TT2B_3_1c,,").doesNotContain("_RLC;T2B_3_LMa;");
        List<String> lines = netlist.lines().toList();
        int first = lines.indexOf("_Lnonl;T2B_3_LMa;2;2;TT2B_3_1a,,");
        assertThat(lines.get(first + 1)).isEqualTo("1,0,1e-08,,?i,,?f,");
        TransformerSaturationCurve curve = new TransformerSaturationCurve(ExampleNetworks.SATURABLE_MAGNETIZING_CURRENT,
                ExampleNetworks.SATURABLE_KNEE_VOLTAGE, ExampleNetworks.SATURABLE_AIR_CORE_REACTANCE);
        double fluxBase = Math.sqrt(2.0) * 400.0e3 / (Math.sqrt(3.0) * 2.0 * Math.PI * 50.0);
        double currentBase = Math.sqrt(2.0) * 100.0e6 / (Math.sqrt(3.0) * 400.0e3);
        int pairs = 2 * EmtpTransformerSaturations.FLUX_SAMPLES.length + 1;
        for (String pair : lines.subList(first + 2, first + 2 + pairs)) {
            String[] fields = pair.trim().split("\\s+");
            double flux = Double.parseDouble(fields[1]) / fluxBase;
            assertThat(Double.parseDouble(fields[0]) / currentBase).as("%s pu of flux", flux).isCloseTo(curve.current(flux), within(1.0e-12));
        }

        // Dyn11, a bank: across the delta winding 1, from its unit's winding to the phase it ends on, on that unit's 400 kV.
        String dyn11 = Files.readString(EmtpNetlistWriter.write(EmtpTransformerSaturationTest.dyn11Bench(), tempDir.resolve("dyn11"), SETTINGS),
                StandardCharsets.UTF_8);
        List<String> dyn11Lines = dyn11.lines().toList();
        int unitA = java.util.stream.IntStream.range(0, dyn11Lines.size()).filter(k -> dyn11Lines.get(k).startsWith("_Lnonl;T2B_3_LMa;2;2;TT2B_3_1a,B2B"))
                .findFirst().orElseThrow();
        assertThat(dyn11Lines.get(unitA)).doesNotEndWith(",,");
        String[] rated = dyn11Lines.get(unitA + 2 + EmtpTransformerSaturations.FLUX_SAMPLES.length + 1).trim().split("\\s+");
        double deltaFluxBase = Math.sqrt(2.0) * 400.0e3 / (2.0 * Math.PI * 50.0);
        double deltaCurrentBase = Math.sqrt(2.0) * 100.0e6 / 3.0 / 400.0e3;
        assertThat(Double.parseDouble(rated[1]) / deltaFluxBase).as("the first positive sample's flux, pu").isCloseTo(0.05, within(1.0e-12));
        assertThat(Double.parseDouble(rated[0]) / deltaCurrentBase).as("its current, pu").isCloseTo(curve.current(0.05), within(1.0e-12));
        // A three-limb core, its tank path a third winding of each unit: refused, as upstream's backends refuse it.
        Network threeLimb = ExampleNetworks.createSaturableTransformerBehindOpenSwitch();
        threeLimb.getTwoWindingsTransformer("T2B_3").newExtension(com.powsybl.iidm.network.extensions.TwoWindingsTransformerFortescueAdder.class)
                .withFreeFluxes(false).withRz(2.0).withXz(20.0).withConnectionType1(com.powsybl.iidm.network.extensions.WindingConnectionType.Y_GROUNDED)
                .withConnectionType2(com.powsybl.iidm.network.extensions.WindingConnectionType.Y_GROUNDED).add();
        Network threeLimbReady = ExampleNetworks.withLoadFlow(threeLimb);
        assertThatThrownBy(() -> EmtpNetlistWriter.write(threeLimbReady, tempDir.resolve("three-limb"), SETTINGS)).isInstanceOf(PowsyblException.class)
                .hasMessageContaining("transformer 'T2B_3': its core saturation (transformerSaturation) is not supported by the EMTP backend yet");

        // Three windings: across winding 1 behind its leakage, the star point referred to it, on upstream's curve at the star bus, rated
        // by leg 1 - 400 kV star, 100 MVA -; leg 1, open in the load flow, closed by a breaker from B2 to its open end, its closed
        // resistance then a switch per phase.
        Network threeWindings = ExampleNetworks.withLoadFlow(ExampleNetworks.createSaturableThreeWindingTransformerBehindOpenLeg());
        String threeWindingNetlist = Files.readString(EmtpNetlistWriter.write(threeWindings, tempDir.resolve("three-windings"), SETTINGS,
                List.of(com.powsybl.simuemt.extensions.event.LegOperation.closing("T2B_3_4", com.powsybl.iidm.network.ThreeSides.ONE, 0.2))),
                StandardCharsets.UTF_8);
        assertThat(threeWindingNetlist).contains("_Lnonl;T2B_3_4_LMa;2;2;TT2B_3_4_1a,,", "_Lnonl;T2B_3_4_LMc;2;2;TT2B_3_4_1c,,",
                "_RLC;T2B_3_4_O1_Ra;2;2;B2a,T2B_3_4_O1_Sa,", "_Sw0;T2B_3_4_O1_BRKa;2;2;T2B_3_4_O1_Sa,T2B_3_4_O1a,")
                .doesNotContain("_RLC;T2B_3_4_LMa;");
        List<String> threeWindingLines = threeWindingNetlist.lines().toList();
        int star = threeWindingLines.indexOf("_Lnonl;T2B_3_4_LMa;2;2;TT2B_3_4_1a,,");
        TransformerSaturationCurve threeWindingCurve = com.powsybl.simuemt.extensions.transformer.TransformerSaturation.curve(
                threeWindings.getThreeWindingsTransformer("T2B_3_4"));
        for (String pair : threeWindingLines.subList(star + 2, star + 2 + pairs)) {
            String[] fields = pair.trim().split("\\s+");
            double flux = Double.parseDouble(fields[1]) / fluxBase;
            assertThat(Double.parseDouble(fields[0]) / currentBase).as("%s pu of flux, three windings", flux)
                    .isCloseTo(threeWindingCurve.current(flux), within(1.0e-12));
        }
        // Leg 2, closed in the load flow, opened then reclosed: its own node, a switch from the steady state to the opening, another from
        // the reclosing on; closed again while closed, refused.
        String reclosed = Files.readString(EmtpNetlistWriter.write(threeWindings, tempDir.resolve("leg-reclosed"), SETTINGS, List.of(
                com.powsybl.simuemt.extensions.event.LegOperation.opening("T2B_3_4", com.powsybl.iidm.network.ThreeSides.TWO, 0.25),
                com.powsybl.simuemt.extensions.event.LegOperation.closing("T2B_3_4", com.powsybl.iidm.network.ThreeSides.TWO, 0.3))),
                StandardCharsets.UTF_8);
        assertThat(reclosed).contains("_RLC;T2B_3_4_W2a;2;2;T2B_3_4_E2a,", "_RLC;T2B_3_4_E2_Ra;2;2;B3a,T2B_3_4_E2_Sa,",
                "_Sw0;T2B_3_4_E2_BRKa;2;2;T2B_3_4_E2_Sa,T2B_3_4_E2a,", "_Sw0;T2B_3_4_E2_BRKa2;2;2;T2B_3_4_E2_Sa,T2B_3_4_E2a,",
                "_RLC;REF_T2B_3_4_E2a;");
        assertThatThrownBy(() -> EmtpNetlistWriter.write(threeWindings, tempDir.resolve("leg-closed-twice"), SETTINGS,
                List.of(com.powsybl.simuemt.extensions.event.LegOperation.closing("T2B_3_4", com.powsybl.iidm.network.ThreeSides.TWO, 0.2))))
                .isInstanceOf(PowsyblException.class).hasMessageContaining("three-winding transformer 'T2B_3_4' leg 2 is closed at 0.2 s, closed already");
        Network line = twoBus();
        line.getLine("L1_2").addExtension(TransformerSaturation.class, new TransformerSaturation<>(1.2, 0.4));
        assertThatThrownBy(() -> EmtpNetlistWriter.write(line, tempDir.resolve("line"), SETTINGS)).isInstanceOf(PowsyblException.class)
                .hasMessageContaining("line 'L1_2': a transformerSaturation saturates a transformer's core, and it is no transformer");
    }

    /**
     * EMTP's steady state and its curves, in the first period as in the last, each bus on the load flow within 1e-4 pu and 0.01 degree.
     * The run is kept in {@code target/emtp/two-bus}.
     *
     * <p>Run 2026-11-13, 2 s: B1 2.4e-7 pu and 1.9e-5 degree off, B2 -8.1e-6 pu and 3.5e-4 degree, the same in EMTP's steady state, its
     * first period and its last - PSCAD Professional's own on this circuit (B2 -8.06e-6 pu and 3.3e-4 degree on the overlay's two-island
     * bench), the numerical aids' share. Its first run, the devices written element by element, came out with B1 on the source's EMF:
     * EMTP reads a netlist part by part ({@link EmtpNetlistWriter}).
     */
    @Test
    @Tag("emtp")
    void runsEveryBusOnTheLoadFlow() {
        Network network = twoBus();
        EmtpRunner.Run run = EmtpRunner.run(EmtpNetlistWriter.write(network, Path.of("target", "emtp", "two-bus"), SETTINGS), EmtpSettings.defaults());

        EmtpOutput output = run.output();
        EmtpSteadyState steadyState = run.steadyState();
        SoftAssertions softly = new SoftAssertions();
        for (Bus bus : network.getBusBreakerView().getBuses()) {
            double crest = bus.getV() * 1.0e3 * SQRT_TWO_THIRDS;
            String node = EmtpNetlistWriter.node(bus.getId(), 'a');
            EmtpSteadyState.Phasor phasor = steadyState.voltage(node).orElseThrow();
            System.out.printf(Locale.ROOT, "%s steady state: %.6e pu, %.3e degree%n", node, phasor.magnitude() / crest - 1.0,
                    phasor.angleDegrees() - bus.getAngle());
            softly.assertThat(phasor.magnitude() / crest - 1.0).as("EMTP's steady state at %s, pu", node).isCloseTo(0.0, within(1.0e-4));
            softly.assertThat(phasor.angleDegrees() - bus.getAngle()).as("EMTP's steady state at %s, degrees", node).isCloseTo(0.0, within(0.01));
            for (double start : new double[] {0.0, SETTINGS.stopTimeSeconds() - 1.0 / FREQUENCY}) {
                var fundamental = output.fundamentalPhasor(EmtpNetlistWriter.voltageScope(bus.getId(), 'A'), FREQUENCY, start, start + 1.0 / FREQUENCY);
                double angle = Math.IEEEremainder(-Math.toDegrees(fundamental.angleRadians()) - bus.getAngle(), 360.0);
                System.out.printf(Locale.ROOT, "%s from %.3f s: %.6e pu, %.3e degree%n", node, start, fundamental.magnitude() / crest - 1.0, angle);
                softly.assertThat(fundamental.magnitude() / crest - 1.0).as("|V(%s)| from %.3f s, pu", node, start).isCloseTo(0.0, within(1.0e-4));
                softly.assertThat(angle).as("V(%s)'s angle from %.3f s, degrees", node, start).isCloseTo(0.0, within(0.01));
            }
        }
        softly.assertAll();
    }

    private static Network twoBus() {
        return ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithInfiniteBusGenerator());
    }

    private static void assertValues(double[] data, double resistanceOhm, double inductanceH) {
        assertThat(data).isNotNull();
        assertThat(data[0]).isCloseTo(resistanceOhm, within(Math.abs(resistanceOhm) * 1.0e-12));
        assertThat(data[1]).isCloseTo(inductanceH, within(Math.abs(inductanceH) * 1.0e-12));
    }

    /** Each device's name and the numbers of its data line, in order - an empty field skipped. */
    private static Map<String, double[]> devices(Path netlist) throws IOException {
        List<String> lines = Files.readAllLines(netlist, StandardCharsets.ISO_8859_1);
        Map<String, double[]> devices = new LinkedHashMap<>();
        for (int n = 0; n < lines.size() - 1; n++) {
            if (lines.get(n).startsWith("_")) {
                String name = lines.get(n).split(";")[1];
                devices.put(name, java.util.Arrays.stream(lines.get(n + 1).split(",")).filter(f -> !f.isBlank() && !f.startsWith("?"))
                        .mapToDouble(Double::parseDouble).toArray());
            }
        }
        return devices;
    }
}
