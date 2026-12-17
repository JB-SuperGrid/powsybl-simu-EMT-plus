/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.pscadpro;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadOutput;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.pscad.PscadSwitching;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import com.supergrid.simuemt.emtp.EmtpNetlists;
import com.supergrid.simuemt.emtp.EmtpOutput;
import com.supergrid.simuemt.emtp.EmtpRunner;
import com.supergrid.simuemt.emtp.EmtpSettings;
import com.supergrid.simuemt.emtp.EmtpSimulationSettings;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * A vendor's binary as it is published, in PSCAD Professional: emthub's IBR model, EPRI's {@code ibr2.dll}, wired to its own interface
 * (upstream's {@code 9affc271}) on upstream's low-voltage bench {@code vsc-monopole-lv-ibr} - 20 electrical nodes, past PSCAD Free's
 * 15 -, and brought onto the load flow before the run by upstream's pre-initialisation wrapper ({@code 74b5ab62}). Upstream asks the
 * Professional repository to run both from a snapshot, against the bench's own grid-following control, as Kestrel, ATP and Xyce give
 * them; each is held here to PSCAD Professional's white control and to EMTP's run of the same binary ({@code EmtpVendorDllTest}).
 *
 * <p>Tagged {@code pscad} and {@code emtp}: run with {@code mvn test -Ppscad,emtp}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("pscad")
@Tag("emtp")
class PscadProVendorDllTest {

    private static final double FREQUENCY = 50.0;
    /** The IBR model's own sample time: a binary is called once a step. */
    private static final double TIME_STEP = 10.0e-6;
    /** Upstream's step on the bench released at 0.5 s: VSC1's power to 0.5 pu into the grid at 1.2 s over 0.2 s. */
    private static final List<EmtEvent> LV_POWER_STEP = List.of(new ConverterPowerStep("VSC1", 1.2, -0.5, 0.2));
    /** Upstream's step on the pre-initialised bench: from its 0.3 pu into the grid at the load flow to 0.5 pu at 1.0 s over 0.2 s. */
    private static final List<EmtEvent> PRE_INITIALISED_STEP = List.of(new ConverterPowerStep("VSC1", 1.0, -0.2, 0.2));

    private static Network bench(String name) {
        Network network = ExampleNetworks.readVscBench(name, EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /** The bench's white control at the pre-initialised bench's load flow: VSC1 at 0.3 pu into the grid. */
    private static Network preInitialisedWhiteBench() {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-lv-ibr", EmtExtensionsXmlReader::readNetwork);
        network.getVoltageSourceConverter("VSC1").setTargetP(ExampleNetworks.IBR2_PRE_INITIALISED_TARGET_P_MW);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    private static PscadSimulationSettings settings(double runEnd) {
        return new PscadSimulationSettings(TIME_STEP, runEnd, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.ON_TIME_STEP);
    }

    /**
     * The same, its switching interpolated - PSCAD's default -, for the bench released later: blocked at its template's snapshot, its
     * blocked bridge's snubbers draw on CV1, which upstream's restart check holds within 1e-4 pu of the load flow - on the time step,
     * 1.02e-4 off and refused (run 2026-12-16), interpolated within it, as {@code PscadProExampleCoverageTest} runs it.
     */
    private static PscadSimulationSettings interpolated(double runEnd) {
        return new PscadSimulationSettings(TIME_STEP, runEnd, FREQUENCY, PscadEdition.PROFESSIONAL);
    }

    /** PSCAD's channels and EMTP's scopes of VSC1's P and Q, and both DC voltages. */
    private static final List<String[]> SIGNALS = List.of(new String[] {"VSC1_P", "control:VSC1_PN"}, new String[] {"VSC1_Q", "control:VSC1_QN"},
            new String[] {"VSC1_VDC", "control:VSC1_VDC"}, new String[] {"VSC2_VDC", "control:VSC2_VDC"});

    /**
     * Upstream's {@code 9affc271} scenario: {@code vsc-monopole-lv-ibr-epri} 3 s at 10 us from a snapshot, VSC1's power stepped to 0.5 pu
     * into the grid at 1.2 s over 0.2 s; the binary, held blocked until its release at 0.5 s, at zero current until the step, on its own
     * 1 pu/s ramp at 1.5 s, then on the white control's steady state: P and the DC voltages within 1e-3 of it, Q within 1e-3 of zero;
     * and on EMTP's run of it within 2e-3 ({@link #againstEmtp}).
     *
     * <p>Run 2026-12-16: P and Q within 1.1e-5 of zero until the step; P -0.3509 at 1.5 s on its ramp; over [2.9, 3.0] s P -0.49996
     * (white -0.50000), Q 0, the DC voltages 3.8e-5 off the white control's; against EMTP P and Q within 2e-6, VSC2's DC voltage 4e-5.
     */
    @Test
    void epriIbrModelDrivesTheConverterFromItsReleaseToTheWhiteControlsSteadyState() {
        PscadOutput epri = PscadProRuns.runFromSteadyState(bench("vsc-monopole-lv-ibr-epri"), Path.of("target", "vendor-epri"), interpolated(3.0),
                LV_POWER_STEP, PscadProSettings.defaults()).output();
        PscadOutput white = PscadProRuns.runFromSteadyState(bench("vsc-monopole-lv-ibr"), Path.of("target", "vendor-epri-white"), interpolated(3.0),
                LV_POWER_STEP, PscadProSettings.defaults()).output();
        EmtpOutput emtp = EmtpRunner.run(EmtpNetlists.write(bench("vsc-monopole-lv-ibr-epri"), Path.of("target", "emtp", "vendor-epri-pscad"),
                new EmtpSimulationSettings(TIME_STEP, 3.0, FREQUENCY), LV_POWER_STEP), EmtpSettings.defaults()).output();
        double[][] windows = {{0.4, 0.5}, {0.6, 0.7}, {1.1, 1.2}, {1.5, 1.6}, {2.9, 3.0}};
        print(epri, white, emtp, windows);
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.4, 0.5}, {0.6, 0.7}, {1.1, 1.2}}) {
            softly.assertThat(epri.mean("VSC1_P", window[0], window[1])).as("P before the step, %s", window[0]).isCloseTo(0.0, within(1e-3));
            softly.assertThat(epri.mean("VSC1_Q", window[0], window[1])).as("Q before the step, %s", window[0]).isCloseTo(0.0, within(1e-3));
        }
        softly.assertThat(epri.mean("VSC1_P", 1.5, 1.6)).as("P on its own ramp").isBetween(-0.45, -0.25);
        for (String signal : List.of("VSC1_P", "VSC1_VDC", "VSC2_VDC")) {
            softly.assertThat(epri.mean(signal, 2.9, 3.0)).as("%s against the white control", signal).isCloseTo(white.mean(signal, 2.9, 3.0), within(1e-3));
        }
        softly.assertThat(epri.mean("VSC1_Q", 2.9, 3.0)).isCloseTo(0.0, within(1e-3));
        againstEmtp(softly, epri, emtp, windows);
        softly.assertAll();
    }

    /**
     * Upstream's {@code 74b5ab62} scenario: {@code vsc-monopole-lv-ibr-epri-preinit} 2 s at 10 us from a snapshot, VSC1's power stepped
     * from its 0.3 pu into the grid to 0.5 pu at 1.0 s over 0.2 s; the wrapper settled ({@code simuemt_preinit_VSC1.log}), P, Q and the DC
     * voltages within 1e-3 of the white control at the same load flow from the first period on; and of EMTP's run of it.
     *
     * <p>Run 2026-12-16: the wrapper "settled 2.200000 s p -0.300442 q -0.005400", as upstream expects; P -0.30046 over the first period
     * (white -0.30045), Q -0.00586 (white -0.00540), within 1e-5 of it from 0.1 s; over [1.3, 1.4] s Q 3.8e-4 off, over [1.9, 2.0] s P
     * -0.50043, Q -0.00540, VSC1's DC voltage 0.99749, as the white control's. Against EMTP P within 6e-5, Q 9.9e-4 over the first
     * period, VSC2's DC voltage 1.6e-3 over it, within 1e-4 after.
     */
    @Test
    void preInitialisedEpriIbrModelDrivesTheConverterFromTheLoadFlowAsTheWhiteControl() throws IOException {
        Path directory = Path.of("target", "vendor-epri-preinit");
        PscadOutput epri = PscadProRuns.runFromSteadyState(bench("vsc-monopole-lv-ibr-epri-preinit"), directory, settings(2.0), PRE_INITIALISED_STEP,
                PscadProSettings.defaults()).output();
        PscadOutput white = PscadProRuns.runFromSteadyState(preInitialisedWhiteBench(), Path.of("target", "vendor-epri-preinit-white"), settings(2.0),
                PRE_INITIALISED_STEP, PscadProSettings.defaults()).output();
        EmtpOutput emtp = EmtpRunner.run(EmtpNetlists.write(bench("vsc-monopole-lv-ibr-epri-preinit"), Path.of("target", "emtp", "vendor-epri-preinit-pscad"),
                new EmtpSimulationSettings(TIME_STEP, 2.0, FREQUENCY), PRE_INITIALISED_STEP), EmtpSettings.defaults()).output();
        double[][] windows = {{0.0, 0.02}, {0.1, 0.2}, {0.9, 1.0}, {1.3, 1.4}, {1.9, 2.0}};
        print(epri, white, emtp, windows);
        List<Path> logs;
        try (Stream<Path> files = Files.walk(directory.resolve("restart"))) {
            logs = files.filter(file -> file.getFileName().toString().equals("simuemt_preinit_VSC1.log")).toList();
        }
        assertThat(logs).as("the wrapper's log beside the restart").isNotEmpty();
        System.out.println("PSCAD Professional's wrapper: " + Files.readString(logs.get(0)).strip());
        assertThat(Files.readString(logs.get(0))).startsWith("settled");
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : windows) {
            for (String[] signal : SIGNALS) {
                softly.assertThat(epri.mean(signal[0], window[0], window[1])).as("%s against the white control, %s-%s s", signal[0], window[0], window[1])
                        .isCloseTo(white.mean(signal[0], window[0], window[1]), within(1e-3));
            }
        }
        softly.assertThat(epri.mean("VSC1_P", 0.0, 0.02)).isCloseTo(-0.3, within(1e-3));
        softly.assertThat(epri.mean("VSC1_P", 1.9, 2.0)).isCloseTo(-0.5, within(1e-3));
        againstEmtp(softly, epri, emtp, windows);
        softly.assertAll();
    }

    /**
     * The same binary in the two solvers: every signal within 2e-3 over each window - but VSC1's DC voltage. The bench's DC grounds are
     * solid, which PSCAD writes as earth itself and EMTP, as upstream's Kestrel, ATP and Xyce, as 1e-2 ohm each: on its 1.2 kV DC link,
     * whose line is 7.2 mohm, the return's 20 mohm nearly four times the line's drop - VSC1's DC voltage 0.9975 pu in PSCAD at 0.5 pu,
     * 0.9904 in EMTP (2026-12-16), 0.9905 in upstream's other backends. PSCAD has the bench's own.
     */
    private static void againstEmtp(SoftAssertions softly, PscadOutput pscad, EmtpOutput emtp, double[][] windows) {
        for (double[] window : windows) {
            for (String[] signal : SIGNALS.stream().filter(signal -> !"VSC1_VDC".equals(signal[0])).toList()) {
                softly.assertThat(pscad.mean(signal[0], window[0], window[1])).as("%s against EMTP, %s-%s s", signal[0], window[0], window[1])
                        .isCloseTo(emtp.mean(signal[1], window[0], window[1]), within(2e-3));
            }
        }
    }

    private static void print(PscadOutput epri, PscadOutput white, EmtpOutput emtp, double[][] windows) {
        for (double[] window : windows) {
            for (String[] signal : SIGNALS) {
                System.out.printf(Locale.ROOT, "%s %.2f-%.2f s: EPRI %.6f, white %.6f, EMTP %.6f%n", signal[0], window[0], window[1],
                        epri.mean(signal[0], window[0], window[1]), white.mean(signal[0], window[0], window[1]), emtp.mean(signal[1], window[0], window[1]));
            }
        }
    }
}
