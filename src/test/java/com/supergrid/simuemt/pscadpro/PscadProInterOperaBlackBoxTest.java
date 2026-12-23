/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.pscadpro;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VoltageSourceConverter;
import com.powsybl.simuemt.extensions.event.BreakerAction;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.event.ConverterBlocking;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
import com.powsybl.simuemt.extensions.event.DcFault;
import com.powsybl.simuemt.extensions.event.DcSwitchOperation;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.FaultClearing;
import com.powsybl.simuemt.extensions.hvdc.control.GridFormingControl;
import com.powsybl.simuemt.extensions.hvdc.control.VscControlModel;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadOutput;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.pscad.PscadSwitching;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.within;

/**
 * Upstream's {@code InterOperaBlackBoxTest} ({@code 270219b1}, ATP, Xyce and Kestrel only - InterOPERA's three terminals are past PSCAD
 * Free's 15 nodes) on {@code interopera-3t} in PSCAD Professional: its onshore stations as {@code gfl_vsc.dll} ({@code onshore}), its
 * offshore ones as {@code gfm_vsc.dll} ({@code offshore}), or all of them ({@code all}), against the same stations typed, through
 * upstream's three scenarios - the three-phase fault at BANWP, CNWP's power step, the offshore positive pole's infeed tripped. From rest,
 * the events 2.2 s later than upstream's, upstream's 1.5 s compared from 2.2 s on.
 *
 * <p>Held as upstream holds its three solvers, every 20 ms: the offshore stations' P and Q - a black box's, recorded unfiltered, passed
 * through the typed control's 1 ms measurement lag - within 1.4e-3 pu; the onshore stations' terminal powers, drawn from their buses,
 * instantaneous in both ({@code CNWP_PT}, upstream's PSCAD writer since {@code 21fc62d2}), within 1.7e-3 - upstream's 1e-3 held ATP's
 * 6.8e-4 and Xyce's 2e-4 as the AC fault clears, Kestrel's 1.46e-3 under a tolerance of its own; the poles' DC nodes within 2e-4 pu of
 * 500 kV - PSCAD records no node of the hub's, DCP and DCN; the onshore connection points' and the offshore islands' AC voltages - their
 * fundamental's magnitude - within 1e-4 of the typed run's before the events.
 *
 * <p>Run 2026-12-22, 16 min 49 the three (upstream 96ec0022): {@code gfm_vsc.dll} the typed grid-forming control to 1e-8 through the
 * lag, its runs the typed ones' to as much; with {@code gfl_vsc.dll} the DC nodes within 8.1e-5 (DSWP in the fault), the AC voltages
 * within 4.8e-5 (BANWP as the fault clears). The onshore terminal powers, run 2026-12-23 (upstream 21fc62d2): within 1.16e-3 (CNWP's P
 * in the 20 ms after the AC fault clears), 3.5e-4 after CNEP's trip (CSWP's Q), 9.4e-5 at CNWP's power step - where each control's own
 * measurement, the typed DDSRF's positive sequence through its filter against the black box's whole power, parted by 8.7e-2.
 *
 * <p>And upstream's {@code aba09df0}, on {@code interopera-3t-dc-fault}: the specifications' UC03-01 to 0.34 s - PSCAD records no voltage
 * of D2MP, the faulted node, DCP besides. Each station blocked by its protection and restarted on its DC voltage raw, whatever controls
 * it, at the same step as its typed control's. Run 2026-12-22, 3 min 47 (upstream 96ec0022): CNWP blocked at 0.30226 s and restarted at
 * 0.31308 s, CNEP at 0.30268 and 0.31266, CNEN at 0.31278 and 0.32276, in every variant the typed ones' to the step. In the 20 ms after
 * the restarts the offshore powers 6.8e-4 (CNEN's, ATP's 6.4e-4), the DC nodes 5.8e-4 (DNWP, gfl_vsc at CNWP - ATP's and Xyce's 2.9e-4,
 * Kestrel's 7.6e-4, held to 4.5e-4 and 1.2e-3 upstream), the AC voltages 3.7e-4 (BON1): held to some 1.5 times that. The onshore
 * terminal powers, run 2026-12-23: 1.82e-3 (CNWP's Q, from 0.32 s, blocked and restarting) - ATP's and Xyce's 1.17e-3, held to 1.8e-3
 * upstream, Kestrel's 2.5e-3 -, held to 2.7e-3.
 *
 * <p>Tagged {@code pscad}: run with {@code mvn test -Ppscad}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("pscad")
class PscadProInterOperaBlackBoxTest {

    private static final double WINDOW_SECONDS = 0.02;
    /** PSCAD's run from rest: upstream's instants this much later. */
    private static final double SHIFT_SECONDS = 2.2;
    private static final double EVENT_SECONDS = SHIFT_SECONDS + 0.3;
    private static final String BASE = "interopera-3t";
    private static final String DC_FAULT = "interopera-3t-dc-fault";
    private static final double DC_BASE_VOLTS = 500.0e3;
    private static final String[] DC_NODES = {"DNWP", "DNWN", "DSWP", "DSWN", "DNEP", "DNEN"};
    /** The DC fault variant's, cable #2's ends and midpoint on the positive pole besides. */
    private static final String[] DC_FAULT_NODES = {"DNWP", "DNWN", "DSWP", "DSWN", "DNEP", "DNEN", "DCP", "D13P", "D51P"};
    /** The typed grid-forming control's measurement lag, through which it records its power. */
    private static final double MEASUREMENT_SECONDS = 0.001;
    /** Upstream's on {@code interopera-3t}: the DC nodes' voltages, the offshore stations' powers; the onshore stations' terminal powers
     * some 1.5 times PSCAD's 1.16e-3 as the AC fault clears, upstream's 1e-3 holding ATP's 6.8e-4; the AC voltages besides. */
    private static final Tolerances BASE_TOLERANCES = new Tolerances(2.0e-4, 1.4e-3, 1.7e-3, 1.0e-4);
    /** On {@code interopera-3t-dc-fault}: upstream's for the offshore stations' powers; the DC nodes' voltages, the onshore stations'
     * terminal powers and the AC voltages some 1.5 times what PSCAD measures through the fault - upstream's 4.5e-4 on the DC nodes held
     * ATP's and Xyce's 2.9e-4, its 1.8e-3 on the onshore powers their 1.17e-3, Kestrel's under tolerances of its own. */
    private static final Tolerances DC_FAULT_TOLERANCES = new Tolerances(9.0e-4, 1.0e-3, 2.7e-3, 6.0e-4);
    /** A blocking's or a restart's instant, black box against typed: a time step. */
    private static final double INSTANT_TOLERANCE = 20.0e-6;
    /** The onshore connection points and the offshore islands' buses. */
    private static final String[] AC_BUSES = {"BANWP", "BANWN", "BASWP", "BASWN", "BOP1", "BON1"};

    /** The tolerances of a bench's gaps, pu: the DC nodes' voltages, the offshore stations' powers, the onshore stations'; the AC
     * voltages', relative. */
    private record Tolerances(double node, double offshore, double onshore, double bus) {
    }

    @Test
    void theBlackBoxesRideTheThreePhaseFaultAtNwsConnectionPointAsTheirTypedControls() {
        compare(BASE, "interopera-bb-fault-banwp", 1.5, List.of(new BusFault("FNW", "BANWP", "ABC", true, 0.902, EVENT_SECONDS, EVENT_SECONDS + 0.15,
                FaultClearing.AT_CURRENT_ZERO)));
    }

    @Test
    void theBlackBoxesShareAPowerStepAsTheirTypedControls() {
        compare(BASE, "interopera-bb-step-cnwp", 1.5, List.of(new ConverterPowerStep("CNWP", EVENT_SECONDS, 0.1)));
    }

    @Test
    void theBlackBoxesLoseThePositivePolesInfeedAsTheirTypedControls() {
        compare(BASE, "interopera-bb-trip-cnep", 1.5, List.of(new ConverterBlocking("CNEP", EVENT_SECONDS), new ConverterBlocking("WNEP1", EVENT_SECONDS),
                new ConverterBlocking("WNEP2", EVENT_SECONDS)));
    }

    /**
     * The specifications' use case UC03-01 on {@code interopera-3t-dc-fault}, as upstream's ({@code aba09df0}): a solid fault in the
     * middle of cable #2's positive pole, its two DC switching units' fault separation devices tripped open-loop; the converters' arm
     * protections block them and restart them on their DC voltage raw. Up to upstream's 0.34 s, the offshore island's resynchronisation
     * a knife edge beyond.
     */
    @Test
    void theBlackBoxesRideOutCableTwosPoleToGroundFaultAsTheirTypedControls() {
        compare(DC_FAULT, "interopera-bb-dc-fault-d2mp", 0.34, List.of(new DcFault("FDC", "D2MP", 0.0, EVENT_SECONDS, SHIFT_SECONDS + 10.0),
                new DcSwitchOperation("K51P", SHIFT_SECONDS + 0.3025, BreakerAction.OPEN), new DcSwitchOperation("K13P", SHIFT_SECONDS + 0.308,
                        BreakerAction.OPEN)));
    }

    /** Runs {@code events} on {@code benchName} - its stations typed, then as black boxes - for {@code runEnd} past the run's start from
     * rest, upstream's instants, and checks the gaps. */
    private static void compare(String benchName, String name, double runEnd, List<? extends EmtEvent> events) {
        double runEndSeconds = SHIFT_SECONDS + runEnd;
        String[] nodes = DC_FAULT.equals(benchName) ? DC_FAULT_NODES : DC_NODES;
        Tolerances tolerances = DC_FAULT.equals(benchName) ? DC_FAULT_TOLERANCES : BASE_TOLERANCES;
        PscadSimulationSettings settings = new PscadSimulationSettings(20.0e-6, runEndSeconds, 50.0, PscadEdition.PROFESSIONAL,
                PscadSwitching.INTERPOLATED);
        Network typedNetwork = bench(benchName, "");
        List<String> converters = typedNetwork.getVoltageSourceConverterStream().map(VoltageSourceConverter::getId).toList();
        List<Boolean> forming = converters.stream()
                .map(id -> typedNetwork.getVoltageSourceConverter(id).getExtension(VscControlModel.class) instanceof GridFormingControl).toList();
        PscadOutput typed = run(typedNetwork, Path.of("target", name + "-typed"), settings, events);
        SoftAssertions softly = new SoftAssertions();
        for (String variant : List.of("onshore", "offshore", "all")) {
            PscadOutput blackBox = run(bench(benchName, variant), Path.of("target", name + "-" + variant), settings, events);
            if (DC_FAULT.equals(benchName)) {
                for (String converter : converters) {
                    // Blocked by its protection and restarted on its DC voltage raw (upstream's aba09df0), whatever controls it: at the
                    // same step - NaN both if it rides the fault through.
                    String run = converter + "_RUN";
                    double typedBlocked = typed.firstTimeBelow(run, 0.5, EVENT_SECONDS - 0.01);
                    double boxBlocked = blackBox.firstTimeBelow(run, 0.5, EVENT_SECONDS - 0.01);
                    double typedRestarted = typed.firstTimeAbove(run, 0.5, typedBlocked);
                    double boxRestarted = blackBox.firstTimeAbove(run, 0.5, boxBlocked);
                    System.out.printf(Locale.ROOT, "IO3TBB %s %s %s blocked typed %.5f box %.5f, restarted typed %.5f box %.5f%n", name, variant,
                            converter, typedBlocked - SHIFT_SECONDS, boxBlocked - SHIFT_SECONDS, typedRestarted - SHIFT_SECONDS, boxRestarted - SHIFT_SECONDS);
                    softly.assertThat(Double.isNaN(boxBlocked)).as("%s blocked, %s %s", converter, name, variant).isEqualTo(Double.isNaN(typedBlocked));
                    if (!Double.isNaN(typedBlocked) && !Double.isNaN(boxBlocked)) {
                        softly.assertThat(boxBlocked).as("%s's blocking, s, %s %s against typed", converter, name, variant)
                                .isCloseTo(typedBlocked, within(INSTANT_TOLERANCE));
                        softly.assertThat(boxRestarted).as("%s's restart, s, %s %s against typed", converter, name, variant)
                                .isCloseTo(typedRestarted, within(INSTANT_TOLERANCE));
                    }
                }
            }
            for (int i = 0; i < converters.size(); i++) {
                boolean boxed = "all".equals(variant) || forming.get(i) == "offshore".equals(variant);
                // A grid-forming black box's powers through the typed control's measurement lag - a typed station's, recorded through
                // it already, as they are -; the grid-following stations' the terminal's, instantaneous in both, as upstream's.
                boolean lagged = boxed && forming.get(i);
                for (String quantity : List.of("P", "Q")) {
                    String column = converters.get(i) + "_" + quantity + (forming.get(i) ? "" : "T");
                    Worst held = new Worst();
                    for (double start = SHIFT_SECONDS; start < runEndSeconds - 1.0e-9; start += WINDOW_SECONDS) {
                        double end = start + WINDOW_SECONDS;
                        double actual = lagged
                                ? blackBox.meanOfFirstOrderLag(column, MEASUREMENT_SECONDS, blackBox.mean(column, 0.0, WINDOW_SECONDS), start, end)
                                : blackBox.mean(column, start, end);
                        held.add(Math.abs(actual - typed.mean(column, start, end)), start);
                    }
                    System.out.printf(Locale.ROOT, "IO3TBB %s %s %s %s %.2e at %.2f s%n", name, variant, column, boxed ? "box" : "typed",
                            held.gap, held.at);
                    softly.assertThat(held.gap).as("%s, pu, from %.2f s, %s %s against typed", column, held.at, name, variant)
                            .isLessThan(forming.get(i) ? tolerances.offshore() : tolerances.onshore());
                }
            }
            for (String node : nodes) {
                String column = "V_" + node;
                Worst worst = new Worst();
                for (double start = SHIFT_SECONDS; start < runEndSeconds - 1.0e-9; start += WINDOW_SECONDS) {
                    worst.add(Math.abs(blackBox.mean(column, start, start + WINDOW_SECONDS) - typed.mean(column, start, start + WINDOW_SECONDS))
                            / DC_BASE_VOLTS, start);
                }
                System.out.printf(Locale.ROOT, "IO3TBB %s %s %s %.2e at %.2f s%n", name, variant, node, worst.gap, worst.at);
                softly.assertThat(worst.gap).as("%s, pu, from %.2f s, %s %s against typed", node, worst.at, name, variant).isLessThan(tolerances.node());
            }
            for (String bus : AC_BUSES) {
                // Its fundamental's magnitude, the three phases' mean, relative to the typed run's before the events.
                double base = magnitude(typed, bus, SHIFT_SECONDS);
                Worst worst = new Worst();
                for (double start = SHIFT_SECONDS; start < runEndSeconds - 1.0e-9; start += WINDOW_SECONDS) {
                    worst.add(Math.abs(magnitude(blackBox, bus, start) - magnitude(typed, bus, start)) / base, start);
                }
                System.out.printf(Locale.ROOT, "IO3TBB %s %s %s %.2e at %.2f s%n", name, variant, bus, worst.gap, worst.at);
                softly.assertThat(worst.gap).as("%s's AC voltage, relative, from %.2f s, %s %s against typed", bus, worst.at, name, variant)
                        .isLessThan(tolerances.bus());
            }
        }
        softly.assertAll();
    }

    /** {@code bus}'s fundamental's magnitude over the window from {@code start}, its three phases' mean, V. */
    private static double magnitude(PscadOutput output, String bus, double start) {
        double sum = 0.0;
        for (String phase : List.of("A", "B", "C")) {
            sum += output.fundamentalPhasor("V_" + bus + "_" + phase, 50.0, start, start + WINDOW_SECONDS).magnitude();
        }
        return sum / 3.0;
    }

    /** The largest gap through a run, and the start of its window, upstream's instants. */
    private static final class Worst {

        private double gap;
        private double at;

        void add(double newGap, double start) {
            if (newGap > gap) {
                gap = newGap;
                at = start - SHIFT_SECONDS;
            }
        }
    }

    private static PscadOutput run(Network network, Path directory, PscadSimulationSettings settings, List<? extends EmtEvent> events) {
        return PscadProRuns.run(network, directory, settings, events, PscadProSettings.defaults()).output();
    }

    /** {@code benchName} from its flat files, its stations typed ({@code ""}), its onshore ones as {@code gfl_vsc.dll} ({@code
     * "onshore"}), its offshore ones as {@code gfm_vsc.dll} ({@code "offshore"}), or every one a black box ({@code "all"}). */
    private static Network bench(String benchName, String variant) {
        Network network = EmtExtensionsXmlReader.readNetwork(ExampleNetworks.resource("/" + benchName + ".xiidm"),
                ExampleNetworks.resource("/" + benchName + "-extensions.xml"));
        for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            boolean forming = converter.getExtension(VscControlModel.class) instanceof GridFormingControl;
            if (forming && ("offshore".equals(variant) || "all".equals(variant))) {
                ExampleNetworks.withGridFormingBlackBoxControl(network, converter.getId());
            } else if (!forming && ("onshore".equals(variant) || "all".equals(variant))) {
                ExampleNetworks.withGridFollowingBlackBoxControl(network, converter.getId());
            }
        }
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }
}
