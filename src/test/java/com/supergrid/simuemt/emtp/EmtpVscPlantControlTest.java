/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.pscad.PscadSwitching;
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
 * A converter's plant control in EMTP, typed ({@link EmtpPlantControls#converter}) or as its reference black box ({@link
 * EmtpBlackBoxes#plantControl}): upstream's REPC_A on VSC2 of its infinite-bus bench
 * ({@code ExampleNetworks#withRepcAPlantControl}), as upstream's {@code PscadPlantControlTest} and {@code PlantControlComparisonTest}
 * run it.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
class EmtpVscPlantControlTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    private static final double STEP_SECONDS = 0.3;
    private static final double RUN_END = 1.0;

    /** VSC2's powers and AC voltage, VSC1's power. */
    private static final List<EmtpVscFaultAgainstPscadTest.Channel> CHANNELS = List.of(
            new EmtpVscFaultAgainstPscadTest.Channel("VSC2_P", "control:VSC2_P", "VSC2_P", 1.0),
            new EmtpVscFaultAgainstPscadTest.Channel("VSC2_Q", "control:VSC2_Q", "VSC2_Q", 1.0),
            new EmtpVscFaultAgainstPscadTest.Channel("VSC2_VAC", "control:VSC2_VAC", "VSC2_VAC", 1.0),
            new EmtpVscFaultAgainstPscadTest.Channel("VSC1_P", "control:VSC1_P", "VSC1_P", 1.0));

    /** VSC2's control carries its plant control - its own PLL, its branches, its references into the outer loops; VSC1's none; every
     * line within EMTP's 100 characters. */
    @Test
    void writesThePlantControlInItsConvertersControl(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(bench(), tempDir, new EmtpSimulationSettings(TIME_STEP, 0.1, FREQUENCY),
                List.of(new ConverterPowerStep("VSC2", 0.05, -0.1))), StandardCharsets.ISO_8859_1);
        assertThat(lines).anyMatch(line -> line.startsWith("_c_fu;VSC2_RPT;")).anyMatch(line -> line.startsWith("_c_fu;VSC2_RPPR;"))
                .anyMatch(line -> line.startsWith("_c_fu;VSC2_RPOP;")).anyMatch(line -> line.startsWith("_c_fu;VSC2_RPOQ;"))
                .noneMatch(line -> line.startsWith("_c_fu;VSC1_RP"));
        assertThat(lines).filteredOn(line -> !line.startsWith("!")).allMatch(line -> line.length() <= EmtpNetlistWriter.MAX_LINE);
    }

    /**
     * Upstream's power step ({@code PlantControlComparisonTest}): VSC2's {@code Plant_pref} stepped by -0.1 pu at 0.3 s, which the
     * frequency branch's PI closes around the measured power - before it, VSC2 on the load flow; by the end, most of the step's 0.1 pu
     * exported, as upstream holds Kestrel's. Run 1 s, kept in {@code target/emtp/vsc-plant-control-step}.
     */
    @Test
    @Tag("emtp")
    void thePlantControlClosesItsPowerStep() {
        Network network = bench();
        EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(network, Path.of("target", "emtp", "vsc-plant-control-step"),
                new EmtpSimulationSettings(TIME_STEP, RUN_END, FREQUENCY), List.of(new ConverterPowerStep("VSC2", STEP_SECONDS, -0.1))),
                EmtpSettings.defaults()).output();
        for (double start = 0.0; start < RUN_END - 1.0e-9; start += 0.1) {
            System.out.printf(Locale.ROOT, "%.1f s: P %.5f Q %.5f VAC %.5f POP %.5f POQ %.5f%n", start, output.mean("control:VSC2_P", start, start + 0.02),
                    output.mean("control:VSC2_Q", start, start + 0.02), output.mean("control:VSC2_VAC", start, start + 0.02),
                    output.mean("control:VSC2_RPOP", start, start + 0.02), output.mean("control:VSC2_RPOQ", start, start + 0.02));
        }
        double before = output.mean("control:VSC2_P", STEP_SECONDS - 0.02, STEP_SECONDS);
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(output.mean("control:VSC2_RPOP", STEP_SECONDS - 0.02, STEP_SECONDS)).as("the active reference before the step")
                .isCloseTo(before, within(1.0e-3));
        softly.assertThat(output.mean("control:VSC2_P", RUN_END - 0.02, RUN_END) - before).as("VSC2's power's change by the end, pu")
                .isLessThan(-0.06);
        softly.assertAll();
    }

    /**
     * The same step against PSCAD Professional run live from rest, the converters let go at 2 s, the step 2 s on from EMTP's; on 5 ms
     * means, within 1e-4 pu. Kept in {@code target/emtp/vsc-plant-control-pscad} and {@code target/pscad/vsc-plant-control-pscad}.
     *
     * <p>Run 2026-12-23: VSC2's power within 8.3e-7 pu settled and 1.9e-6 through the step, its reactive power 1.9e-6 and 3.0e-6, its AC
     * voltage 2.7e-7 and 5.0e-7; VSC1's power, holding the DC voltage, 3.0e-5 and 2.1e-5.
     */
    @Test
    @Tag("emtp")
    @Tag("pscad")
    void thePlantControlsPowerStepRunsInEmtpAsInPscadProfessional() throws IOException {
        EmtpVscFaultAgainstPscadTest.compare(EmtpVscPlantControlTest::bench, start -> List.of(new ConverterPowerStep("VSC2", start, -0.1)), CHANNELS,
                "vsc-plant-control-pscad", 5.0e-3, 1.0e-4, 1.0e-4, false, EmtpVscFaultAgainstPscadTest.PSCAD_SHIFT, PscadSwitching.INTERPOLATED);
    }

    /** As its reference black box ({@code repc_a.dll}): its device on the bus's voltages, the converter's currents and the run's power
     * step, its references into the outer loops; none of the typed plant control's devices; its win32 DLL beside the netlist. */
    @Test
    void writesThePlantControlsBlackBox(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(bench(true), tempDir, new EmtpSimulationSettings(TIME_STEP, 0.1, FREQUENCY),
                List.of(new ConverterPowerStep("VSC2", 0.05, -0.1))), StandardCharsets.ISO_8859_1);
        assertThat(lines).anyMatch(line -> line.startsWith("_cm_dll;VSC2_PCB;")).anyMatch(line -> line.startsWith("_c_fu;VSC2_RPOP;"))
                .noneMatch(line -> line.startsWith("_c_fu;VSC2_RPT;"));
        assertThat(tempDir.resolve("repc_a_win32.dll")).exists();
    }

    /**
     * The black box against the typed plant control, both in EMTP, through the same power step, as upstream holds ATP's and Xyce's
     * ({@code PlantControlComparisonTest}: 3e-5 pu on the power, 1.5e-4 on the reactive power, 2e-5 on the voltage) - every 20 ms mean.
     * Kept in {@code target/emtp/vsc-plant-control-step} and {@code -blackbox}.
     *
     * <p>Run 2026-12-23: the power within 5.9e-6 pu, the reactive power 2.2e-7, the voltage 6e-8 - where upstream measured ATP's 3.9e-6,
     * 2.6e-5 and 3.9e-6, Xyce's 1.1e-5, 6.6e-5 and 9.3e-6.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxRunsAsTheTypedPlantControl() {
        List<ConverterPowerStep> step = List.of(new ConverterPowerStep("VSC2", STEP_SECONDS, -0.1));
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, RUN_END, FREQUENCY);
        EmtpOutput typed = EmtpRunner.run(EmtpNetlists.write(bench(), Path.of("target", "emtp", "vsc-plant-control-step"), settings, step),
                EmtpSettings.defaults()).output();
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(bench(true), Path.of("target", "emtp", "vsc-plant-control-step-blackbox"), settings, step),
                EmtpSettings.defaults()).output();
        Object[][] quantities = {{"control:VSC2_P", 3.0e-5}, {"control:VSC2_Q", 1.5e-4}, {"control:VSC2_VAC", 2.0e-5}};
        SoftAssertions softly = new SoftAssertions();
        double[] worst = new double[quantities.length];
        for (double start = 0.0; start < RUN_END - 1.0e-9; start += 0.02) {
            for (int k = 0; k < quantities.length; k++) {
                String scope = (String) quantities[k][0];
                double gap = blackBox.mean(scope, start, start + 0.02) - typed.mean(scope, start, start + 0.02);
                worst[k] = Math.max(worst[k], Math.abs(gap));
                softly.assertThat(gap).as("%s from %.2f s, the black box less the typed", scope, start).isCloseTo(0.0, within((double) quantities[k][1]));
            }
        }
        for (int k = 0; k < quantities.length; k++) {
            System.out.printf(Locale.ROOT, "%s: black box within %.2e of the typed%n", quantities[k][0], worst[k]);
        }
        softly.assertAll();
    }

    /** EMTHub's PPC, declared as its vendor ships it: EMTP loads VSC2's copy of upstream's measurement wrapper, beside its companion file
     * and the PPC's win32 binary, which the wrapper loads - never the PPC itself. */
    @Test
    void writesThePpcThroughTheMeasurementWrapper(@TempDir Path tempDir) throws IOException {
        String netlist = Files.readString(EmtpNetlists.write(reactivePowerBench(true), tempDir, new EmtpSimulationSettings(TIME_STEP, 0.1, FREQUENCY),
                List.of(new ConverterPowerStep("VSC2", 0.05, -0.1))), StandardCharsets.ISO_8859_1);
        assertThat(netlist).contains("_cm_dll;VSC2_PCB;").contains("simuemt_meas_VSC2").doesNotContain("ppc_win32.dll");
        assertThat(tempDir.resolve("simuemt_meas_VSC2.dll")).exists();
        assertThat(tempDir.resolve("simuemt_meas_VSC2.txt")).content().contains("vendor ppc_win32.dll");
        assertThat(tempDir.resolve("ppc_win32.dll")).exists();
    }

    /**
     * EMTHub's PPC - OpenIPSL's REPCA1 inside an IEEE/CIGRE DLL, sampled every 20 ms - through the measurement wrapper, against the typed
     * plant control at the values it fixes, regulating its reactive power, both in EMTP through the power step, as upstream holds ATP's
     * and Xyce's ({@code PlantControlComparisonTest}): every 20 ms mean within 2.5e-5 pu to the step; then 3e-3 on the power, 3.5e-3 on
     * the reactive power, 8e-4 on the voltage, the PPC a sample apart from the typed control once the step has moved things. Kept in
     * {@code target/emtp/vsc-ppc-typed} and {@code vsc-ppc}.
     *
     * <p>Run 2026-12-23: to the step within 4.9e-7 pu on the power, 3.9e-6 on the reactive power, 1.4e-7 on the voltage; after it 2.0e-3,
     * 7e-5 and 6e-6 - the power a sample behind the typed control's ramp - where upstream measured ATP and Xyce through the power step
     * 8.6e-5 on the reactive power and 2.9e-5 on the voltage.
     */
    @Test
    @Tag("emtp")
    void thePpcRunsAsTheTypedPlantControl() {
        List<ConverterPowerStep> step = List.of(new ConverterPowerStep("VSC2", STEP_SECONDS, -0.1));
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, RUN_END, FREQUENCY);
        EmtpOutput typed = EmtpRunner.run(EmtpNetlists.write(reactivePowerBench(false), Path.of("target", "emtp", "vsc-ppc-typed"), settings, step),
                EmtpSettings.defaults()).output();
        EmtpOutput ppc = EmtpRunner.run(EmtpNetlists.write(reactivePowerBench(true), Path.of("target", "emtp", "vsc-ppc"), settings, step),
                EmtpSettings.defaults()).output();
        Object[][] quantities = {{"control:VSC2_P", 3.0e-3}, {"control:VSC2_Q", 3.5e-3}, {"control:VSC2_VAC", 8.0e-4}};
        SoftAssertions softly = new SoftAssertions();
        double[] worstBefore = new double[quantities.length];
        double[] worstAfter = new double[quantities.length];
        for (double start = 0.0; start < RUN_END - 1.0e-9; start += 0.02) {
            boolean before = start + 0.02 < STEP_SECONDS + 1.0e-9;
            for (int k = 0; k < quantities.length; k++) {
                String scope = (String) quantities[k][0];
                double gap = ppc.mean(scope, start, start + 0.02) - typed.mean(scope, start, start + 0.02);
                double[] worst = before ? worstBefore : worstAfter;
                worst[k] = Math.max(worst[k], Math.abs(gap));
                softly.assertThat(gap).as("%s from %.2f s, the PPC less the typed", scope, start)
                        .isCloseTo(0.0, within(before ? 2.5e-5 : (double) quantities[k][1]));
            }
        }
        for (int k = 0; k < quantities.length; k++) {
            System.out.printf(Locale.ROOT, "%s: PPC within %.2e of the typed to the step, %.2e after%n", quantities[k][0], worstBefore[k], worstAfter[k]);
        }
        softly.assertAll();
    }

    /** The bench, VSC2's plant control regulating its reactive power at the values EMTHub's PPC fixes ({@code
     * ExampleNetworks#withReactivePowerRepcAPlantControl}), typed or as the PPC ({@code ExampleNetworks#withBlackBoxPpcPlantControl}). */
    static Network reactivePowerBench(boolean ppc) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-infinite-buses", EmtExtensionsXmlReader::readNetwork);
        ExampleNetworks.withReactivePowerRepcAPlantControl(network, "VSC2");
        if (ppc) {
            ExampleNetworks.withBlackBoxPpcPlantControl(network, "VSC2");
        }
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /** Upstream's infinite-bus bench, VSC2 under REPC_A, preprocessed. */
    static Network bench() {
        return bench(false);
    }

    /** The same, VSC2's plant control typed or as its reference black box ({@code ExampleNetworks#withBlackBoxRepcAPlantControl}). */
    static Network bench(boolean blackBox) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-infinite-buses", EmtExtensionsXmlReader::readNetwork);
        ExampleNetworks.withRepcAPlantControl(network, "VSC2");
        if (blackBox) {
            ExampleNetworks.withBlackBoxRepcAPlantControl(network, "VSC2");
        }
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }
}
