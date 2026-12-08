/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.ThreeSides;
import com.powsybl.iidm.network.TwoWindingsTransformer;
import com.powsybl.iidm.network.extensions.TwoWindingsTransformerFortescueAdder;
import com.powsybl.iidm.network.extensions.TwoWindingsTransformerPhaseAngleClockAdder;
import com.powsybl.iidm.network.extensions.WindingConnectionType;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.LegOperation;
import com.powsybl.simuemt.extensions.event.SwitchOperation;
import com.powsybl.simuemt.extensions.output.AbstractTimeStepTable;
import com.powsybl.simuemt.extensions.output.Crest;
import com.powsybl.simuemt.extensions.transformer.TransformerSaturationCurve;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadOutput;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.pscad.PscadSwitching;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import com.powsybl.timeseries.DoubleTimeSeries;
import com.powsybl.timeseries.TimeSeriesIndex;
import com.supergrid.simuemt.pscadpro.PscadProSettings;
import com.supergrid.simuemt.pscadpro.PscadProSimulation;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
    /** The three-winding bench's energizing: leg 1 of T2B_3_4, open in the load flow, closed at 0.2 s. */
    private static final List<EmtEvent> LEG_ENERGIZING = List.of(LegOperation.closing("T2B_3_4", ThreeSides.ONE, CLOSING));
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
        againstPscadProfessional("saturation-energization", bench(), FLUX_BASE, CURRENT_BASE);
    }

    /**
     * The bench's transformer Dyn11 (powsybl's {@code TwoWindingsTransformerFortescue}, free fluxes: a bank of single-phase units), its
     * delta winding 1 at 400 kV a unit, its saturable core across it, energized by SW closing at 0.2 s: each unit's core current and flux
     * at winding 1's terminals, their crests, EMTP's against PSCAD Professional's - upstream's PSCAD writer saturating a connected bank
     * since {@code 13489c9b}. Kept in {@code target/emtp/saturation-energization-dyn11-pro} and {@code
     * target/pscad/saturation-energization-dyn11}.
     *
     * <p>Run 2026-12-07: B, past the knee, 646.76 A against PSCAD's 647.05, its flux 1.8858 pu against 1.8861; A and C 230.71 and 233.14 A
     * against 229.17 and 234.79 - 2.6e-3 of B's -, their flux within 1.7e-3 pu.
     */
    @Test
    @Tag("emtp")
    @Tag("pscad")
    void aSaturableDeltaCoreEnergizedRunsInEmtpAsInPscadProfessional() {
        againstPscadProfessional("saturation-energization-dyn11", dyn11Bench(), Math.sqrt(2.0) * 400.0e3 / OMEGA,
                Math.sqrt(2.0) * 100.0e6 / 3.0 / 400.0e3);
    }

    /**
     * EMTP against upstream's PSCAD Free run of the bench ({@code simuemt-test-resources}' {@code saturation-energization/}, its {@code
     * 13489c9b}), as upstream holds ATP to it: B2B's and B3's phase voltages sample by sample through the 0.1 s after the closing - but its
     * first millisecond, EMTP's switch closing a step after PSCAD's interpolated one -, phase A, never past the knee, within 2e-4 of its
     * crest, B and C, their flux through the knee twice a cycle, within 3e-2; B3's crests one by one within 2e-4.
     * Kept in {@code target/emtp/saturation-energization-free}.
     *
     * <p>Run 2026-12-07: phase A within 2.4e-5 of its crest at B2B (8 V), 4.6e-5 at B3; B and C within 1.3e-2 at B2B and 2.1e-2 at B3,
     * at their knee crossings - ATP's 2.2% and 3.1%; B3's crests within 4.6e-5. In the step after the closing, 1e-2 at B2B and 2e-1 at
     * B3, a step late.
     */
    @Test
    @Tag("emtp")
    void aSaturableCoreEnergizedRunsInEmtpAsInUpstreamsPscadFreeRun(@TempDir Path tempDir) throws IOException {
        EmtpOutput emtp = emtp("saturation-energization-free", bench());
        PscadOutput pscad = PscadOutput.read(ExampleNetworks.extractPscadRun("/saturation-energization", "two_bus", tempDir.resolve("pscad")), "two_bus");
        againstPscad(emtp, pscad, "PSCAD Free", List.of("B2B", "B3"), "B3", 2.0e-4, 3.0e-2, 2.0e-4);
    }

    /**
     * A three-winding transformer's saturable core ({@link EmtpTransformerSaturations}, on each unit's star point), on upstream's bench
     * {@code createSaturableThreeWindingTransformerBehindOpenLeg} ({@code 35b7a1a9}): T2B_3_4, 400/200/20 kV, 100 MVA, its core on
     * EMTDC's curve at the star bus, energized at no flux by its leg 1 closing at 0.2 s. EMTP against upstream's PSCAD Free run of it
     * ({@code saturation-energization-3w/}) as {@link #aSaturableCoreEnergizedRunsInEmtpAsInUpstreamsPscadFreeRun}: B3, and B4, the
     * unloaded tertiary - upstream holds Xyce within 1.8e-2 there, ATP 7.9e-2. Kept in {@code target/emtp/saturation-energization-3w-free}.
     *
     * <p>Run 2026-12-08: phase A within 4.3e-5 of its crest at B3, 5.8e-5 at B4; B and C within 1.9e-2 at B3 (3.1 kV) and 2.5e-2 at B4
     * (0.4 kV), at their knee crossings; B3's crests within 4.4e-5.
     */
    @Test
    @Tag("emtp")
    void aThreeWindingSaturableCoreEnergizedRunsInEmtpAsInUpstreamsPscadFreeRun(@TempDir Path tempDir) throws IOException {
        EmtpOutput emtp = emtp("saturation-energization-3w-free", threeWindingBench(), LEG_ENERGIZING);
        PscadOutput pscad = PscadOutput.read(ExampleNetworks.extractPscadRun("/saturation-energization-3w", "two_bus", tempDir.resolve("pscad")),
                "two_bus");
        againstPscad(emtp, pscad, "PSCAD Free", List.of("B3", "B4"), "B3", 2.0e-4, 3.0e-2, 2.0e-4);
    }

    /**
     * {@link #aThreeWindingSaturableCoreEnergizedRunsInEmtpAsInUpstreamsPscadFreeRun}'s bench in PSCAD Professional, EMTDC's non-linear
     * three-winding unit, against EMTP likewise. Kept in {@code target/emtp/saturation-energization-3w-pro} and {@code
     * target/pscad/saturation-energization-3w}.
     *
     * <p>Run 2026-12-08: PSCAD Free's figures to the digit - EMTDC's same unit and curve.
     */
    @Test
    @Tag("emtp")
    @Tag("pscad")
    void aThreeWindingSaturableCoreEnergizedRunsInEmtpAsInPscadProfessional() {
        Network network = threeWindingBench();
        EmtpOutput emtp = emtp("saturation-energization-3w-pro", network, LEG_ENERGIZING);
        PscadOutput pscad = PscadProSimulation.run(network, Path.of("target", "pscad", "saturation-energization-3w"), new PscadSimulationSettings(TIME_STEP,
                RUN_END, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.INTERPOLATED), LEG_ENERGIZING, PscadProSettings.defaults()).output();
        againstPscad(emtp, pscad, "PSCAD Professional", List.of("B3", "B4"), "B3", 2.0e-4, 3.0e-2, 2.0e-4);
    }

    /**
     * The saturable core under the load flow's voltage, upstream's bench its switch closed: EMTP from its own steady state, PSCAD
     * Professional restarted from the load flow ({@code PscadProSimulation#runFromSteadyState}, its {@code TSAT2} storage patched since
     * upstream's {@code e198de6c}). Then phase A of B2 faulted from 0.1 to 0.15 s: cleared, the flux left off centre drives the cores
     * past the knee. B2's - B2B's, the switch closed - and B3's phase voltages sample by sample, from the first millisecond to the last before
     * the fault and from the first after its current's zero, at 0.1598 s, to the end, and each core's current crest through the recovery, EMTP's against PSCAD's. Kept in {@code
     * target/emtp/saturation-steady-state} and {@code target/pscad/saturation-steady-state}.
     *
     * <p>Run 2026-12-08: the voltages within 3.9e-5 of their crest in the steady state, 1.0e-4 after the fault (B3's phase A); the core
     * currents' crests 2.03 A, within 0.35% of PSCAD's in the steady state, A's 3.72 A after the fault against PSCAD's 3.62 - 2.7%, the
     * core just past its knee. PSCAD's restart needed upstream's snapshot to give the fault's breakers to the fault, not to the core
     * (its {@code pscad-restart-saturable-core-beside-switches}).
     */
    @Test
    @Tag("emtp")
    @Tag("pscad")
    void aSaturableCoreUnderTheLoadFlowsVoltageRunsInEmtpAsInPscadProfessional() {
        Network network = ExampleNetworks.createSaturableTransformerBehindOpenSwitch();
        network.getSwitch("SW").setOpen(false);
        ExampleNetworks.withLoadFlow(network);
        double runEnd = STEADY_FAULT_CLEARED + 0.1;
        List<EmtEvent> fault = List.of(new BusFault("F", "B2", 'A', STEADY_FAULT, STEADY_FAULT_CLEARED));
        String name = "saturation-steady-state";
        EmtpOutput emtp = EmtpRunner.run(EmtpNetlistWriter.write(network, Path.of("target", "emtp", name), new EmtpSimulationSettings(TIME_STEP,
                runEnd, FREQUENCY), fault), EmtpSettings.defaults()).output();
        PscadOutput pscad = PscadProSimulation.runFromSteadyState(network, Path.of("target", "pscad", name), new PscadSimulationSettings(TIME_STEP,
                runEnd, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.INTERPOLATED), fault, PscadProSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (String bus : List.of("B2", "B3")) {
            for (char phase : new char[] {'A', 'B', 'C'}) {
                String pscadColumn = "V_" + bus + "_" + phase;
                double crest = pscad.peakAbsolute(pscadColumn, 0.0, STEADY_FAULT);
                double steady = gap(emtp, pscad, EmtpNetlistWriter.voltageScope(bus, phase), pscadColumn, 1.0e-3, STEADY_FAULT - 1.0e-3) / crest;
                double recovery = gap(emtp, pscad, EmtpNetlistWriter.voltageScope(bus, phase), pscadColumn, STEADY_FAULT_LET_GO + 1.0e-3, runEnd) / crest;
                System.out.printf(Locale.ROOT, "%s%c: EMTP within %.2e of PSCAD Professional's crest in the steady state, %.2e after the fault%n",
                        bus, phase, steady, recovery);
                softly.assertThat(steady).as("%s%s in the steady state, per unit of its crest", bus, phase).isLessThan(STEADY_GAP);
                softly.assertThat(recovery).as("%s%s after the fault, per unit of its crest", bus, phase).isLessThan(RECOVERY_GAP);
            }
        }
        double largest = 0.0;
        for (char phase : new char[] {'A', 'B', 'C'}) {
            largest = Math.max(largest, pscad.peakAbsolute("T2B_3_IM" + phase, STEADY_FAULT_CLEARED, runEnd));
        }
        for (char phase : new char[] {'a', 'b', 'c'}) {
            String upper = String.valueOf(Character.toUpperCase(phase));
            double emtpSteady = emtp.peakAbsolute("ib:T2B_3_LM" + phase, 0.05, STEADY_FAULT);
            double pscadSteady = pscad.peakAbsolute("T2B_3_IM" + upper, 0.05, STEADY_FAULT);
            double emtpCurrent = emtp.peakAbsolute("ib:T2B_3_LM" + phase, STEADY_FAULT_CLEARED, runEnd);
            double pscadCurrent = pscad.peakAbsolute("T2B_3_IM" + upper, STEADY_FAULT_CLEARED, runEnd);
            System.out.printf(Locale.ROOT, "%s: core current crest %.3f A in the steady state (PSCAD %.3f), %.3f A after the fault (PSCAD %.3f)%n",
                    upper, emtpSteady, pscadSteady, emtpCurrent, pscadCurrent);
            softly.assertThat(emtpSteady).as("%s's core current crest in the steady state, A: PSCAD's", upper)
                    .isCloseTo(pscadSteady, within(STEADY_CURRENT_GAP * pscadSteady));
            softly.assertThat(emtpCurrent).as("%s's core current crest after the fault, A: PSCAD's", upper)
                    .isCloseTo(pscadCurrent, within(RECOVERY_CURRENT_GAP * largest));
        }
        softly.assertAll();
    }

    private static final double STEADY_FAULT = 0.1;
    private static final double STEADY_FAULT_CLEARED = 0.15;
    /** When both let the fault go, at its current's first zero after the order - EMTP a step after PSCAD's interpolated one. */
    private static final double STEADY_FAULT_LET_GO = 0.1598;
    private static final double STEADY_GAP = 1.0e-4;
    private static final double RECOVERY_GAP = 3.0e-4;
    private static final double STEADY_CURRENT_GAP = 1.0e-2;
    private static final double RECOVERY_CURRENT_GAP = 4.0e-2;

    /** The largest gap between {@code emtp}'s {@code emtpColumn} and {@code pscad}'s {@code pscadColumn} at PSCAD's samples from {@code
     * from} to {@code to} s. */
    private static double gap(EmtpOutput emtp, PscadOutput pscad, String emtpColumn, String pscadColumn, double from, double to) {
        Map<Long, Double> emtpSamples = samples(emtp, emtpColumn);
        double gap = 0.0;
        for (Map.Entry<Long, Double> sample : samples(pscad, pscadColumn).entrySet()) {
            Double emtpValue = emtpSamples.get(sample.getKey());
            double t = sample.getKey() * 1.0e-6;
            if (emtpValue != null && t >= from && t <= to) {
                gap = Math.max(gap, Math.abs(emtpValue - sample.getValue()));
            }
        }
        return gap;
    }

    /** {@code emtp}'s phase voltages at {@code buses} against {@code pscad}'s ({@code edition}), sample by sample through the 0.1 s after
     * the closing but its first millisecond: phase A within {@code unsaturatedGap} of its crest, B and C within {@code saturatedGap};
     * {@code crestBus}'s crests one by one within {@code crestGap} - a loaded bus's, an unloaded winding's ringing at the knee making
     * local tops of its own. */
    private static void againstPscad(EmtpOutput emtp, PscadOutput pscad, String edition, List<String> buses, String crestBus,
                                     double unsaturatedGap, double saturatedGap, double crestGap) {
        SoftAssertions softly = new SoftAssertions();
        for (String bus : buses) {
            for (char phase : new char[] {'A', 'B', 'C'}) {
                String pscadColumn = "V_" + bus + "_" + phase;
                Map<Long, Double> emtpSamples = samples(emtp, EmtpNetlistWriter.voltageScope(bus, phase));
                double gap = 0.0;
                for (Map.Entry<Long, Double> sample : samples(pscad, pscadColumn).entrySet()) {
                    Double emtpValue = emtpSamples.get(sample.getKey());
                    if (emtpValue != null && sample.getKey() * 1.0e-6 >= CLOSING + 1.0e-3 && sample.getKey() * 1.0e-6 <= CLOSING + 0.1) {
                        gap = Math.max(gap, Math.abs(emtpValue - sample.getValue()));
                    }
                }
                double crest = pscad.peakAbsolute(pscadColumn, CLOSING, RUN_END);
                System.out.printf(Locale.ROOT, "%s%c: EMTP within %.3f kV of %s, %.2e of its crest%n", bus, phase, gap * 1.0e-3, edition, gap / crest);
                softly.assertThat(gap / crest).as("%s%s against %s, per unit of its crest", bus, phase, edition)
                        .isLessThan(phase == 'A' ? unsaturatedGap : saturatedGap);
            }
        }
        String last = crestBus;
        for (char phase : new char[] {'A', 'B', 'C'}) {
            List<Crest> emtpCrests = emtp.crests(EmtpNetlistWriter.voltageScope(last, phase), CLOSING + 0.002, RUN_END - 0.002);
            List<Crest> pscadCrests = pscad.crests("V_" + last + "_" + phase, CLOSING + 0.002, RUN_END - 0.002);
            softly.assertThat(emtpCrests).as("%s%s's crests", last, phase).hasSameSizeAs(pscadCrests);
            double worst = 0.0;
            for (int k = 0; k < Math.min(emtpCrests.size(), pscadCrests.size()); k++) {
                double pscadCrest = pscadCrests.get(k).magnitude();
                worst = Math.max(worst, Math.abs(emtpCrests.get(k).magnitude() - pscadCrest) / Math.abs(pscadCrest));
            }
            System.out.printf(Locale.ROOT, "%s%c's crests: EMTP within %.2e of %s's%n", last, phase, worst, edition);
            softly.assertThat(worst).as("%s%s's crests against %s's", last, phase, edition).isLessThan(crestGap);
        }
        softly.assertAll();
    }

    /** {@code network} energized in EMTP and in PSCAD Professional, from rest as upstream runs a saturable core, in {@code name}: each
     * unit's core current and flux at winding 1's terminals on that winding's bases {@code fluxBase} and {@code currentBase}, their crests,
     * EMTP's against PSCAD's: the currents within 5e-3 of the largest, the fluxes within 2e-3 pu. */
    private static void againstPscadProfessional(String name, Network network, double fluxBase, double currentBase) {
        EmtpOutput emtp = emtp(name + "-pro", network);
        PscadOutput pscad = PscadProSimulation.run(network, Path.of("target", "pscad", name), new PscadSimulationSettings(TIME_STEP,
                RUN_END, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.INTERPOLATED), ENERGIZING, PscadProSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        double largest = 0.0;
        for (char phase : new char[] {'A', 'B', 'C'}) {
            largest = Math.max(largest, pscad.peakAbsolute("T2B_3_IM" + phase, CLOSING - 0.01, RUN_END));
        }
        for (char phase : new char[] {'a', 'b', 'c'}) {
            String upper = String.valueOf(Character.toUpperCase(phase));
            double emtpCurrent = emtp.peakAbsolute("ib:T2B_3_LM" + phase, CLOSING - 0.01, RUN_END);
            double pscadCurrent = pscad.peakAbsolute("T2B_3_IM" + upper, CLOSING - 0.01, RUN_END);
            double emtpFlux = terminalFluxPeak(emtp, phase, fluxBase, currentBase);
            double pscadFlux = pscad.peakAbsolute("T2B_3_FLX" + upper, CLOSING - 0.01, RUN_END) * 1.0e3 / fluxBase;
            System.out.printf(Locale.ROOT, "%s %s: core current crest %.3f A (PSCAD %.3f), flux %.4f pu (PSCAD %.4f)%n", name, upper, emtpCurrent,
                    pscadCurrent, emtpFlux, pscadFlux);
            softly.assertThat(emtpCurrent).as("%s's core current crest, A: PSCAD's", upper).isCloseTo(pscadCurrent, within(5.0e-3 * largest));
            softly.assertThat(emtpFlux).as("%s's flux crest, pu: PSCAD's", upper).isCloseTo(pscadFlux, within(2.0e-3));
        }
        softly.assertAll();
    }

    private static EmtpOutput emtp(String name) {
        return emtp(name, bench());
    }

    private static EmtpOutput emtp(String name, Network network) {
        return emtp(name, network, ENERGIZING);
    }

    private static EmtpOutput emtp(String name, Network network, List<EmtEvent> events) {
        return EmtpRunner.run(EmtpNetlistWriter.write(network, Path.of("target", "emtp", name), new EmtpSimulationSettings(TIME_STEP, RUN_END, FREQUENCY),
                events), EmtpSettings.defaults()).output();
    }

    private static Network threeWindingBench() {
        return ExampleNetworks.withLoadFlow(ExampleNetworks.createSaturableThreeWindingTransformerBehindOpenLeg());
    }

    private static Network bench() {
        return ExampleNetworks.withLoadFlow(ExampleNetworks.createSaturableTransformerBehindOpenSwitch());
    }

    /** {@link #bench()}, its transformer Dyn11, a bank of single-phase units. */
    static Network dyn11Bench() {
        Network network = ExampleNetworks.createSaturableTransformerBehindOpenSwitch();
        TwoWindingsTransformer transformer = network.getTwoWindingsTransformer("T2B_3");
        transformer.newExtension(TwoWindingsTransformerFortescueAdder.class).withFreeFluxes(true).withConnectionType1(WindingConnectionType.DELTA)
                .withConnectionType2(WindingConnectionType.Y_GROUNDED).add();
        transformer.newExtension(TwoWindingsTransformerPhaseAngleClockAdder.class).withPhaseAngleClock(11).add();
        return ExampleNetworks.withLoadFlow(network);
    }

    /** {@code column}'s samples in {@code table}, by the microsecond they are taken at. */
    private static Map<Long, Double> samples(AbstractTimeStepTable table, String column) {
        DoubleTimeSeries series = table.curves().get(column);
        double[] values = series.toArray();
        TimeSeriesIndex index = series.getMetadata().getIndex();
        Map<Long, Double> samples = new LinkedHashMap<>();
        for (int i = 0; i < values.length; i++) {
            Instant instant = index.getInstantAt(i);
            samples.put(Math.round(instant.getEpochSecond() * 1.0e6 + instant.getNano() * 1.0e-3), values[i]);
        }
        return samples;
    }

    /** {@code phase}'s flux crest at winding 1's terminals, pu: the core's - the middle of the T's - plus the half leakage's. */
    private static double terminalFluxPeak(EmtpOutput output, char phase) {
        return terminalFluxPeak(output, phase, FLUX_BASE, CURRENT_BASE);
    }

    /** {@link #terminalFluxPeak(EmtpOutput, char)} on winding 1's bases {@code fluxBase} and {@code currentBase}. */
    private static double terminalFluxPeak(EmtpOutput output, char phase, double fluxBase, double currentBase) {
        double[] flux = output.curves().get("phi:T2B_3_LM" + phase).toArray();
        double[] current = output.curves().get("ib:T2B_3_LM" + phase).toArray();
        double peak = 0.0;
        for (int i = 0; i < flux.length; i++) {
            peak = Math.max(peak, Math.abs(flux[i] / fluxBase + HALF_LEAKAGE * current[i] / currentBase));
        }
        return peak;
    }
}
