/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.SwitchOperation;
import com.powsybl.simuemt.extensions.transformer.TransformerSaturationCurve;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadOutput;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.pscad.PscadSwitching;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import com.supergrid.simuemt.pscadpro.PscadProSettings;
import com.supergrid.simuemt.pscadpro.PscadProSimulation;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.within;

/**
 * A transformer's saturable core in EMTP ({@link EmtpTransformerSaturations}) on upstream's bench {@code
 * createSaturableTransformerBehindOpenSwitch} ({@code 9c80dbe9}): T2B_3, 400/200 kV, 100 MVA, its leakage 0.05 pu, its core 1% of
 * magnetizing current, knee 1.2 pu, air core 0.1 pu, energized at no flux by SW closing at 0.2 s - phase A at its crest, B and C off it,
 * their flux driven past the knee. Run 0.3 s at 20 us as upstream's PSCAD Free run.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
class EmtpTransformerSaturationTest {

    private static final double FREQUENCY = 50.0;
    private static final double OMEGA = 2.0 * Math.PI * FREQUENCY;
    private static final double TIME_STEP = 20.0e-6;
    private static final double CLOSING = 0.2;
    private static final double RUN_END = 0.3;
    private static final List<EmtEvent> ENERGIZING = List.of(SwitchOperation.closing("SW", CLOSING));
    /** Winding 1's flux and current bases, Wb and A. */
    private static final double FLUX_BASE = Math.sqrt(2.0) * 400.0e3 / (Math.sqrt(3.0) * OMEGA);
    private static final double CURRENT_BASE = Math.sqrt(2.0) * 100.0e6 / (Math.sqrt(3.0) * 400.0e3);
    /** Half the leakage, pu: the middle of the T to winding 1's terminals, where PSCAD records the flux. */
    private static final double HALF_LEAKAGE = 0.025;
    private static final TransformerSaturationCurve CURVE = new TransformerSaturationCurve(ExampleNetworks.SATURABLE_MAGNETIZING_CURRENT,
            ExampleNetworks.SATURABLE_KNEE_VOLTAGE, ExampleNetworks.SATURABLE_AIR_CORE_REACTANCE);
    /** Upstream's PSCAD Free run's figures ({@code PscadFileWriterTest#writeRunsASaturableCoreOnEmtdcsPublishedCurve}): B's inrush, A, and
     * its flux at winding 1's terminals, pu. */
    private static final double PSCAD_FREE_INRUSH_B = 884.088;
    private static final double PSCAD_FREE_FLUX_B = 1.741;

    /**
     * Every sample of each phase's core on EMTDC's {@code TSAT21} curve - EMTP's piecewise-linear characteristic between its samples -,
     * and B's inrush and flux at winding 1's terminals as upstream's PSCAD Free run's. Kept in {@code target/emtp/saturation-energization}.
     *
     * <p>Run 2026-12-07: under the knee within 2e-5 pu of the curve, past it 1.9e-3 - its samples 0.01 pu of flux apart -, where upstream
     * holds PSCAD's within 6.6e-5 and 1.7e-2; B's inrush 882.50 A, PSCAD Free's 884.09, its flux 1.7401 pu, PSCAD Free's 1.741.
     */
    @Test
    @Tag("emtp")
    void aSaturableCoreEnergizedAtNoFluxRunsOnEmtdcsCurve() {
        EmtpOutput output = emtp("saturation-energization");
        SoftAssertions softly = new SoftAssertions();
        double underKnee = 0.0;
        double pastKnee = 0.0;
        for (char phase : new char[] {'a', 'b', 'c'}) {
            double[] flux = output.curves().get("phi:T2B_3_LM" + phase).toArray();
            double[] current = output.curves().get("ib:T2B_3_LM" + phase).toArray();
            for (int i = 0; i < flux.length; i++) {
                double fluxPu = flux[i] / FLUX_BASE;
                double error = current[i] / CURRENT_BASE - CURVE.current(fluxPu);
                if (Math.abs(fluxPu) < 1.05) {
                    underKnee = Math.max(underKnee, Math.abs(error));
                } else {
                    pastKnee = Math.max(pastKnee, Math.abs(error));
                }
            }
        }
        double inrush = output.peakAbsolute("ib:T2B_3_LMb", CLOSING - 0.01, RUN_END);
        double fluxB = terminalFluxPeak(output, 'b');
        System.out.printf(Locale.ROOT, "EMTP saturable core: under the knee within %.2e pu of the curve, past it %.2e; B's inrush %.3f A (PSCAD"
                + " Free %.3f), its flux %.4f pu (%.3f)%n", underKnee, pastKnee, inrush, PSCAD_FREE_INRUSH_B, fluxB, PSCAD_FREE_FLUX_B);
        softly.assertThat(underKnee).as("under the knee, pu").isLessThan(1.0e-4);
        softly.assertThat(pastKnee).as("past the knee, pu").isLessThan(5.0e-3);
        softly.assertThat(inrush).as("B's inrush, A: PSCAD Free's").isCloseTo(PSCAD_FREE_INRUSH_B, within(5.0e-3 * PSCAD_FREE_INRUSH_B));
        softly.assertThat(fluxB).as("B's flux at winding 1's terminals, pu: PSCAD Free's").isCloseTo(PSCAD_FREE_FLUX_B, within(2.0e-3));
        softly.assertAll();
    }

    /**
     * The same energization in PSCAD Professional, from rest as upstream runs a saturable core: each phase's core current and flux at
     * winding 1's terminals, their crests through the energization, EMTP's against PSCAD's. Kept in {@code
     * target/emtp/saturation-energization-pro} and {@code target/pscad/saturation-energization}.
     *
     * <p>Run 2026-12-07, 38 s the two: the core current's crests 2.037, 882.50 and 881.24 A against PSCAD's 2.046, 883.31 and 881.16 -
     * within 9e-4 of B's -, the flux's 1.0000, 1.7401 and 1.7393 pu against 1.0008, 1.7406 and 1.7393.
     */
    @Test
    @Tag("emtp")
    @Tag("pscad")
    void aSaturableCoreEnergizedRunsInEmtpAsInPscadProfessional() {
        EmtpOutput emtp = emtp("saturation-energization-pro");
        Network network = ExampleNetworks.withLoadFlow(ExampleNetworks.createSaturableTransformerBehindOpenSwitch());
        PscadOutput pscad = PscadProSimulation.run(network, Path.of("target", "pscad", "saturation-energization"), new PscadSimulationSettings(TIME_STEP,
                RUN_END, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.INTERPOLATED), ENERGIZING, PscadProSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (char phase : new char[] {'a', 'b', 'c'}) {
            String upper = String.valueOf(Character.toUpperCase(phase));
            double emtpCurrent = emtp.peakAbsolute("ib:T2B_3_LM" + phase, CLOSING - 0.01, RUN_END);
            double pscadCurrent = pscad.peakAbsolute("T2B_3_IM" + upper, CLOSING - 0.01, RUN_END);
            double emtpFlux = terminalFluxPeak(emtp, phase);
            double pscadFlux = pscad.peakAbsolute("T2B_3_FLX" + upper, CLOSING - 0.01, RUN_END) * 1.0e3 / FLUX_BASE;
            System.out.printf(Locale.ROOT, "%s: core current crest %.3f A (PSCAD %.3f), flux %.4f pu (PSCAD %.4f)%n", upper, emtpCurrent, pscadCurrent,
                    emtpFlux, pscadFlux);
            softly.assertThat(emtpCurrent).as("%s's core current crest, A: PSCAD's", upper).isCloseTo(pscadCurrent, within(5.0e-3 * Math.max(pscadCurrent, 10.0)));
            softly.assertThat(emtpFlux).as("%s's flux crest, pu: PSCAD's", upper).isCloseTo(pscadFlux, within(2.0e-3));
        }
        softly.assertAll();
    }

    private static EmtpOutput emtp(String name) {
        Network network = ExampleNetworks.withLoadFlow(ExampleNetworks.createSaturableTransformerBehindOpenSwitch());
        return EmtpRunner.run(EmtpNetlistWriter.write(network, Path.of("target", "emtp", name), new EmtpSimulationSettings(TIME_STEP, RUN_END, FREQUENCY),
                ENERGIZING), EmtpSettings.defaults()).output();
    }

    /** {@code phase}'s flux crest at winding 1's terminals, pu: the core's - the middle of the T's - plus the half leakage's. */
    private static double terminalFluxPeak(EmtpOutput output, char phase) {
        double[] flux = output.curves().get("phi:T2B_3_LM" + phase).toArray();
        double[] current = output.curves().get("ib:T2B_3_LM" + phase).toArray();
        double peak = 0.0;
        for (int i = 0; i < flux.length; i++) {
            peak = Math.max(peak, Math.abs(flux[i] / FLUX_BASE + HALF_LEAKAGE * current[i] / CURRENT_BASE));
        }
        return peak;
    }
}
