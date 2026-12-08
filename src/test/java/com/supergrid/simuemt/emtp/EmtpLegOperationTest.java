/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.ThreeSides;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.LegOperation;
import com.powsybl.simuemt.extensions.output.AbstractTimeStepTable;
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

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A three-winding transformer's leg operated in EMTP ({@link LegOperation}: a breaker between its bus and a node of its own, its closed
 * resistance then a switch per interval it is closed for) against PSCAD Professional, restarted from the load flow ({@code
 * PscadProSimulation#runFromSteadyState}), on upstream's {@code createThreeBusNetworkWithThreeWindingsTransformerOpenAtLegThree}: T2_3_4,
 * 400/200/20 kV, its leg 3 onto B4 and its load. Each bus's phase voltages sample by sample, against PSCAD's crest, but for the
 * millisecond after each switching - EMTP switches a step after PSCAD's interpolated breaker, and at a current's zero its own.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
class EmtpLegOperationTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    private static final List<String> BUSES = List.of("B2", "B3", "B4");
    /** Each bus's phase voltages against PSCAD's, per unit of its crest: run 2026-12-08 within 4.8e-6. */
    private static final double LEG_TOLERANCE = 2.0e-5;

    /**
     * Upstream's case ({@code leg-t2_3_4-three-close-0.2}, its {@code allThreeBackendsCloseAThreeWindingTransformerLegAlike}): leg 3,
     * open in the load flow, closed at 0.2 s onto B4, dead until then. Kept in {@code target/emtp/leg-closing} and {@code
     * target/pscad/leg-closing}.
     *
     * <p>Run 2026-12-08: B4 dead before in both, 16.28 kV after; every bus within 1.8e-7 of PSCAD's crest.
     */
    @Test
    @Tag("emtp")
    @Tag("pscad")
    void aLegLeftOpenClosedRunsInEmtpAsInPscadProfessional() {
        Network network = ExampleNetworks.withLoadFlow(ExampleNetworks.createThreeBusNetworkWithThreeWindingsTransformerOpenAtLegThree());
        compare("leg-closing", network, List.of(LegOperation.closing("T2_3_4", ThreeSides.THREE, 0.2)), 0.35, List.of(0.2), LEG_TOLERANCE);
    }

    /**
     * The same bench, leg 3 closed in the load flow: opened at 0.2 s, letting go at its current's first zero, and reclosed at 0.3 s. Kept
     * in {@code target/emtp/leg-reclosing} and {@code target/pscad/leg-reclosing}.
     *
     * <p>Run 2026-12-08: B4 dead from the opening's current zero to the reclosing in both; every bus within 4.8e-6 of PSCAD's crest.
     */
    @Test
    @Tag("emtp")
    @Tag("pscad")
    void aLegOpenedAndReclosedRunsInEmtpAsInPscadProfessional() {
        Network network = ExampleNetworks.createThreeBusNetworkWithThreeWindingsTransformerOpenAtLegThree();
        network.getThreeWindingsTransformer("T2_3_4").getLeg3().getTerminal().connect();
        ExampleNetworks.withLoadFlow(network);
        compare("leg-reclosing", network, List.of(LegOperation.opening("T2_3_4", ThreeSides.THREE, 0.2),
                LegOperation.closing("T2_3_4", ThreeSides.THREE, 0.3)), 0.45, List.of(0.2, 0.3), LEG_TOLERANCE);
    }

    /** {@code network} through {@code events} in EMTP and in PSCAD Professional, in {@code name}, to {@code runEnd}: each bus's phase
     * voltages within {@code tolerance} of PSCAD's crest at every sample but in the 10 ms after each of {@code switchings} - a current's
     * zero to wait for. */
    private static void compare(String name, Network network, List<EmtEvent> events, double runEnd, List<Double> switchings, double tolerance) {
        EmtpOutput emtp = EmtpRunner.run(EmtpNetlistWriter.write(network, Path.of("target", "emtp", name), new EmtpSimulationSettings(TIME_STEP,
                runEnd, FREQUENCY), events), EmtpSettings.defaults()).output();
        PscadOutput pscad = PscadProSimulation.runFromSteadyState(network, Path.of("target", "pscad", name), new PscadSimulationSettings(TIME_STEP,
                runEnd, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.INTERPOLATED), events, PscadProSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (String bus : BUSES) {
            for (char phase : new char[] {'A', 'B', 'C'}) {
                String pscadColumn = "V_" + bus + "_" + phase;
                double crest = pscad.peakAbsolute(pscadColumn, 0.0, runEnd);
                Map<Long, Double> emtpSamples = samples(emtp, EmtpNetlistWriter.voltageScope(bus, phase));
                double gap = 0.0;
                for (Map.Entry<Long, Double> sample : samples(pscad, pscadColumn).entrySet()) {
                    double t = sample.getKey() * 1.0e-6;
                    Double emtpValue = emtpSamples.get(sample.getKey());
                    if (emtpValue != null && t >= 1.0e-3 && switchings.stream().noneMatch(s -> t > s - 1.0e-9 && t < s + 0.01)) {
                        gap = Math.max(gap, Math.abs(emtpValue - sample.getValue()));
                    }
                }
                System.out.printf(Locale.ROOT, "%s %s%c: EMTP within %.2e of PSCAD Professional's crest (%.1f kV)%n", name, bus, phase, gap / crest,
                        crest * 1.0e-3);
                softly.assertThat(gap / crest).as("%s %s%s against PSCAD Professional, per unit of its crest", name, bus, phase).isLessThan(tolerance);
            }
        }
        softly.assertAll();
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
}
