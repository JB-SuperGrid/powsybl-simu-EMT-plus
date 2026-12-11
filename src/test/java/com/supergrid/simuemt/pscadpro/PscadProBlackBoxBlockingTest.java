/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.pscadpro;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.event.ConverterBlocking;
import com.powsybl.simuemt.extensions.event.ConverterDeblocking;
import com.powsybl.simuemt.extensions.event.DcFault;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.FaultClearing;
import com.powsybl.simuemt.extensions.event.PowerReferenceStep;
import com.powsybl.simuemt.extensions.event.VoltageReferenceStep;
import com.powsybl.simuemt.extensions.hvdc.AutomaticRestart;
import com.powsybl.simuemt.extensions.hvdc.OvercurrentProtection;
import com.powsybl.simuemt.extensions.hvdc.VscProtectionModel;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadOutput;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.pscad.PscadSwitching;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import com.supergrid.simuemt.emtp.EmtpNetlistWriter;
import com.supergrid.simuemt.emtp.EmtpNetlists;
import com.supergrid.simuemt.emtp.EmtpOutput;
import com.supergrid.simuemt.emtp.EmtpRunner;
import com.supergrid.simuemt.emtp.EmtpSettings;
import com.supergrid.simuemt.emtp.EmtpSimulationSettings;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleFunction;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.within;

