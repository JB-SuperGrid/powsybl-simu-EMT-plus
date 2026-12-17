/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.testresources.ExampleNetworks;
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
 * A vendor's binary as it is published, in EMTP: emthub's IBR model, EPRI's {@code ibr2_win32.dll}, wired to its own interface
 * (upstream's {@code 3cf26e2d}) on upstream's low-voltage bench {@code vsc-monopole-lv-ibr}, and brought onto the load flow before the
 * run by upstream's pre-initialisation wrapper ({@code 50fd39b8}). Upstream holds Kestrel, ATP, Xyce and PSCAD Professional to the
 * bench's own grid-following control: so is EMTP here.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
class EmtpVendorDllTest {

    private static final double FREQUENCY = 50.0;
    /** The IBR model's own sample time: a binary is called once a step. */
    private static final double TIME_STEP = 10.0e-6;
    /** Upstream's step on the bench from rest: VSC1's power to 0.5 pu into the grid at 1.2 s over 0.2 s. */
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

    /** The line after {@code header}'s device's first line starting with {@code start}. */
    private static String data(List<String> lines, String start) {
        int device = -1;
        for (int k = 0; k < lines.size(); k++) {
            if (lines.get(k).startsWith(start)) {
                device = k;
                break;
            }
        }
        assertThat(device).as("device %s", start).isNotNegative();
        return lines.get(device + 2);
    }

    /**
     * EPRI's IBR model wired to its own interface: its terminal voltages in kV, its currents in kA and reversed - out of the converter,
     * read on its meter, the converter blockable -, its DC voltage in kV, its power reference reversed and stepped, its twelve
     * monitoring signals on pins nothing reads, its modulation indices against its fixed 1.2 kV; the converter held blocked from the
     * run's first step until the binary's release at 0.5 s, deblocked then without its reading it.
     */
    @Test
    void writesAVendorsDllToItsOwnInterface(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(bench("vsc-monopole-lv-ibr-epri"), tempDir,
                new EmtpSimulationSettings(TIME_STEP, 3.0, FREQUENCY), LV_POWER_STEP), StandardCharsets.ISO_8859_1);
        assertThat(tempDir.resolve("ibr2_win32.dll")).as("the vendor's DLL beside the netlist").exists();
        String device = lines.stream().filter(line -> line.startsWith("_cm_dll;VSC1_BBX;")).findFirst().orElseThrow();
        assertThat(device).as("its 15 outputs and its inputs").startsWith("_cm_dll;VSC1_BBX;").contains("VSC1_BU0,");
        assertThat(lines.stream().filter(line -> line.matches(".*VSC1_BU\\d+,.*")).flatMap(line -> java.util.Arrays.stream(line.split(",")))
                .filter(pin -> pin.matches("VSC1_BU\\d+"))).as("its unread outputs").hasSize(12);
        assertThat(data(lines, "_c_fu;VSC1Vta;")).as("its voltages in kV").isEqualTo("u[1]/1000.000000000000");
        assertThat(data(lines, "_c_fu;VSC1I1a;")).as("its currents in kA, out of the converter").isEqualTo("u[1]*(-0.001000000000000000)");
        assertThat(data(lines, "_c_fu;VSC1Pref;")).as("its power reference reversed, stepped").startsWith("(-1.000000000000000)*(");
        assertThat(data(lines, "_c_fu;VSC1Ea;")).as("its indices against 1.2 kV").startsWith("u[1]*1.224744871391589+");
        assertThat(lines).as("held blocked until its release").anyMatch(line -> line.startsWith("_c_fu;VSC1_DEB;"));
    }

    /**
     * Pre-initialised ({@code vsc-monopole-lv-ibr-epri-preinit}): EMTP loads the converter's copy of the wrapper, written beside the
     * vendor's binary with its companion file, the reactive power reference fed at the load flow's, reversed - and the converter never
     * blocked, the binary released before the run in the wrapper's circuit.
     */
    @Test
    void runsAPreInitialisedBinaryThroughItsWrapper(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(bench("vsc-monopole-lv-ibr-epri-preinit"), tempDir,
                new EmtpSimulationSettings(TIME_STEP, 2.0, FREQUENCY)), StandardCharsets.ISO_8859_1);
        assertThat(tempDir.resolve("ibr2_win32.dll")).exists();
        assertThat(tempDir.resolve("simuemt_preinit_VSC1.dll")).exists();
        assertThat(tempDir.resolve("simuemt_preinit_VSC1.txt")).content().contains("vendor ibr2_win32.dll", "startup 1.9");
        assertThat(lines).as("the wrapper's copy loaded").anyMatch(line -> line.endsWith("simuemt_preinit_VSC1.dll"));
        assertThat(lines).as("its reactive power reference").anyMatch(line -> line.startsWith("_c_cst;VSC1Qref;"));
        assertThat(lines).as("never blocked").noneMatch(line -> line.startsWith("_c_fu;VSC1_DEB;"));
    }

    /** P, Q, the DC voltages: as the other backends record a converter's. */
    private static final List<String> SIGNALS = List.of("control:VSC1_PN", "control:VSC1_QN", "control:VSC1_VDC", "control:VSC2_VDC");

    /**
     * Upstream's {@code XyceBlackBoxTest#epriIbrModelDrivesTheConverterFromItsReleaseToTheWhiteControlsSteadyState} in EMTP: VSC1 of the
     * low-voltage bench under {@code ibr2_win32.dll}, held blocked from the run's start, released at 0.5 s at zero current, following its
     * power reference stepped to 0.5 pu into the grid at 1.2 s along its own 1 pu/s ramp, to the white control's steady state.
     *
     * <p>Run 2026-12-16: P and Q within 1.1e-5 of zero until the step; P -0.351 over [1.5, 1.6] s, on its ramp (white -0.500); over
     * [2.9, 3.0] s P -0.49996 (white -0.50000), Q 0, VSC1's DC voltage 0.99737 (white 0.99741), VSC2's 1.000 - as upstream's Kestrel,
     * ATP and Xyce; VSC1's DC voltage as PSCAD Professional's, 0.99745, since the solid DC grounds are scaled down on this 1.2 kV link
     * (upstream's NumericalAids#solidDcGroundOhm; 0.99032 at 1e-2 ohm each).
     */
    @Test
    @Tag("emtp")
    void epriIbrModelDrivesTheConverterFromItsReleaseToTheWhiteControlsSteadyState() {
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, 3.0, FREQUENCY);
        EmtpOutput epri = EmtpRunner.run(EmtpNetlists.write(bench("vsc-monopole-lv-ibr-epri"), Path.of("target", "emtp", "vendor-epri"), settings,
                LV_POWER_STEP), EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(bench("vsc-monopole-lv-ibr"), Path.of("target", "emtp", "vendor-epri-white"), settings,
                LV_POWER_STEP), EmtpSettings.defaults()).output();
        print(epri, white, new double[][] {{0.4, 0.5}, {0.6, 0.7}, {1.1, 1.2}, {1.5, 1.6}, {2.9, 3.0}});
        SoftAssertions softly = new SoftAssertions();
        // Blocked, then released at zero current.
        for (double[] window : new double[][] {{0.4, 0.5}, {0.6, 0.7}, {1.1, 1.2}}) {
            softly.assertThat(epri.mean("control:VSC1_PN", window[0], window[1])).as("P before the step, %s", window[0]).isCloseTo(0.0, within(1e-3));
            softly.assertThat(epri.mean("control:VSC1_QN", window[0], window[1])).as("Q before the step, %s", window[0]).isCloseTo(0.0, within(1e-3));
        }
        // Its own ramp still rising where the white control's step is through.
        softly.assertThat(epri.mean("control:VSC1_PN", 1.5, 1.6)).isBetween(-0.45, -0.25);
        softly.assertThat(white.mean("control:VSC1_PN", 1.5, 1.6)).isCloseTo(-0.5, within(2e-3));
        for (String signal : List.of("control:VSC1_PN", "control:VSC1_VDC", "control:VSC2_VDC")) {
            softly.assertThat(epri.mean(signal, 2.9, 3.0)).as(signal).isCloseTo(white.mean(signal, 2.9, 3.0), within(1e-3));
        }
        softly.assertThat(epri.mean("control:VSC1_QN", 2.9, 3.0)).isCloseTo(0.0, within(1e-3));
        softly.assertAll();
    }

    /**
     * Upstream's {@code XyceBlackBoxTest#preInitialisedEpriIbrModelDrivesTheConverterFromTheLoadFlowAsTheWhiteControl} in EMTP: the same
     * model brought onto the load flow before the run by the pre-initialisation wrapper drives the converter from the run's first step at
     * the load flow's 0.3 pu into the grid, then follows its power reference stepped to 0.5 pu, as the white control at the same load flow:
     * P, Q and the DC voltages within 1e-3 of it.
     *
     * <p>Run 2026-12-17, the wrapper's circuit a step back as the DLL reads the bus: P -0.3004 from the first period (white -0.3004); Q
     * -0.00536 over it, 3.7e-5 off the white control's -0.00540 (5e-4 on the bus's own angle, 2026-12-16), then within 1e-6 of it; over
     * the ramp's end [1.3, 1.4] s Q 3.8e-4 off; over [1.9, 2.0] s P -0.5004, Q -0.0054, VSC1's DC voltage 0.99741 (0.99045 at 1e-2 ohm a
     * solid DC ground), as the white control's - upstream's Xyce: P 1e-4 apart, Q 5e-4 over the first period.
     */
    @Test
    @Tag("emtp")
    void preInitialisedEpriIbrModelDrivesTheConverterFromTheLoadFlowAsTheWhiteControl() throws IOException {
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, 2.0, FREQUENCY);
        Path directory = Path.of("target", "emtp", "vendor-epri-preinit");
        EmtpOutput epri = EmtpRunner.run(EmtpNetlists.write(bench("vsc-monopole-lv-ibr-epri-preinit"), directory, settings, PRE_INITIALISED_STEP),
                EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(preInitialisedWhiteBench(), Path.of("target", "emtp", "vendor-epri-preinit-white"),
                settings, PRE_INITIALISED_STEP), EmtpSettings.defaults()).output();
        double[][] windows = {{0.0, 0.02}, {0.1, 0.2}, {0.9, 1.0}, {1.3, 1.4}, {1.9, 2.0}};
        print(epri, white, windows);
        assertThat(Files.readString(directory.resolve("simuemt_preinit_VSC1.log"))).startsWith("settled");
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : windows) {
            for (String signal : SIGNALS) {
                softly.assertThat(epri.mean(signal, window[0], window[1])).as("%s, %s-%s s", signal, window[0], window[1])
                        .isCloseTo(white.mean(signal, window[0], window[1]), within(1e-3));
            }
        }
        softly.assertThat(epri.mean("control:VSC1_PN", 0.0, 0.02)).isCloseTo(-0.3, within(1e-3));
        softly.assertThat(epri.mean("control:VSC1_PN", 1.9, 2.0)).isCloseTo(-0.5, within(1e-3));
        softly.assertAll();
    }

    private static void print(EmtpOutput epri, EmtpOutput white, double[][] windows) {
        for (double[] window : windows) {
            for (String signal : SIGNALS) {
                System.out.printf(Locale.ROOT, "%s %.2f-%.2f s: EPRI %.6f, white %.6f%n", signal, window[0], window[1], epri.mean(signal, window[0], window[1]),
                        white.mean(signal, window[0], window[1]));
            }
        }
    }
}
