/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.pscadpro;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VoltageSourceConverter;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.event.ConverterBlocking;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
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

/**
 * Upstream's {@code InterOperaBlackBoxTest} ({@code 270219b1}, ATP, Xyce and Kestrel only - InterOPERA's three terminals are past PSCAD
 * Free's 15 nodes) on {@code interopera-3t} in PSCAD Professional: its onshore stations as {@code gfl_vsc.dll} ({@code onshore}), its
 * offshore ones as {@code gfm_vsc.dll} ({@code offshore}), or all of them ({@code all}), against the same stations typed, through
 * upstream's three scenarios - the three-phase fault at BANWP, CNWP's power step, the offshore positive pole's infeed tripped. From rest,
 * the events 2.2 s later than upstream's, upstream's 1.5 s compared from 2.2 s on.
 *
 * <p>Held as upstream holds its three solvers, every 20 ms: each station's P and Q - a black box's, recorded unfiltered, passed through
 * the typed control's 1 ms measurement lag - within 1e-3 pu onshore, 1.4e-3 offshore; the poles' DC nodes within 2e-4 pu of 500 kV -
 * PSCAD records no node of the hub's, DCP and DCN. Upstream holds the onshore stations' terminal powers, which PSCAD does not record:
 * each control records its own, the typed DDSRF control its positive sequence through its filter, the black box its whole power. So,
 * as {@code PscadProBlackBoxTest}'s MMC case, a grid-following black box's P and Q are held out of the 120 ms after each event only;
 * the onshore connection points' and the offshore islands' AC voltages - their fundamental's magnitude - held throughout, within 1e-4
 * of the typed run's before the events.
 *
 * <p>Run 2026-12-22, 16 min 49 the three (upstream 96ec0022): {@code gfm_vsc.dll} the typed grid-forming control to 1e-8 through the
 * lag, its runs the typed ones' to as much; with {@code gfl_vsc.dll}, out of the transients the onshore powers within 5.5e-4 (CNWP's
 * and CSWP's Q, 120 ms after CNEP's trip), the DC nodes within 8.1e-5 (DSWP in the fault), the AC voltages within 4.8e-5 (BANWP as the
 * fault clears). In the transients, not held, the onshore powers part by 8.7e-2 (CNWP's P in the fault's first window), 1.8e-2 (CNWP's
 * and CSWP's Q after the trip) and 4.2e-3 (CNWP's Q at its power step), the DC voltages and AC voltages still within the figures above.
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
    private static final double RUN_END_SECONDS = SHIFT_SECONDS + 1.5;
    private static final double DC_BASE_VOLTS = 500.0e3;
    private static final String[] DC_NODES = {"DNWP", "DNWN", "DSWP", "DSWN", "DNEP", "DNEN"};
    /** The typed grid-forming control's measurement lag, through which it records its power. */
    private static final double MEASUREMENT_SECONDS = 0.001;
    private static final double NODE_TOLERANCE = 2.0e-4;
    private static final double OFFSHORE_TOLERANCE = 1.4e-3;
    private static final double ONSHORE_TOLERANCE = 1.0e-3;
    /** The onshore connection points and the offshore islands' buses. */
    private static final String[] AC_BUSES = {"BANWP", "BANWN", "BASWP", "BASWN", "BOP1", "BON1"};
    private static final double BUS_TOLERANCE = 1.0e-4;
    /** After each event, the windows a grid-following black box's powers are not held in: its control records its whole power, the typed
     * control its DDSRF's positive sequence through its filter. */
    private static final double TRANSIENT_SECONDS = 0.12;

    @Test
    void theBlackBoxesRideTheThreePhaseFaultAtNwsConnectionPointAsTheirTypedControls() {
        compare("interopera-bb-fault-banwp", List.of(new BusFault("FNW", "BANWP", "ABC", true, 0.902, EVENT_SECONDS, EVENT_SECONDS + 0.15,
                FaultClearing.AT_CURRENT_ZERO)), 0.3, 0.45);
    }

    @Test
    void theBlackBoxesShareAPowerStepAsTheirTypedControls() {
        compare("interopera-bb-step-cnwp", List.of(new ConverterPowerStep("CNWP", EVENT_SECONDS, 0.1)), 0.3);
    }

    @Test
    void theBlackBoxesLoseThePositivePolesInfeedAsTheirTypedControls() {
        compare("interopera-bb-trip-cnep", List.of(new ConverterBlocking("CNEP", EVENT_SECONDS), new ConverterBlocking("WNEP1", EVENT_SECONDS),
                new ConverterBlocking("WNEP2", EVENT_SECONDS)), 0.3);
    }

    private static void compare(String name, List<? extends EmtEvent> events, double... transients) {
        PscadSimulationSettings settings = new PscadSimulationSettings(20.0e-6, RUN_END_SECONDS, 50.0, PscadEdition.PROFESSIONAL,
                PscadSwitching.INTERPOLATED);
        Network typedNetwork = bench("");
        List<String> converters = typedNetwork.getVoltageSourceConverterStream().map(VoltageSourceConverter::getId).toList();
        List<Boolean> forming = converters.stream()
                .map(id -> typedNetwork.getVoltageSourceConverter(id).getExtension(VscControlModel.class) instanceof GridFormingControl).toList();
        PscadOutput typed = run(typedNetwork, Path.of("target", name + "-typed"), settings, events);
        SoftAssertions softly = new SoftAssertions();
        for (String variant : List.of("onshore", "offshore", "all")) {
            PscadOutput blackBox = run(bench(variant), Path.of("target", name + "-" + variant), settings, events);
            for (int i = 0; i < converters.size(); i++) {
                boolean boxed = "all".equals(variant) || forming.get(i) == "offshore".equals(variant);
                // A grid-following black box's powers, as its control records them, held out of the events' transients only.
                boolean outOfTransients = boxed && !forming.get(i);
                for (String quantity : List.of("P", "Q")) {
                    String column = converters.get(i) + "_" + quantity;
                    Worst held = new Worst();
                    Worst unheld = new Worst();
                    for (double start = SHIFT_SECONDS; start < RUN_END_SECONDS - 1.0e-9; start += WINDOW_SECONDS) {
                        double end = start + WINDOW_SECONDS;
                        // A black box's powers, recorded unfiltered, through the typed control's measurement lag.
                        double actual = boxed
                                ? blackBox.meanOfFirstOrderLag(column, MEASUREMENT_SECONDS, blackBox.mean(column, 0.0, WINDOW_SECONDS), start, end)
                                : blackBox.mean(column, start, end);
                        double gap = Math.abs(actual - typed.mean(column, start, end));
                        (outOfTransients && inTransient(start, transients) ? unheld : held).add(gap, start);
                    }
                    System.out.printf(Locale.ROOT, "IO3TBB %s %s %s %s %.2e at %.2f s, in transients %.2e at %.2f s (not held)%n", name, variant,
                            column, boxed ? "box" : "typed", held.gap, held.at, unheld.gap, unheld.at);
                    softly.assertThat(held.gap).as("%s, pu, from %.2f s, %s %s against typed", column, held.at, name, variant)
                            .isLessThan(forming.get(i) ? OFFSHORE_TOLERANCE : ONSHORE_TOLERANCE);
                }
            }
            for (String node : DC_NODES) {
                String column = "V_" + node;
                Worst worst = new Worst();
                for (double start = SHIFT_SECONDS; start < RUN_END_SECONDS - 1.0e-9; start += WINDOW_SECONDS) {
                    worst.add(Math.abs(blackBox.mean(column, start, start + WINDOW_SECONDS) - typed.mean(column, start, start + WINDOW_SECONDS))
                            / DC_BASE_VOLTS, start);
                }
                System.out.printf(Locale.ROOT, "IO3TBB %s %s %s %.2e at %.2f s%n", name, variant, node, worst.gap, worst.at);
                softly.assertThat(worst.gap).as("%s, pu, from %.2f s, %s %s against typed", node, worst.at, name, variant).isLessThan(NODE_TOLERANCE);
            }
            for (String bus : AC_BUSES) {
                // Its fundamental's magnitude, the three phases' mean, relative to the typed run's before the events.
                double base = magnitude(typed, bus, SHIFT_SECONDS);
                Worst worst = new Worst();
                for (double start = SHIFT_SECONDS; start < RUN_END_SECONDS - 1.0e-9; start += WINDOW_SECONDS) {
                    worst.add(Math.abs(magnitude(blackBox, bus, start) - magnitude(typed, bus, start)) / base, start);
                }
                System.out.printf(Locale.ROOT, "IO3TBB %s %s %s %.2e at %.2f s%n", name, variant, bus, worst.gap, worst.at);
                softly.assertThat(worst.gap).as("%s's AC voltage, relative, from %.2f s, %s %s against typed", bus, worst.at, name, variant)
                        .isLessThan(BUS_TOLERANCE);
            }
        }
        softly.assertAll();
    }

    /** Whether the window from {@code start} overlaps one of the {@link #TRANSIENT_SECONDS} after one of {@code transients}, upstream's
     * instants. */
    private static boolean inTransient(double start, double... transients) {
        for (double instant : transients) {
            double from = SHIFT_SECONDS + instant;
            if (start + WINDOW_SECONDS > from + 1.0e-9 && start < from + TRANSIENT_SECONDS - 1.0e-9) {
                return true;
            }
        }
        return false;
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

    /** {@code interopera-3t} from its flat files, its stations typed ({@code ""}), its onshore ones as {@code gfl_vsc.dll} ({@code
     * "onshore"}), its offshore ones as {@code gfm_vsc.dll} ({@code "offshore"}), or every one a black box ({@code "all"}). */
    private static Network bench(String variant) {
        Network network = EmtExtensionsXmlReader.readNetwork(ExampleNetworks.resource("/interopera-3t.xiidm"),
                ExampleNetworks.resource("/interopera-3t-extensions.xml"));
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
