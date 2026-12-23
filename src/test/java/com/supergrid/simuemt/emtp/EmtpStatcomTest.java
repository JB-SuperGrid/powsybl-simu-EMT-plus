/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.FaultClearing;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadOutput;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.pscad.PscadSwitching;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import com.supergrid.simuemt.pscadpro.PscadProRuns;
import com.supergrid.simuemt.pscadpro.PscadProSettings;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Upstream's SVSMO3 STATCOM in EMTP ({@link EmtpStatcoms}), on upstream's two-bus bench ({@code
 * ExampleNetworks#createTwoBusNetworkWithSvsmo3}): written, alone at its load flow, through upstream's {@code StatcomComparisonTest} dip -
 * 1000 ohm on B2's three phases from 0.2 to 1.6 s - on its short-term rating, and against PSCAD Professional through that dip.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
class EmtpStatcomTest {

    private static final double TIME_STEP = 20.0e-6;
    private static final double FREQUENCY = 50.0;
    /** PSCAD's run from rest, the STATCOM let go at 2 s: its events 2.2 s later, as upstream's {@code PscadStatcomTest}. */
    private static final double PSCAD_SHIFT = 2.2;
    /** The voltage and its measurement, and upstream's PSCAD names of the same. */
    private static final List<String> RECORDED = List.of("VM", "VR");
    private static final List<String> PSCAD_RECORDED = List.of("SV", "SVR");

    private static Network bench() {
        return ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithSvsmo3());
    }

    private static List<EmtEvent> dip(double shift) {
        return List.of(new BusFault("F", "B2", "ABC", true, 1000.0, 0.2 + shift, 1.6 + shift, FaultClearing.AT_CURRENT_ZERO));
    }

    /** The STATCOM written on the WT4B's injector - its probes, meters, coupling and EMF, its PLL -, its regulator, rating and timer
     * recorded; every line within EMTP's 100 characters. */
    @Test
    void writesTheStatcomOnTheTurbinesInjector(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(bench(), tempDir, new EmtpSimulationSettings(TIME_STEP, 0.1, FREQUENCY)),
                StandardCharsets.ISO_8859_1);
        assertThat(lines).anyMatch(line -> line.startsWith("_cI;STATCOM_PRa;")).anyMatch(line -> line.startsWith("_cV;STATCOM_CVa;"))
                .anyMatch(line -> line.startsWith("_c_fu;STATCOM_TH;")).anyMatch(line -> line.startsWith("_c_fu;STATCOM_Ea;"))
                .anyMatch(line -> line.startsWith("_c_fu;STATCOM_VM;")).anyMatch(line -> line.startsWith("_c_fs;STATCOM_IT;"))
                .anyMatch(line -> line.startsWith("_c_fu;STATCOM_IR;")).anyMatch(line -> line.startsWith("_c_fu;STATCOM_XN;"))
                .noneMatch(line -> line.contains("STATCOM_BRK"));
        assertThat(lines).filteredOn(line -> !line.startsWith("!")).allMatch(line -> line.length() <= EmtpNetlistWriter.MAX_LINE);
    }

    /**
     * Alone, it holds the load flow's, upstream's figures: 1 pu, It 0.31279 pu of MBASE; through the dip, on the short-term rating, 1.5
     * pu, a second from its crossing of 1 pu, then on 1 pu, the rating back once cleared.
     */
    @Test
    @Tag("emtp")
    void ridesThroughADipOnItsShortTermRating() throws IOException {
        EmtpOutput rest = EmtpRunner.run(EmtpNetlists.write(bench(), Path.of("target", "emtp", "statcom-rest"),
                new EmtpSimulationSettings(TIME_STEP, 0.5, FREQUENCY)), EmtpSettings.defaults()).output();
        EmtpOutput dip = EmtpRunner.run(EmtpNetlists.write(bench(), Path.of("target", "emtp", "statcom-dip"),
                new EmtpSimulationSettings(TIME_STEP, 2.0, FREQUENCY), dip(0.0)), EmtpSettings.defaults()).output();
        double crossing = dip.firstTimeAbove("control:STATCOM_IT", 1.0, 0.2);
        double spent = dip.firstTimeBelow("control:STATCOM_IR", 1.25, 0.2);
        System.out.printf(Locale.ROOT, "STATCOM EMTP: rest It %.5f V %.6f; crossing %.5f spent %.5f short-term %.6f continuous %.6f back %.6f%n",
                rest.mean("control:STATCOM_IT", 0.4, 0.5), rest.mean("control:STATCOM_VM", 0.4, 0.5), crossing, spent,
                dip.mean("control:STATCOM_IT", 1.0, 1.3), dip.mean("control:STATCOM_IT", 1.45, 1.6), dip.mean("control:STATCOM_IR", 1.95, 2.0));
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(rest.mean("control:STATCOM_IT", 0.4, 0.5)).as("current at rest, pu of MBASE").isCloseTo(0.31279, within(3.0e-4));
        softly.assertThat(rest.mean("control:STATCOM_VM", 0.4, 0.5)).as("voltage at rest, pu").isCloseTo(1.0, within(1.0e-4));
        softly.assertThat(spent - crossing).as("the short-term rating's duration, s").isCloseTo(1.0, within(2.0e-3));
        softly.assertThat(dip.mean("control:STATCOM_IT", 1.0, 1.3)).as("current on the short-term rating").isCloseTo(1.5, within(1.0e-4));
        softly.assertThat(dip.mean("control:STATCOM_IT", 1.45, 1.6)).as("current on the continuous rating").isCloseTo(1.0, within(1.0e-4));
        softly.assertThat(dip.mean("control:STATCOM_IR", 1.95, 2.0)).as("the short-term rating back").isCloseTo(1.5, within(1.0e-6));
        softly.assertAll();
    }

    /**
     * The same dip against PSCAD Professional run live from rest, its events 2.2 s later. The voltage and its measurement on 20 ms means
     * from 0.1 to 2 s, but the 20 ms past each of the fault's edges and the short-term rating's end - the current's drop from 1.5 to 1
     * pu, 0.6 ms apart, weighing 9.6e-3 there -; the logic as upstream holds PSCAD Free to Kestrel: the crossing of 1 pu
     * and the short-term rating's duration within 2 ms of PSCAD's, the current on each rating, the rating back, the timer through the dip.
     * Kept in {@code target/emtp/statcom-dip-pscad} and {@code target/pscad/statcom-dip-pscad}.
     *
     * <p>Run 2026-12-23: before the fault, V within 1e-4 pu, It 4e-4 (PSCAD's own 5e-4 off the load flow, upstream's figure); through the
     * dip, V 2.3e-3 above PSCAD's at 0.6 s, 5.2e-3 at 1 s, 7.3e-3 at 1.32 s, as the machine slows. Both the steps' - first-order in it, the
     * machine's: EMTP's at 20, 10, 5 us 0.97243, 0.97138, 0.97085 pu at 1 s (0.96452, 0.96282, 0.96197 at 1.28 s), towards 0.9703 (0.9611),
     * Kestrel's within 4e-4 - upstream's PSCAD Free 3.2e-3 (3.6e-3) below Kestrel; EMTP above, PSCAD below. Hence 8e-3 on V. The current
     * follows: with no proportional gain, the regulator's integral on an error of some 2e-3 pu leaves the short-term limit for a while
     * around 0.8 s in EMTP (1.48 against 1.4977), so the current is held on its plateaus, not throughout.
     */
    @Test
    @Tag("emtp")
    @Tag("pscad")
    void ridesThroughTheDipAsInPscadProfessional() throws IOException {
        EmtpOutput emtp = EmtpRunner.run(EmtpNetlists.write(bench(), Path.of("target", "emtp", "statcom-dip-pscad"),
                new EmtpSimulationSettings(TIME_STEP, 2.0, FREQUENCY), dip(0.0)), EmtpSettings.defaults()).output();
        PscadOutput pscad = PscadProRuns.run(bench(), Path.of("target", "pscad", "statcom-dip-pscad"), new PscadSimulationSettings(TIME_STEP,
                2.0 + PSCAD_SHIFT, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.INTERPOLATED), dip(PSCAD_SHIFT), PscadProSettings.defaults()).output();
        double spentEdge = emtp.firstTimeBelow("control:STATCOM_IR", 1.25, 0.2);
        double window = 0.02;
        double[] worst = new double[2];
        double[] when = new double[2];
        for (double t = 0.1; t + window <= 2.0 + 1.0e-9; t += window) {
            double start = t;
            if (List.of(0.2, 1.6, spentEdge).stream().anyMatch(edge -> start + window > edge && start < edge + window)) {
                continue;
            }
            for (int k = 0; k < 2; k++) {
                double gap = Math.abs(emtp.mean("control:STATCOM_" + RECORDED.get(k), t, t + window)
                        - pscad.mean("STATCOM_" + PSCAD_RECORDED.get(k), t + PSCAD_SHIFT, t + window + PSCAD_SHIFT));
                if (gap > worst[k]) {
                    worst[k] = gap;
                    when[k] = t;
                }
            }
        }
        double crossing = emtp.firstTimeAbove("control:STATCOM_IT", 1.0, 0.2);
        double spent = emtp.firstTimeBelow("control:STATCOM_IR", 1.25, 0.2);
        double pscadCrossing = pscad.firstTimeAbove("STATCOM_SIT", 1.0, 0.2 + PSCAD_SHIFT) - PSCAD_SHIFT;
        double pscadSpent = pscad.firstTimeBelow("STATCOM_SIR", 1.25, 0.2 + PSCAD_SHIFT) - PSCAD_SHIFT;
        System.out.printf(Locale.ROOT, "statcom-dip-pscad: V within %.2e of PSCAD's (at %.2f s), its measurement %.2e (at %.2f s); crossing %.5f"
                + " against %.5f, short-term rating %.5f s against %.5f; It before the fault %.5f against %.5f%n", worst[0], when[0], worst[1], when[1],
                crossing, pscadCrossing, spent - crossing, pscadSpent - pscadCrossing, emtp.mean("control:STATCOM_IT", 0.16, 0.18),
                pscad.mean("STATCOM_SIT", 0.16 + PSCAD_SHIFT, 0.18 + PSCAD_SHIFT));
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(worst[0]).as("V against PSCAD's").isCloseTo(0.0, within(8.0e-3));
        softly.assertThat(worst[1]).as("its measurement against PSCAD's").isCloseTo(0.0, within(8.0e-3));
        softly.assertThat(emtp.mean("control:STATCOM_IT", 0.16, 0.18)).as("It before the fault against PSCAD's")
                .isCloseTo(pscad.mean("STATCOM_SIT", 0.16 + PSCAD_SHIFT, 0.18 + PSCAD_SHIFT), within(1.0e-3));
        softly.assertThat(crossing).as("the crossing of 1 pu against PSCAD's, s").isCloseTo(pscadCrossing, within(2.0e-3));
        softly.assertThat(spent - crossing).as("the short-term rating's duration against PSCAD's, s").isCloseTo(pscadSpent - pscadCrossing, within(2.0e-3));
        for (double[] plateau : new double[][] {{1.0, 1.3}, {1.45, 1.6}}) {
            softly.assertThat(emtp.mean("control:STATCOM_IT", plateau[0], plateau[1])).as("It from %.2f s against PSCAD's", plateau[0])
                    .isCloseTo(pscad.mean("STATCOM_SIT", plateau[0] + PSCAD_SHIFT, plateau[1] + PSCAD_SHIFT), within(1.0e-4));
        }
        softly.assertThat(emtp.mean("control:STATCOM_TU", 0.5, 1.3)).as("the timer through the dip against PSCAD's")
                .isCloseTo(pscad.mean("STATCOM_STAU", 0.5 + PSCAD_SHIFT, 1.3 + PSCAD_SHIFT), within(2.0e-3));
        softly.assertThat(emtp.mean("control:STATCOM_IR", 1.95, 2.0)).as("the short-term rating back, as PSCAD's")
                .isCloseTo(pscad.mean("STATCOM_SIR", 1.95 + PSCAD_SHIFT, 2.0 + PSCAD_SHIFT), within(1.0e-6));
        softly.assertAll();
    }
}