/**
 * Upstream's black-box converters blocked and deblocked in PSCAD Professional ({@code 59a5318d}, the {@code @Tag("professional")} part
 * of upstream's {@code PscadBlackBoxModelTest} run live), on the benches behind converter transformers ({@code 47d40fe7}), one protected
 * and restarted, and its machine black boxes' reference steps ({@code 71a4d92a}): each bench from rest, released at 2 s, held to its
 * white control run alike in PSCAD Professional, and to the same black box in EMTP - its win32 build, from the steady state, its events
 * 2.2 s earlier ({@link com.supergrid.simuemt.emtp.EmtpBlackBoxTest}).
 *
 * <p>While a bridge is left to its diodes, PSCAD's and EMTP's part whatever the control: there the black box is held to EMTP through its
 * gap to the white control, PSCAD's against EMTP's.
 *
 * <p>Behind the transformers, upstream's {@code 4b1d3d7c} at least: until then PSCAD left the bridge's rails on a step after its cut
 * closed again, the upper valve rectifying, the pole shorted to earth on that step and the capacitor rung to -350 kV - the GFM's DC
 * voltage down to 0.58 pu, VSC1 settling at 0.671 pu after its restart.
 *
 * <p>Run 2026-12-03 on {@code 4b1d3d7c}, 5 min 25 the five. Against the white control: the bus voltages 3.9e-6 ({@code gfl_vsc}), 2.9e-5 (protected) and
 * 1.5e-6 ({@code gfm_vsc}, {@code gfm_converter}); the means 1.6e-2 (VSC2's P just after the deblocking, the white control's 1 ms lag),
 * 8.2e-3 (protected) and 5.4e-3. Against EMTP out of the blocking: the bus voltages 1.7e-5, the means 1.9e-3 (VSC1's P); through it, the
 * gaps to the white control 1e-6 and 1.7e-4 - on the benches tied to the earthed buses, 8.6e-4, 9.4e-3 and 2.6e-3, the DC zero sequence
 * through them. {@code gfm_vsc} and {@code gfm_converter} gave PSCAD the same run: blockable, a black-box converter is written as a typed
 * one around its EMFs. {@code avr_tgov1}: the power 3.5e-7, the speed 4.1e-8, the bus voltages 2.8e-6 off the white models; 1.2e-4,
 * 2.9e-5 and 1.3e-3 off EMTP.
 *
 * <p>Tagged {@code pscad} and {@code emtp}: run with {@code mvn test -Ppscad,emtp}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("pscad")
@Tag("emtp")
class PscadProBlackBoxBlockingTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    /** PSCAD's event times less EMTP's. */
    private static final double SHIFT = 2.2;
    private static final List<String> CONVERTER_MEASUREMENTS = List.of("VSC1_P", "VSC1_Q", "VSC1_VDC", "VSC2_P", "VSC2_Q", "VSC2_VDC");
    private static final double[] DEBLOCKED_STARTS = {2.2, 2.32, 2.4, 2.52, 2.56, 2.62, 2.76, 2.86};

    /** Upstream's professional scenario: {@code converter} blocked by its order at 2.3 s, deblocked at 2.5 s, less {@code shift}. */
    private static List<EmtEvent> deblocking(String converter, double shift) {
        return List.of(new ConverterBlocking(converter, 2.3 - shift), new ConverterDeblocking(converter, 2.5 - shift));
    }

    /** Example 3's VSC2 with its whole grid-forming control as {@code gfm_vsc.dll}, blocked then deblocked by its order - told so through
     * its {@code CONVERTER_BLOCKED} input -, against the flat files' control in PSCAD Professional and against EMTP's same black box. */
    @Test
    void theWholeReferenceBlackBoxGridFormingControlRestartsAsItsWhiteModel() {
        compare("black-box-gfm-full-deblocked", () -> gridFormingBench("-full-blackbox"), () -> gridFormingBench(""), 2.9,
                shift -> deblocking("VSC2", shift), 2.3, 2.5, DEBLOCKED_STARTS, CONVERTER_MEASUREMENTS, DEBLOCKED);
    }

    /** The same, VSC2 whole as {@code gfm_converter.dll}. */
    @Test
    void theReferenceBlackBoxGridFormingConverterRestartsAsItsWhiteModel() {
        compare("black-box-gfm-converter-deblocked", () -> gridFormingBench("-converter-blackbox"), () -> gridFormingBench(""), 2.9,
                shift -> deblocking("VSC2", shift), 2.3, 2.5, DEBLOCKED_STARTS, CONVERTER_MEASUREMENTS, DEBLOCKED);
    }

    /** Example 2's converters as {@code gfl_vsc.dll}, their whole grid-following control, VSC1 blocked then deblocked by its order -
     * restarted from zero, its power ramped back -, against that control as the flat files give it. */
    @Test
    void theReferenceBlackBoxWholeConverterControlRestartsAsItsWhiteModel() {
        compare("black-box-gfl-all-deblocked", () -> vscBench("-all-blackbox"), () -> vscBench(""), 2.9,
                shift -> deblocking("VSC1", shift), 2.3, 2.5, DEBLOCKED_STARTS, CONVERTER_MEASUREMENTS, DEBLOCKED);
    }

    /** Example 2's converters as {@code gfl_vsc.dll}, VSC1 under an overcurrent protection of 2 pu restarting it once, tripped by a 10 ohm
     * fault on its pole from 2.5 to 2.55 s and restarted by it, against its white control alike. */
    @Test
    void theReferenceBlackBoxWholeConverterControlTripsAndRestartsAsItsWhiteModel() {
        compare("black-box-gfl-all-protected", () -> protectedVsc1(vscBench("-all-blackbox")), () -> protectedVsc1(vscBench("")), 3.4,
                shift -> List.of(new DcFault("FDC", "DC1P", 10.0, 2.5 - shift, 2.55 - shift)), 2.5, 2.6,
                new double[] {2.2, 2.4, 2.62, 2.7, 2.8, 3.0, 3.2, 3.36}, CONVERTER_MEASUREMENTS, DEBLOCKED);
    }

    /** Example 2's converters as {@code gfl_vsc.dll}, unprotected through a 1 ohm fault on VSC1's pole from 2.5 to 2.55 s, its DC voltage
     * down to 0.02 pu: each black box's EMF built back over its DC voltage floored as it divided by it (upstream's {@code
     * BlackBoxModels#MODULATION_DC_VOLTAGE_FLOOR_PU}) - over the DC voltage itself, the run diverged. Run 2026-12-06, 1 min 12: the bus
     * voltages 3.6e-5 and the means 3.0e-2 (VSC2's P just after the fault) off the white control; 1.6e-5 and 1.1e-3 off EMTP. */
    @Test
    void theReferenceBlackBoxWholeConverterControlRidesADeepDcFaultAsItsWhiteModel() {
        compare("black-box-gfl-all-dc-fault", () -> vscBench("-all-blackbox"), () -> vscBench(""), 3.2,
                shift -> List.of(new DcFault("FDC", "DC1P", 1.0, 2.5 - shift, 2.55 - shift)), 0.0, 0.0,
                new double[] {2.2, 2.4, 2.6, 2.62, 2.7, 2.8, 3.0, 3.16}, CONVERTER_MEASUREMENTS, DEBLOCKED);
    }

    /** {@code network} with VSC1 under an overcurrent protection of 2 pu restarting it once. */
    private static Network protectedVsc1(Network network) {
        network.getVoltageSourceConverter("VSC1").addExtension(VscProtectionModel.class,
                new OvercurrentProtection(2.0, 0.0, new AutomaticRestart(0.5, 0.02, 0.1, 1)));
        return network;
    }

    /**
     * Upstream's {@code avr_tgov1.dll} taking the run's reference steps on its deviation inputs ({@code 71a4d92a}), the white simplified
     * AVR and TGOV1 on their references: phase A of B2 faulted from 2.5 to 2.6 s, the voltage reference up 0.02 pu at 4.7 s, the power
     * reference up 0.05 pu at 5.2 s, run 7.2 s - EMTP's {@code EmtpBlackBoxTest} scenario 2.2 s later.
     */
    @Test
    void theReferenceBlackBoxAvrWithItsGovernorTakesTheReferenceStepsAsItsWhiteModels() {
        compare("black-box-avr-governor-steps", () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAndGovernor()),
                () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithAvrAndTgov1()), 7.2,
                shift -> List.of(new BusFault("FLTA", "B2", 'A', 2.5 - shift, 2.6 - shift, FaultClearing.AT_CURRENT_ZERO),
                        new VoltageReferenceStep("GEN", 4.7 - shift, 0.02), new PowerReferenceStep("GEN", 5.2 - shift, 0.05)), 0.0, 0.0,
                new double[] {2.4, 2.52, 2.65, 3.0, 4.6, 4.72, 4.9, 5.18, 5.22, 5.4, 6.0, 7.16}, List.of(), MACHINE_STEPS,
                new Machine("GEN_PMT", "control:GEN_PM", 0.0, 2e-6, 3e-4), new Machine("GEN_W", "control:GEN_DW", 1.0, 2.5e-7, 1e-4));
    }

    /** The converters' bus voltages, relative, and powers and DC voltages' means, pu: against the white control - the means as upstream's
     * ATP holds them, the black box's P and Q unfiltered, the white control's through its 1 ms lag -, then against EMTP. */
    private static final Tolerances DEBLOCKED = new Tolerances(5e-5, 3e-2, 1e-4, 5e-3);
    /** The machine's bus voltages, relative: against the white models, then against EMTP. */
    private static final Tolerances MACHINE_STEPS = new Tolerances(1e-5, 0.0, 2e-3, 0.0);

    /** Example 3 behind its converter transformers, VSC2 under its whole grid-forming control: as the flat files give it (no suffix), as
     * {@code gfm_vsc.dll} ({@code -full-blackbox}) or whole as {@code gfm_converter.dll} ({@code -converter-blackbox}). */
    private static Network gridFormingBench(String variant) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-infinite-buses-3-transformers" + variant, EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /** Example 2 behind its converter transformers, as the flat files give it (no suffix) or its two converters as {@code gfl_vsc.dll}
     * ({@code -all-blackbox}). */
    private static Network vscBench(String variant) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-infinite-buses-2-transformers" + variant, EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /**
     * {@code blackBoxNetwork} against {@code whiteNetwork} in PSCAD Professional, and against itself in EMTP, through {@code events} (given
     * PSCAD's times less a shift): B1A, B1B, B2A and the converters' {@code measurements} - recorded under the same name by the two solvers
     * - by 20 ms windows from each of {@code starts}, then the machine's {@code machines}. From {@code blockedFrom} to {@code blockedTo}, a
     * bridge left to its diodes, the black box is held to EMTP through its gap to the white control, PSCAD's against EMTP's.
     */
    private static void compare(String name, Supplier<Network> blackBoxNetwork, Supplier<Network> whiteNetwork, double seconds,
                                DoubleFunction<List<EmtEvent>> events, double blockedFrom, double blockedTo, double[] starts, List<String> measurements,
                                Tolerances tolerances, Machine... machines) {
        PscadSimulationSettings settings = new PscadSimulationSettings(TIME_STEP, seconds, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.ON_TIME_STEP);
        PscadProSimulation.PscadProRun blackBox = PscadProRuns.run(blackBoxNetwork.get(), Path.of("target", name), settings, events.apply(0.0),
                PscadProSettings.defaults());
        PscadProSimulation.PscadProRun white = PscadProRuns.run(whiteNetwork.get(), Path.of("target", name + "-white"), settings, events.apply(0.0),
                PscadProSettings.defaults());
        EmtpSimulationSettings emtpSettings = new EmtpSimulationSettings(TIME_STEP, seconds - SHIFT, FREQUENCY);
        EmtpOutput emtp = EmtpRunner.run(EmtpNetlists.write(blackBoxNetwork.get(), Path.of("target", "emtp", name + "-pro"), emtpSettings,
                events.apply(SHIFT)), EmtpSettings.defaults()).output();
        EmtpOutput emtpWhite = EmtpRunner.run(EmtpNetlists.write(whiteNetwork.get(), Path.of("target", "emtp", name + "-pro-white"), emtpSettings,
                events.apply(SHIFT)), EmtpSettings.defaults()).output();

        SoftAssertions softly = new SoftAssertions();
        PscadOutput pro = blackBox.output();
        for (double start : starts) {
            boolean inEmtp = start >= SHIFT + 0.1;
            boolean blocked = start + 0.02 > blockedFrom && start < blockedTo;
            for (String[] phase : new String[][] {{"B1", "A"}, {"B1", "B"}, {"B2", "A"}}) {
                char p = phase[1].charAt(0);
                double actual = pro.fundamentalPhasor(blackBox.project().circuit().voltageChannel(phase[0], p), FREQUENCY, start, start + 0.02).magnitude();
                double expected = white.output().fundamentalPhasor(white.project().circuit().voltageChannel(phase[0], p), FREQUENCY, start, start + 0.02)
                        .magnitude();
                String scope = EmtpNetlistWriter.voltageScope(phase[0], p);
                double other = !inEmtp ? Double.NaN : emtp.fundamentalPhasor(scope, FREQUENCY, start - SHIFT, start - SHIFT + 0.02).magnitude();
                double otherWhite = !inEmtp ? Double.NaN : emtpWhite.fundamentalPhasor(scope, FREQUENCY, start - SHIFT, start - SHIFT + 0.02).magnitude();
                // The black box's gap to the white control in PSCAD less EMTP's, relative.
                double gaps = actual / expected - other / otherWhite;
                System.out.printf(Locale.ROOT, "%s %s%s at %.2f s: PSCAD Pro black box %+.2e off its white model, %+.2e off EMTP's black box, gaps %+.2e%n",
                        name, phase[0], phase[1], start, actual / expected - 1.0, actual / other - 1.0, gaps);
                softly.assertThat(actual).as("%s%s at %s s, against the white model", phase[0], phase[1], start)
                        .isCloseTo(expected, within(tolerances.whiteVoltage() * expected));
                if (inEmtp && !blocked) {
                    softly.assertThat(actual).as("%s%s at %s s, against EMTP", phase[0], phase[1], start).isCloseTo(other, within(tolerances.emtpVoltage() * other));
                } else if (inEmtp) {
                    softly.assertThat(gaps).as("%s%s at %s s, its gap to the white control against EMTP's", phase[0], phase[1], start)
                            .isCloseTo(0.0, within(tolerances.whiteVoltage()));
                }
            }
            for (String measurement : measurements) {
                String scope = "control:" + measurement;
                hold(softly, name, measurement, pro.mean(measurement, start, start + 0.02), white.output().mean(measurement, start, start + 0.02),
                        !inEmtp ? Double.NaN : emtp.mean(scope, start - SHIFT, start - SHIFT + 0.02),
                        !inEmtp ? Double.NaN : emtpWhite.mean(scope, start - SHIFT, start - SHIFT + 0.02), blocked, start, tolerances.whiteMean(),
                        tolerances.emtpMean());
            }
            for (Machine machine : machines) {
                hold(softly, name, machine.channel(), pro.mean(machine.channel(), start, start + 0.02), white.output().mean(machine.channel(), start, start + 0.02),
                        !inEmtp ? Double.NaN : emtp.mean(machine.emtpScope(), start - SHIFT, start - SHIFT + 0.02) + machine.emtpOffset(),
                        !inEmtp ? Double.NaN : emtpWhite.mean(machine.emtpScope(), start - SHIFT, start - SHIFT + 0.02) + machine.emtpOffset(), false, start,
                        machine.white(), machine.emtp());
            }
        }
        softly.assertAll();
    }

    /** {@code actual}, PSCAD's black box, against {@code expected}, PSCAD's white control, and {@code other}, EMTP's black box - or, if
     * {@code blocked}, its gap to the white control against EMTP's, {@code other} less {@code otherWhite}. */
    private static void hold(SoftAssertions softly, String name, String signal, double actual, double expected, double other, double otherWhite,
                             boolean blocked, double start, double white, double emtp) {
        double gaps = actual - expected - (other - otherWhite);
        System.out.printf(Locale.ROOT, "%s %s at %.2f s: PSCAD Pro black box %.7f, %+.2e off its white model, %+.2e off EMTP's black box, gaps %+.2e%n",
                name, signal, start, actual, actual - expected, actual - other, gaps);
        softly.assertThat(actual).as("%s at %s s, against the white model", signal, start).isCloseTo(expected, within(white));
        if (!Double.isNaN(other) && !blocked) {
            softly.assertThat(actual).as("%s at %s s, against EMTP", signal, start).isCloseTo(other, within(emtp));
        } else if (!Double.isNaN(other)) {
            softly.assertThat(gaps).as("%s at %s s, its gap to the white control against EMTP's", signal, start).isCloseTo(0.0, within(emtp));
        }
    }

    /** A machine's signal PSCAD records on {@code channel} and EMTP on {@code emtpScope}, plus {@code emtpOffset}; held within {@code
     * white} to the white models, {@code emtp} to EMTP. */
    private record Machine(String channel, String emtpScope, double emtpOffset, double white, double emtp) {
    }

    /** The bus voltages' relative tolerances and the converters' means', against the white control, then against EMTP. */
    private record Tolerances(double whiteVoltage, double whiteMean, double emtpVoltage, double emtpMean) {
    }
}
