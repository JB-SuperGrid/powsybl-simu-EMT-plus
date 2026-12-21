/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.commons.PowsyblException;
import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Generator;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VoltageSourceConverter;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModel;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModelStore;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModels;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxQuantity;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxRate;
import com.powsybl.simuemt.extensions.circuit.MachineInitialState;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.event.ConverterBlocking;
import com.powsybl.simuemt.extensions.event.ConverterDeblocking;
import com.powsybl.simuemt.extensions.event.DcFault;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.FaultClearing;
import com.powsybl.simuemt.extensions.event.PowerReferenceStep;
import com.powsybl.simuemt.extensions.event.SwitchOperation;
import com.powsybl.simuemt.extensions.event.VoltageReferenceStep;
import com.powsybl.simuemt.extensions.hvdc.AutomaticRestart;
import com.powsybl.simuemt.extensions.hvdc.OvercurrentProtection;
import com.powsybl.simuemt.extensions.hvdc.VscProtectionModel;
import com.powsybl.simuemt.extensions.machine.SubtransientMachineModel;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * Upstream's reference black boxes ({@code bf288b4a}) in EMTP, each run from its win32 DLL - the very binary ATP loads, the one Kestrel
 * and PSCAD load built for win32 - through EMTPWorks' {@code CIGRE_IEEE_DLL} device ({@link EmtpBlackBoxes}), against the white model
 * it was built from, written by this backend: what this checks is the black box's wiring - its pins, its parameters in the DLL's order,
 * its initial values from the load flow, its DLL copied beside the netlist.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
class EmtpBlackBoxTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    private static final EmtpSimulationSettings SETTINGS = new EmtpSimulationSettings(TIME_STEP, 0.8, FREQUENCY);
    /** Upstream's solver tests' fault: phase A of B2, cleared at its current's zero. */
    private static final BusFault FAULT = new BusFault("FLTA", "B2", 'A', 0.3, 0.4, FaultClearing.AT_CURRENT_ZERO);

    /**
     * {@code simple_avr_win32.dll}'s device: the field voltage out, the terminal voltage's magnitude and the (disabled) PSS's output - a
     * constant 0 - in; the wrapper, the project folder and the DLL copied beside the netlist; the study's parameters then Vt0 and Efd0,
     * from the load flow.
     */
    @Test
    void writesTheExcitationsDllDevice(@TempDir Path tempDir) throws IOException {
        Network network = ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvr());
        Generator generator = network.getGenerator("GEN");
        MachineInitialState initial = MachineInitialState.subtransient(generator, (SubtransientMachineModel) generator.getExtension(
                com.powsybl.simuemt.extensions.GeneratorModel.class), 0.0);
        Path netlist = EmtpNetlists.write(network, tempDir, SETTINGS);
        List<String> lines = Files.readAllLines(netlist, StandardCharsets.ISO_8859_1);

        assertThat(tempDir.resolve("simple_avr_win32.dll")).as("the DLL copied beside the netlist").exists();
        // Its voltage reference's deviation 0, nothing stepping it (upstream's 71a4d92a).
        int device = lines.indexOf("_cm_dll;GEN_BBX;4;4;GEN_Vf,GEN_VT,GEN_BBX_Vs,GEN_BBX_DVref,");
        assertThat(device).as("the DLL's device").isNotNegative();
        assertThat(lines).contains("_c_cst;GEN_BBX_Vs;1;1;GEN_BBX_Vs,", "_c_cst;GEN_BBX_DVref;1;1;GEN_BBX_DVref,", "_c_fu;GEN_VT;3;3;GEN_VT,GEN_vd,GEN_vq,");
        assertThat(lines.subList(device + 1, device + 4)).containsExactly("1,3,3,S0,", "wrapper_1_1_0_0_x86.dll,", "0");
        List<String> data = lines.subList(device + 4, lines.size());
        String project = tempDir.toAbsolutePath().resolve("two_bus_pj") + "\\";
        String dll = tempDir.toAbsolutePath().resolve("simple_avr_win32.dll").toString();
        assertThat(String.join("", data.subList(1, 1 + Integer.parseInt(data.get(0))))).isEqualTo(project);
        List<String> rest = data.subList(1 + Integer.parseInt(data.get(0)), data.size());
        assertThat(String.join("", rest.subList(1, 1 + Integer.parseInt(rest.get(0))))).isEqualTo(dll);
        List<String> options = rest.subList(1 + Integer.parseInt(rest.get(0)), rest.size());
        // Ten options, nine of snapshot and autoinitialisation, three inputs not accumulated, no initial-output pins, Efd0, then the seven
        // parameters and their seven "variable" flags.
        assertThat(options.subList(0, 19)).containsExactly("1", "0", "1", "1", "1", "1", "1", "0", "0", "1", "0", "1.0", "1", ".", "0", "0", "1", "1", ".");
        assertThat(options.subList(19, 23)).containsExactly("0", "0", "0", "0");
        double efd0 = Double.parseDouble(options.get(23));
        assertThat(efd0).isCloseTo(initial.efd(), within(1e-12));
        assertThat(options.subList(24, 29).stream().map(Double::parseDouble).toList()).containsExactly(200.0, 0.02, -5.0, 5.0, 0.02);
        assertThat(Double.parseDouble(options.get(29))).isCloseTo(initial.terminalVoltage(), within(1e-12));
        assertThat(Double.parseDouble(options.get(30))).isEqualTo(efd0);
        assertThat(options.subList(31, 38)).containsOnly("0");
        assertThat(options).as("the device's data, to its last line").hasSize(38);
    }

    @Test
    void cutsAPathInLinesOfAHundredCharacters() {
        String path = "C:\\" + "a".repeat(150) + "\\simple_avr_win32.dll";
        List<String> lines = EmtpBlackBoxes.path(path);

        assertThat(lines.get(0)).isEqualTo("2");
        assertThat(lines.get(1)).hasSize(100);
        assertThat(lines.get(1) + lines.get(2)).isEqualTo(path);
        // A line starting with an '_', which EMTP would read as a device's first line, refused - readablePath spells it so that none does.
        assertThat(EmtpBlackBoxes.readable("C:\\" + "a".repeat(97) + "_x.dll")).isFalse();
        assertThatThrownBy(() -> EmtpBlackBoxes.path("C:\\" + "a".repeat(97) + "_x.dll")).isInstanceOf(PowsyblException.class)
                .hasMessageContaining("starting with '_'");
        assertThat(EmtpBlackBoxes.readablePath("C:\\" + "a".repeat(97) + "_x.dll")).isEqualTo("C:\\.\\" + "a".repeat(97) + "_x.dll");
    }

    /** A DLL whose path's 100th character would be an '_' - a line of it starting with it, which EMTP would read as a device's first -:
     * given as {@code C:\\.\\...} ({@link EmtpBlackBoxes#readablePath}), the run the same as from a directory putting no '_' there. EMTP
     * pads a line shorter than 100 characters with a space: cut a character short of the '_', it looked for {@code gf m_vsc_win32.dll}. */
    @Test
    @Tag("emtp")
    void runsADllWhosePathIsCutShortOfAnUnderscore() throws IOException {
        String prefix = Path.of("target", "emtp").toAbsolutePath() + "\\";
        // The DLL's name's first '_', gfm_vsc_win32.dll's fourth character, at index 100.
        int length = 100 - 3 - prefix.length() - 1;
        org.junit.jupiter.api.Assumptions.assumeTrue(length > 4, "the project's path is too long to put the '_' at 100");
        Path cut = Path.of("target", "emtp", "cut-" + "x".repeat(length - 4));
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, 0.2, FREQUENCY);
        Path netlist = EmtpNetlists.write(islandBench("-full-blackbox"), cut, settings);
        assertThat(netlist.resolveSibling("gfm_vsc_win32.dll").toAbsolutePath().toString().charAt(100)).isEqualTo('_');
        assertThat(Files.readString(netlist, StandardCharsets.ISO_8859_1)).as("the paths spelt from the root on").contains(":\\.\\");
        EmtpOutput shortened = EmtpRunner.run(netlist, EmtpSettings.defaults()).output();
        EmtpOutput whole = EmtpRunner.run(EmtpNetlists.write(islandBench("-full-blackbox"), Path.of("target", "emtp", "uncut"), settings),
                EmtpSettings.defaults()).output();
        for (String signal : List.of("control:VSC2_P", "control:VSC2_Q")) {
            assertThat(shortened.mean(signal, 0.18, 0.2)).as(signal).isCloseTo(whole.mean(signal, 0.18, 0.2), within(1e-9));
        }
    }

    /** A black-box machine beside typed regulators, taken as upstream's Kestrel takes them, from its field-port DLL's win32 build; a DLL
     * sampled every other step of the run, written through the rate wrapper; one sampled off every whole number of its steps, refused as
     * on every backend. */
    @Test
    void refusesWhatItDoesNotWriteYet(@TempDir Path tempDir) throws IOException {
        assertThat(EmtpBlackBoxes.unsupportedReasons(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxMachine()))).isEmpty();
        assertThat(EmtpBlackBoxes.unsupportedReasons(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxMachineAndTypedRegulators())))
                .isEmpty();
        Network network = ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvr());
        EmtpNetlists.write(network, Files.createDirectories(tempDir.resolve("10us")), new EmtpSimulationSettings(10.0e-6, 0.1, FREQUENCY));
        assertThat(tempDir.resolve("10us").resolve("simuemt_rate_GEN.txt")).content().isEqualTo("vendor simple_avr_win32.dll\nstep 1.0E-5\n");
        assertThatThrownBy(() -> EmtpNetlists.write(network, Files.createDirectories(tempDir.resolve("30us")),
                new EmtpSimulationSettings(30.0e-6, 0.1, FREQUENCY)))
                .isInstanceOf(PowsyblException.class).hasMessageContaining("is sampled every 2.0E-5 s, the run's time step is 3.0E-5 s");
        assertThat(BlackBoxModels.artifactFor(BlackBoxModels.of(network.getGenerator("GEN")), EmtpBlackBoxes.BACKEND,
                EmtpBlackBoxes.DLL_PLATFORM)).hasValueSatisfying(dll -> assertThat(dll.platform()).isEqualTo("win32"));
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxAvrRunsAsItsWhiteModel} in EMTP: the two-bus bench's simplified AVR
     * as this backend writes it ({@code _c_fslim}, continuous) and as {@code simple_avr_win32.dll} - the same regulator by the
     * trapezoidal rule inside the DLL, released at 20 ms -, phase A of B2 faulted from 0.3 to 0.4 s; the bus voltages held to each other
     * as Kestrel holds them, 2e-4, the black box's field voltage at its ceiling in the fault.
     *
     * <p>Run 2026-11-22: 5e-8 before the fault, 4.7e-6 in it, 1.3e-6 after - closer than Kestrel's 6e-7, 6e-6 and 7.5e-5, the DLL fed the
     * step's own inputs where Kestrel feeds it a step late.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxAvrRunsAsItsWhiteModel() {
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvr()),
                Path.of("target", "emtp", "black-box-avr"), SETTINGS, List.of(FAULT)), EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithEmtExtensions()),
                Path.of("target", "emtp", "black-box-avr-white"), SETTINGS, List.of(FAULT)), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.20, 0.22}, {0.35, 0.37}, {0.60, 0.62}, {0.76, 0.78}}) {
            for (String[] phase : new String[][] {{"B1", "A"}, {"B1", "B"}, {"B2", "A"}}) {
                String scope = EmtpNetlistWriter.voltageScope(phase[0], phase[1].charAt(0));
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "%s%s %.2f-%.2f s: black box %+.2e off white%n", phase[0], phase[1], window[0], window[1],
                        actual / expected - 1.0);
                softly.assertThat(actual).as("%s%s, %s-%s s", phase[0], phase[1], window[0], window[1]).isCloseTo(expected, within(2e-4 * expected));
            }
            System.out.printf(Locale.ROOT, "Efd %.2f-%.2f s: %.6f%n", window[0], window[1], blackBox.mean("control:GEN_EFD", window[0], window[1]));
        }
        softly.assertThat(blackBox.mean("control:GEN_EFD", 0.35, 0.37)).as("the field voltage at its ceiling in the fault").isCloseTo(5.0, within(1e-9));
        softly.assertAll();
    }

    /**
     * Upstream's {@code AtpBlackBoxTest#writesABinarySampledEveryOtherStepThroughTheRateWrapperForAnAtpThatRunsDlls} ({@code 4ced245d}) in
     * EMTP: a binary sampled every 40 us in a run at 20 us is loaded through the generator's copy of upstream's rate wrapper, its companion
     * file naming the binary beside it and the run's step; at 30 us, not a whole number of its steps, it is refused.
     */
    @Test
    void writesABinarySampledEveryOtherStepThroughTheRateWrapper(@TempDir Path tempDir) throws IOException {
        Network network = ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAt40Us());
        String netlist = Files.readString(EmtpNetlists.write(network, tempDir, SETTINGS), StandardCharsets.ISO_8859_1);
        assertThat(netlist).contains("simuemt_rate_GEN.dll").doesNotContain("simple_avr_40us_win32.dll");
        assertThat(tempDir.resolve("simuemt_rate_GEN.txt")).content().isEqualTo("vendor simple_avr_40us_win32.dll\nstep 2.0E-5\n");
        assertThat(BlackBoxModelStore.sha256(Files.readAllBytes(tempDir.resolve("simuemt_rate_GEN.dll")))).isEqualTo(BlackBoxRate.WRAPPER_WIN32.sha256());
        assertThat(tempDir.resolve("simple_avr_40us_win32.dll")).exists();
        assertThatThrownBy(() -> EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAt40Us()),
                Files.createDirectories(tempDir.resolve("30us")), new EmtpSimulationSettings(30.0e-6, 0.8, FREQUENCY)))
                .isInstanceOf(PowsyblException.class)
                .hasMessageContaining("is sampled every 4.0E-5 s, the run's time step is 3.0E-5 s - a binary is called every whole number of steps");
    }

    /**
     * Upstream's {@code AtpBlackBoxTest#theReferenceBlackBoxAvrSampledEveryOtherStepRunsThroughTheRateWrapperAsAtTheStep} in EMTP: the
     * reference regulator's binary sampled every 40 us, run at 20 us through the rate wrapper, against the same regulator sampled at the
     * step, phase A of B2 faulted from 0.3 to 0.4 s: the bus voltages within 1e-5, as upstream holds ATP's.
     *
     * <p>Run 2026-12-17: 1.4e-10 before the fault, 4e-8 in it, 1.6e-6 at worst after it - ATP's 3.6e-10, 5e-6 and 2.3e-6; the field
     * voltage 4.3e-4 at 0.61 s, held between the binary's calls.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxAvrSampledEveryOtherStepRunsThroughTheRateWrapperAsAtTheStep() {
        Path directory = Path.of("target", "emtp", "black-box-avr-40us");
        EmtpOutput slower = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAt40Us()),
                directory, SETTINGS, List.of(FAULT)), EmtpSettings.defaults()).output();
        EmtpOutput atTheStep = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvr()),
                Path.of("target", "emtp", "black-box-avr-40us-step"), SETTINGS, List.of(FAULT)), EmtpSettings.defaults()).output();
        assertThat(directory.resolve("simuemt_rate_GEN.txt")).content().isEqualTo("vendor simple_avr_40us_win32.dll\nstep 2.0E-5\n");
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.20, 0.22}, {0.35, 0.37}, {0.60, 0.62}, {0.76, 0.78}}) {
            for (String[] phase : new String[][] {{"B1", "A"}, {"B1", "B"}, {"B2", "A"}}) {
                String scope = EmtpNetlistWriter.voltageScope(phase[0], phase[1].charAt(0));
                double expected = atTheStep.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = slower.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "40 us %s%s %.2f-%.2f s: %+.2e off the step's%n", phase[0], phase[1], window[0], window[1],
                        actual / expected - 1.0);
                softly.assertThat(actual).as("%s%s, %s-%s s", phase[0], phase[1], window[0], window[1]).isCloseTo(expected, within(1e-5 * expected));
            }
            System.out.printf(Locale.ROOT, "40 us Efd %.2f-%.2f s: %.6f, the step's %.6f%n", window[0], window[1],
                    slower.mean("control:GEN_EFD", window[0], window[1]), atTheStep.mean("control:GEN_EFD", window[0], window[1]));
        }
        softly.assertAll();
    }

    /** Example 2's VSC1 under the core of its grid-following control, white ({@code -gfl}) or as {@code gfl_vsc_win32.dll} ({@code
     * -blackbox}). */
    private static Network vscBench(String variant) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-infinite-buses-2-" + variant, EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /** The converter's DLL device: its three modulation indices out, the bus's phase voltages, its phase currents, its DC voltage, whether it
     * is blocked and its power reference in - never blocked here, a constant 0, and the load flow's power (upstream's {@code 1f71cc38}). */
    @Test
    void writesTheConverterControlsDllDevice(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(vscBench("blackbox"), tempDir, SETTINGS), StandardCharsets.ISO_8859_1);

        assertThat(tempDir.resolve("gfl_vsc_win32.dll")).as("the DLL copied beside the netlist").exists();
        List<String> header = EmtpBlackBoxes.header("_cm_dll;VSC1_BBX;12;12;", List.of("VSC1Ma", "VSC1Mb", "VSC1Mc", "VSC1Va", "VSC1Vb", "VSC1Vc",
                "VSC1Ia", "VSC1Ib", "VSC1Ic", "VSC1Vdc", "VSC1Blocked", "VSC1Pref"));
        int device = lines.indexOf(header.get(0));
        assertThat(device).as("the DLL's device").isNotNegative();
        assertThat(lines.subList(device + 1, device + header.size() + 2)).containsExactlyElementsOf(java.util.stream.Stream.concat(
                header.stream().skip(1), java.util.stream.Stream.of("3,9,3,S0,", "wrapper_1_1_0_0_x86.dll,")).toList());
        assertThat(lines).as("its power reference the load flow's").anyMatch(line -> line.startsWith("_c_cst;VSC1Pref;1;1;VSC1Pref,"));
        // A device's pins past EMTP's 100 characters go on after a pin's comma.
        assertThat(EmtpBlackBoxes.header("_cm_dll;VSC12_BBX;10;10;", List.of("VSC12Ma", "VSC12Mb", "VSC12Mc", "VSC12Va", "VSC12Vb", "VSC12Vc",
                "VSC12Ia", "VSC12Ib", "VSC12Ic", "VSC12Vdc"))).containsExactly(
                "_cm_dll;VSC12_BBX;10;10;VSC12Ma,VSC12Mb,VSC12Mc,VSC12Va,VSC12Vb,VSC12Vc,VSC12Ia,VSC12Ib,VSC12Ic,", "VSC12Vdc,");
        // Blocked, it is told so; deblocked, through that input back to 0 (upstream's 3837a194) - refused to a black box that does not read
        // it, never told it was blocked.
        EmtpNetlists.write(vscBench("transformers-blackbox"), tempDir.resolve("blocked"), SETTINGS, List.of(new ConverterBlocking("VSC1", 0.3)));
        List<EmtEvent> deblocking = List.of(new ConverterBlocking("VSC1", 0.3), new ConverterDeblocking("VSC1", 0.4));
        List<String> deblocked = Files.readAllLines(EmtpNetlists.write(vscBench("transformers-blackbox"), tempDir.resolve("deblocked"), SETTINGS, deblocking),
                StandardCharsets.ISO_8859_1);
        assertThat(deblocked).as("the deblocked flag").anyMatch(line -> line.startsWith("_c_fu;VSC1_DEB;"));
        Network unaware = vscBench("blackbox");
        VoltageSourceConverter converter = unaware.getVoltageSourceConverter("VSC1");
        BlackBoxModel<VoltageSourceConverter> model = BlackBoxModels.of(converter);
        converter.addExtension(BlackBoxModel.class, new BlackBoxModel<>(model.getScope(), model.getElectricalInterface(), model.getSampleTime(),
                model.getArtifacts(), model.getParameters(), model.getInitialValues(),
                model.getInputs().stream().filter(input -> input.quantity() != BlackBoxQuantity.CONVERTER_BLOCKED).toList(), model.getOutputs()));
        assertThatThrownBy(() -> EmtpNetlists.write(unaware, tempDir.resolve("unaware"), SETTINGS, deblocking))
                .isInstanceOf(PowsyblException.class).hasMessageContaining("a black box that does not read its blocking");
    }

    /** A whole converter's DLL device: its three EMFs per unit and its DC current out - the EMFs taken as they are, the DC current on its
     * rating over the DC voltage base in place of the EMFs' power over the DC voltage -, the same inputs as a control's, whether it is
     * blocked among them. */
    @Test
    void writesTheWholeConvertersDllDevice(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(gridFormingBench("-converter-blackbox"), tempDir, SETTINGS), StandardCharsets.ISO_8859_1);

        assertThat(tempDir.resolve("gfm_converter_win32.dll")).as("the DLL copied beside the netlist").exists();
        int device = lines.indexOf("_cm_dll;VSC2_BBX;12;12;VSC2Ma,VSC2Mb,VSC2Mc,VSC2Idc,VSC2Va,VSC2Vb,VSC2Vc,VSC2Ia,VSC2Ib,VSC2Ic,");
        assertThat(device).as("the DLL's device").isNotNegative();
        // Never blocked here: told so by a constant 0.
        assertThat(lines.subList(device + 1, device + 3)).containsExactly("VSC2Vdc,VSC2Blocked,", "4,8,3,S0,");
        int emf = lines.indexOf("_c_fu;VSC2Ea;3;3;VSC2Ea,VSC2Ma,VSC2Vdc,");
        assertThat(lines.get(emf + 2)).isEqualTo("u[1]+0*u[2]");
        int dcCurrent = lines.indexOf("_c_fu;VSC2_IDCF;4;4;VSC2_IDCS,VSC2Idc,VSC2_VDP,VSC2_VDR,");
        assertThat(lines.get(dcCurrent + 2)).isEqualTo("(u[1]*500.0000000000000+0*(u[2]-u[3]))");
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxConverterControlRunsAsItsWhiteModel} in EMTP: example 2's VSC1 under
     * the core of its grid-following control as this backend writes it and as {@code gfl_vsc_win32.dll}, phase A of B1 faulted from 0.3 to
     * 0.35 s; held to each other as Kestrel holds them - the bus voltages within 2e-4, the powers and DC voltages 3e-3, P and Q as drawn
     * on both sides ({@link #instantaneous}) -, but the bus voltages in the fault within 3e-4: the DLL's indices,
     * turned a step on in alpha-beta ({@link EmtpBlackBoxes#converterControl}), turn the fault's negative sequence the wrong way, as
     * upstream's ATP, PSCAD and Xyce turn it (Xyce 2.5e-4).
     *
     * <p>Run 2026-11-22: the bus voltages 1.5e-8 before the fault, 2.6e-4 in it, 2.4e-6 just after, 3e-7 at 0.77 s; VSC1's P and Q 1e-6
     * before, 2.5e-3 in the fault, 1.3e-5 at 0.77 s - 2.4e-3 in the fault as drawn (2026-12-07).
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxConverterControlRunsAsItsWhiteModel() {
        BusFault fault = new BusFault("FLTA", "B1", 'A', 0.3, 0.35, FaultClearing.AT_CURRENT_ZERO);
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(vscBench("blackbox"), Path.of("target", "emtp", "black-box-gfl"), SETTINGS,
                List.of(fault)), EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(vscBench("gfl"), Path.of("target", "emtp", "black-box-gfl-white"), SETTINGS,
                List.of(fault)), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.20, 0.22}, {0.32, 0.34}, {0.45, 0.47}, {0.76, 0.78}}) {
            for (String[] phase : new String[][] {{"B1", "A"}, {"B1", "B"}, {"B2", "A"}}) {
                String scope = EmtpNetlistWriter.voltageScope(phase[0], phase[1].charAt(0));
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "%s%s %.2f-%.2f s: black box %+.2e off white%n", phase[0], phase[1], window[0], window[1],
                        actual / expected - 1.0);
                double tolerance = window[0] > 0.3 && window[1] < 0.35 ? 3e-4 : 2e-4;
                softly.assertThat(actual).as("%s%s, %s-%s s", phase[0], phase[1], window[0], window[1]).isCloseTo(expected, within(tolerance * expected));
            }
            for (String signal : List.of("VSC1_P", "VSC1_Q", "VSC1_VDC", "VSC2_P", "VSC2_VDC")) {
                double expected = white.mean(instantaneous(signal), window[0], window[1]);
                double actual = blackBox.mean(instantaneous(signal), window[0], window[1]);
                System.out.printf(Locale.ROOT, "%s %.2f-%.2f s: white %.6f, black box %+.2e%n", signal, window[0], window[1], expected, actual - expected);
                softly.assertThat(actual).as("%s, %s-%s s", signal, window[0], window[1]).isCloseTo(expected, within(3e-3));
            }
        }
        softly.assertAll();
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxMachineRunsAsItsWhiteModel} in EMTP: the two-bus bench's held
     * subtransient machine as this backend writes it - EMTP's own machine, in the exact definitions - and as {@code sub_machine_win32.dll},
     * the same machine in the classical ones behind the voltage this backend builds, phase A of B2 faulted from 0.3 to 0.4 s; the bus
     * voltages within 2.5e-4, as upstream's ATP holds its black box to its own machine (2.4e-4 in the fault) - not the same equations
     * written twice, as Kestrel's and Xyce's are.
     *
     * <p>Run 2026-11-22: 5.6e-5 in the first period, 4.2e-5 before the fault, 1.9e-4 in it, 1e-4 at worst after it; the angles within
     * 0.006 degree before the fault, 0.03 after it, held within 0.05.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxMachineRunsAsItsWhiteModel() {
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxMachine()),
                Path.of("target", "emtp", "black-box-machine"), SETTINGS, List.of(FAULT)), EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithHeldSubtransientMachine()),
                Path.of("target", "emtp", "black-box-machine-white"), SETTINGS, List.of(FAULT)), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.0, 0.02}, {0.20, 0.22}, {0.32, 0.34}, {0.45, 0.47}, {0.60, 0.62}, {0.76, 0.78}}) {
            for (String[] phase : new String[][] {{"B1", "A"}, {"B1", "B"}, {"B2", "A"}}) {
                String scope = EmtpNetlistWriter.voltageScope(phase[0], phase[1].charAt(0));
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "%s%s %.2f-%.2f s: black box %+.2e off white%n", phase[0], phase[1], window[0], window[1],
                        actual / expected - 1.0);
                softly.assertThat(actual).as("%s%s, %s-%s s", phase[0], phase[1], window[0], window[1]).isCloseTo(expected, within(MACHINE_TOLERANCE * expected));
                double angleOff = Math.toDegrees(blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).angleRadians()
                        - white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).angleRadians());
                System.out.printf(Locale.ROOT, "%s%s %.2f-%.2f s: black box %+.4f degree off white%n", phase[0], phase[1], window[0], window[1], angleOff);
                softly.assertThat(angleOff).as("%s%s, %s-%s s, degrees", phase[0], phase[1], window[0], window[1]).isCloseTo(0.0, within(0.05));
            }
        }
        softly.assertAll();
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxMachineRunsUnderTypedRegulatorsAsItsWhiteModel} in EMTP: the two-bus
     * bench's subtransient machine under its simplified AVR and PSS1A as this backend writes them, and as {@code sub_machine_field_win32.dll}
     * under the same regulators written around it ({@link EmtpBlackBoxes}), phase A of B2 faulted from 0.3 to 0.4 s: the bus voltages
     * within 3e-4, the angles 0.05 degree - EMTP's machine in the exact definitions, the DLL's in the classical ones.
     *
     * <p>Run 2026-11-22: 6e-5 in the first period, 9e-7 before the fault, 2.2e-4 at worst in it, 7.4e-5 after; the angles within 0.013
     * degree; the black box's field voltage at its ceiling, 5, from the fault to 0.62 s.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxMachineRunsUnderTypedRegulatorsAsItsWhiteModel() {
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(
                ExampleNetworks.createTwoBusNetworkWithBlackBoxMachineAndTypedRegulators()), Path.of("target", "emtp", "black-box-machine-regulated"), SETTINGS,
                List.of(FAULT)), EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithRegulatedSubtransientMachine()),
                Path.of("target", "emtp", "black-box-machine-regulated-white"), SETTINGS, List.of(FAULT)), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.0, 0.02}, {0.20, 0.22}, {0.32, 0.34}, {0.45, 0.47}, {0.60, 0.62}, {0.76, 0.78}}) {
            for (String[] phase : new String[][] {{"B1", "A"}, {"B1", "B"}, {"B2", "A"}}) {
                String scope = EmtpNetlistWriter.voltageScope(phase[0], phase[1].charAt(0));
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double angleOff = Math.toDegrees(blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).angleRadians()
                        - white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).angleRadians());
                System.out.printf(Locale.ROOT, "regulated %s%s %.2f-%.2f s: black box %+.2e, %+.4f degree off white%n", phase[0], phase[1], window[0], window[1],
                        actual / expected - 1.0, angleOff);
                softly.assertThat(actual).as("%s%s, %s-%s s", phase[0], phase[1], window[0], window[1]).isCloseTo(expected, within(REGULATED_TOLERANCE * expected));
                softly.assertThat(angleOff).as("%s%s, %s-%s s, degrees", phase[0], phase[1], window[0], window[1]).isCloseTo(0.0, within(0.05));
            }
            System.out.printf(Locale.ROOT, "regulated Efd %.2f-%.2f s: black box %.5f%n", window[0], window[1], blackBox.mean("control:GENEfd", window[0], window[1]));
        }
        softly.assertAll();
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#thePreInitialisedBlackBoxMachineRunsAsTheOneInitialisedOnTheLoadFlow} ({@code d6df9893})
     * in EMTP: the reference machine at rest, {@code sub_machine_rest_win32.dll}, brought onto the load flow by upstream's
     * pre-initialisation wrapper - its field voltage found, its mechanical power the load flow's -, against the same machine initialised
     * by its own data, {@code sub_machine_field_win32.dll}, under the same typed regulators through the bench's fault: the bus voltages
     * and the field current within 2e-4, as upstream holds them; the angles within 0.05 degree.
     *
     * <p>Run 2026-12-17: the wrapper settled 10.3 s into the binary's clock, at a field voltage of 2.665, as upstream's; the buses 7.1e-5
     * off in the first period - Kestrel's 6.1e-5 -, 1.6e-5 after, the fault's included; the field current 5.4e-5; the angles drifting to
     * 0.023 degree at 0.78 s, the wrapper's power 3.7e-5 off the load flow's and no governor. The field voltage 0.7% over in the first
     * period, the typed AVR's state from the wrapper's Efd0 - upstream's PSCAD 0.8% after its release. With the wrapper's circuit on the
     * bus's own angle rather than a step back, as the DLL reads it, the buses settled 0.38 degree off.
     */
    @Test
    @Tag("emtp")
    void thePreInitialisedBlackBoxMachineRunsAsTheOneInitialisedOnTheLoadFlow() throws IOException {
        Path directory = Path.of("target", "emtp", "black-box-machine-preinit");
        EmtpOutput rest = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithPreInitialisedBlackBoxMachine()),
                directory, SETTINGS, List.of(FAULT)), EmtpSettings.defaults()).output();
        EmtpOutput loadFlow = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(
                ExampleNetworks.createTwoBusNetworkWithBlackBoxMachineAndTypedRegulators()), Path.of("target", "emtp", "black-box-machine-preinit-field"),
                SETTINGS, List.of(FAULT)), EmtpSettings.defaults()).output();
        assertThat(directory.resolve("simuemt_preinit_GEN.log")).content().startsWith("settled ").contains("\nfield ");
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.0, 0.02}, {0.20, 0.22}, {0.32, 0.34}, {0.45, 0.47}, {0.60, 0.62}, {0.76, 0.78}}) {
            for (String[] phase : new String[][] {{"B1", "A"}, {"B1", "B"}, {"B2", "A"}}) {
                String scope = EmtpNetlistWriter.voltageScope(phase[0], phase[1].charAt(0));
                double expected = loadFlow.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = rest.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double angleOff = Math.toDegrees(rest.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).angleRadians()
                        - loadFlow.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).angleRadians());
                System.out.printf(Locale.ROOT, "pre-initialised %s%s %.2f-%.2f s: %+.2e, %+.4f degree off the field-initialised%n", phase[0], phase[1],
                        window[0], window[1], actual / expected - 1.0, angleOff);
                softly.assertThat(actual).as("%s%s, %s-%s s", phase[0], phase[1], window[0], window[1]).isCloseTo(expected, within(2e-4 * expected));
                softly.assertThat(angleOff).as("%s%s, %s-%s s, degrees", phase[0], phase[1], window[0], window[1]).isCloseTo(0.0, within(0.05));
            }
            double ifd = loadFlow.mean("control:GEN_IFD", window[0], window[1]);
            System.out.printf(Locale.ROOT, "pre-initialised Ifd %.2f-%.2f s: %.6f, field-initialised %.6f; Efd %.5f, %.5f%n", window[0], window[1],
                    rest.mean("control:GEN_IFD", window[0], window[1]), ifd, rest.mean("control:GENEfd", window[0], window[1]),
                    loadFlow.mean("control:GENEfd", window[0], window[1]));
            softly.assertThat(rest.mean("control:GEN_IFD", window[0], window[1])).as("Ifd, %s-%s s", window[0], window[1])
                    .isCloseTo(ifd, within(2e-4 * Math.abs(ifd)));
        }
        softly.assertAll();
    }

    private static final double MACHINE_TOLERANCE = 2.5e-4;
    private static final double REGULATED_TOLERANCE = 3e-4;

    /**
     * The black boxes on the rotor's speed ({@code 4295f31d}): {@code tgov1_win32.dll} on the machine's observed speed, its power driving
     * the mass's ({@code Pm_1}), Pm0 its one initial value; {@code pss1a_win32.dll} on the speed, its output the typed AVR's stabilizing
     * input; {@code avr_pss1a_win32.dll} on the terminal voltage and the speed, the field voltage and the stabilizer's output out.
     */
    @Test
    void writesTheDllDevicesReadingTheSpeed(@TempDir Path tempDir) throws IOException {
        Network governed = ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxGovernor());
        List<String> governor = Files.readAllLines(EmtpNetlists.write(governed, tempDir.resolve("governor"), SETTINGS), StandardCharsets.ISO_8859_1);
        assertThat(tempDir.resolve("governor").resolve("tgov1_win32.dll")).exists();
        int device = governor.indexOf("_cm_dll;GEN_BBX;3;3;GEN_BBPM,GEN_Omega_1,GEN_BBX_DPref,");
        assertThat(device).as("the governor's device").isNotNegative();
        assertThat(governor.get(device + 1)).isEqualTo("1,2,3,S0,");
        assertThat(governor).contains("_c_fu;GEN_PM;2;2;GEN_Pm_1,GEN_BBPM,").anyMatch(line -> line.startsWith("_SM;GENa;") && line.contains("GEN_Pm_1,GEN_Vf,"));
        double pm0 = MachineInitialState.subtransient(governed.getGenerator("GEN"), (SubtransientMachineModel) governed.getGenerator("GEN")
                .getExtension(com.powsybl.simuemt.extensions.GeneratorModel.class), 0.0).mechanicalPower();
        // Past the two paths, the 19 options, the input's accumulation flag and the initial-output pins' flag: its initial output, its eight
        // parameters, then Pm0, then nine "variable" flags.
        List<String> data = governor.subList(device + 4, governor.size());
        List<String> rest = data.subList(1 + Integer.parseInt(data.get(0)), data.size());
        List<String> options = rest.subList(1 + Integer.parseInt(rest.get(0)), rest.size());
        assertThat(options.subList(19, 22)).containsExactly("0", "0", "0");
        assertThat(Double.parseDouble(options.get(22))).isCloseTo(pm0, within(1e-12));
        assertThat(options.subList(23, 31).stream().map(Double::parseDouble).toList()).containsExactly(0.05, 0.5, 0.0, 1.1, 2.0, 10.0, 0.0, 0.02);
        assertThat(Double.parseDouble(options.get(31))).isCloseTo(pm0, within(1e-12));
        assertThat(options.subList(32, 41)).containsOnly("0");

        List<String> pss = Files.readAllLines(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxPss()),
                tempDir.resolve("pss"), SETTINGS), StandardCharsets.ISO_8859_1);
        assertThat(tempDir.resolve("pss").resolve("pss1a_win32.dll")).exists();
        assertThat(pss).contains("_cm_dll;GEN_BBX;2;2;GEN_VS,GEN_Omega_1,", "_c_fu;GEN_VERR;4;4;GEN_VERR,GEN_vd,GEN_vq,GEN_VS,")
                .noneMatch(line -> line.startsWith("_c_fs;GEN_XW;"));

        List<String> avrPss = Files.readAllLines(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAndPss()),
                tempDir.resolve("avr-pss"), SETTINGS), StandardCharsets.ISO_8859_1);
        assertThat(tempDir.resolve("avr-pss").resolve("avr_pss1a_win32.dll")).exists();
        int avr = avrPss.indexOf("_cm_dll;GEN_BBX;5;5;GEN_Vf,GEN_VS,GEN_VT,GEN_Omega_1,GEN_BBX_DVref,");
        assertThat(avr).as("the excitation's device").isNotNegative();
        assertThat(avrPss.get(avr + 1)).isEqualTo("2,3,3,S0,");
        assertThat(avrPss).contains("_c_fu;GEN_P1VS;2;2;GEN_P1VS,GEN_VS,").anyMatch(line -> line.startsWith("_SM;GENa;") && line.contains("GEN_Omega_1,"));
    }

    /**
     * The black-box excitation with the turbine-governor inside it ({@code d4e647ca}): {@code avr_tgov1_win32.dll} on the terminal voltage,
     * the disabled stabilizer's output held at 0 and the speed, its field voltage on the machine's and its power on the mass's ({@code Pm_1}),
     * Vt0, Efd0 and Pm0 its initial values; no second device for the governor.
     */
    @Test
    void writesTheExcitationWithTheGovernorsDllDevice(@TempDir Path tempDir) throws IOException {
        Network network = ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAndGovernor());
        List<String> netlist = Files.readAllLines(EmtpNetlists.write(network, tempDir, SETTINGS), StandardCharsets.ISO_8859_1);
        assertThat(tempDir.resolve("avr_tgov1_win32.dll")).exists();
        int device = netlist.indexOf("_cm_dll;GEN_BBX;7;7;GEN_Vf,GEN_BBPM,GEN_VT,GEN_BBX_Vs,GEN_Omega_1,GEN_BBX_DVref,GEN_BBX_DPref,");
        assertThat(device).as("the black box's device").isNotNegative();
        assertThat(netlist.get(device + 1)).isEqualTo("2,5,3,S0,");
        assertThat(netlist.stream().filter(line -> line.startsWith("_cm_dll;"))).hasSize(1);
        assertThat(netlist).contains("_c_fu;GEN_PM;2;2;GEN_Pm_1,GEN_BBPM,", "_c_fu;GEN_EFD;2;2;GEN_EFD,GEN_Vf,")
                .anyMatch(line -> line.startsWith("_SM;GENa;") && line.contains("GEN_Pm_1,GEN_Vf,"));
        MachineInitialState initial = MachineInitialState.subtransient(network.getGenerator("GEN"), (SubtransientMachineModel) network.getGenerator("GEN")
                .getExtension(com.powsybl.simuemt.extensions.GeneratorModel.class), 0.0);
        // Past the two paths, the 19 options, the three inputs' accumulation flags and the initial-output pins' flag: its two initial outputs,
        // its twelve parameters, then Vt0, Efd0 and Pm0, then fifteen "variable" flags.
        List<String> data = netlist.subList(device + 4, netlist.size());
        List<String> rest = data.subList(1 + Integer.parseInt(data.get(0)), data.size());
        List<String> options = rest.subList(1 + Integer.parseInt(rest.get(0)), rest.size());
        assertThat(options.subList(19, 25)).containsOnly("0");
        assertThat(Double.parseDouble(options.get(25))).isCloseTo(initial.efd(), within(1e-12));
        assertThat(Double.parseDouble(options.get(26))).isCloseTo(initial.mechanicalPower(), within(1e-12));
        assertThat(options.subList(27, 39).stream().map(Double::parseDouble).toList())
                .containsExactly(200.0, 0.02, -5.0, 5.0, 0.05, 0.5, 0.0, 1.1, 2.0, 10.0, 0.0, 0.02);
        assertThat(Double.parseDouble(options.get(39))).isCloseTo(initial.terminalVoltage(), within(1e-12));
        assertThat(Double.parseDouble(options.get(40))).isCloseTo(initial.efd(), within(1e-12));
        assertThat(Double.parseDouble(options.get(41))).isCloseTo(initial.mechanicalPower(), within(1e-12));
        assertThat(options.subList(42, 57)).containsOnly("0");
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxPssRunsAsItsWhiteModel} in EMTP: the regulated machine's PSS1A as this
     * backend writes it and as {@code pss1a_win32.dll} on the same simplified AVR, phase A of B2 faulted from 0.3 to 0.4 s; Vs and the bus
     * voltages held as Kestrel holds them, 1e-4 and 5e-6.
     *
     * <p>Run 2026-11-25, Vs up to 0.088: Vs within 7.2e-7, the bus voltages 6.5e-7 - the DLL fed the step's own speed, where Kestrel feeds
     * it a step late (4.8e-5).
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxPssRunsAsItsWhiteModel() {
        compareRegulated("black-box-pss", ExampleNetworks.createTwoBusNetworkWithBlackBoxPss(), 1e-4, 5e-6);
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxAvrWithItsPssRunsAsItsWhiteModels} in EMTP: the regulated machine's
     * simplified AVR and PSS1A as this backend writes them and as {@code avr_pss1a_win32.dll}, phase A of B2 faulted from 0.3 to 0.4 s; Vs
     * and the bus voltages held as Kestrel holds them, 1.3e-4 and 6e-5.
     *
     * <p>Run 2026-11-25: Vs within 3.1e-6, the bus voltages 3.4e-6 (Kestrel 6.6e-5 and 2.9e-5).
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxAvrWithItsPssRunsAsItsWhiteModels() {
        compareRegulated("black-box-avr-pss", ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAndPss(), 1.3e-4, 6e-5);
    }

    private static void compareRegulated(String name, Network blackBoxNetwork, double vsTolerance, double voltageTolerance) {
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(blackBoxNetwork), Path.of("target", "emtp", name), SETTINGS,
                List.of(FAULT)), EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithRegulatedSubtransientMachine()),
                Path.of("target", "emtp", name + "-white"), SETTINGS, List.of(FAULT)), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.20, 0.22}, {0.32, 0.34}, {0.45, 0.47}, {0.60, 0.62}, {0.76, 0.78}}) {
            double vs = white.mean("control:GEN_P1VS", window[0], window[1]);
            double actualVs = blackBox.mean("control:GEN_P1VS", window[0], window[1]);
            System.out.printf(Locale.ROOT, "%s Vs %.2f-%.2f s: white %+.6f, black box %+.2e%n", name, window[0], window[1], vs, actualVs - vs);
            softly.assertThat(actualVs).as("Vs, %s-%s s", window[0], window[1]).isCloseTo(vs, within(vsTolerance));
            for (String[] phase : new String[][] {{"B1", "A"}, {"B1", "B"}, {"B2", "A"}}) {
                String scope = EmtpNetlistWriter.voltageScope(phase[0], phase[1].charAt(0));
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "%s %s%s %.2f-%.2f s: black box %+.2e off white%n", name, phase[0], phase[1], window[0], window[1],
                        actual / expected - 1.0);
                softly.assertThat(actual).as("%s%s, %s-%s s", phase[0], phase[1], window[0], window[1]).isCloseTo(expected, within(voltageTolerance * expected));
            }
        }
        softly.assertAll();
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxGovernorRunsAsItsWhiteModel} in EMTP, but through a fault - EMTP
     * steps no load -: the islanded machine's TGOV1 as this backend writes it and as {@code tgov1_win32.dll}, phase A of B2 faulted from
     * 0.3 to 0.4 s, run 3 s; the power, the speed and the bus voltages held as Kestrel holds them, 2e-6, 2.5e-7 and 6e-6.
     *
     * <p>Run 2026-11-25, the speed up to 6.2e-3 pu, the power from 1.006 to 0.984 pu: the power within 7.8e-9, the speed 3.8e-10, the bus
     * voltages 4.3e-10 - both on the same Pm0 and the same machine, the DLL fed the step's own speed.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxGovernorRunsAsItsWhiteModel() {
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, 3.0, FREQUENCY);
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxGovernor()),
                Path.of("target", "emtp", "black-box-governor"), settings, List.of(FAULT)), EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithTgov1()),
                Path.of("target", "emtp", "black-box-governor-white"), settings, List.of(FAULT)), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.20, 0.22}, {0.32, 0.34}, {0.45, 0.47}, {1.00, 1.02}, {2.00, 2.02}, {2.96, 2.98}}) {
            double pm = white.mean("control:GEN_PM", window[0], window[1]);
            double dw = white.mean("control:GEN_DW", window[0], window[1]);
            double actualPm = blackBox.mean("control:GEN_PM", window[0], window[1]);
            double actualDw = blackBox.mean("control:GEN_DW", window[0], window[1]);
            System.out.printf(Locale.ROOT, "governor %.2f-%.2f s: white Pm %.6f Dw %+.3e, black box %+.2e %+.2e%n", window[0], window[1], pm, dw, actualPm - pm,
                    actualDw - dw);
            softly.assertThat(actualPm).as("Pm, %s-%s s", window[0], window[1]).isCloseTo(pm, within(2e-6));
            softly.assertThat(actualDw).as("Dw, %s-%s s", window[0], window[1]).isCloseTo(dw, within(2.5e-7));
            for (String bus : List.of("B1", "B2")) {
                String scope = EmtpNetlistWriter.voltageScope(bus, 'A');
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "governor %sA %.2f-%.2f s: black box %+.2e off white%n", bus, window[0], window[1], actual / expected - 1.0);
                softly.assertThat(actual).as("%sA, %s-%s s", bus, window[0], window[1]).isCloseTo(expected, within(6e-6 * expected));
            }
        }
        softly.assertAll();
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxAvrWithItsGovernorTakesTheReferenceStepsAsItsWhiteModels} ({@code
     * 71a4d92a}) in EMTP, through the fault in place of the load rejection: {@code avr_tgov1_win32.dll} and the white simplified AVR and
     * TGOV1, the voltage reference up 0.02 pu at 2.5 s and the power reference up 0.05 pu at 3 s, run 5 s - the black box's steps on its
     * deviation inputs, the white models' on their references. Held as the fault alone ({@link
     * #theReferenceBlackBoxAvrWithTheGovernorRunsAsItsWhiteModels}); the steps taken: the bus voltage some x1.02 just before the power
     * step against the unstepped run, the speed up past the voltage step's alone at the end.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxAvrWithItsGovernorTakesTheReferenceStepsAsItsWhiteModels() {
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, 5.0, FREQUENCY);
        List<EmtEvent> steps = List.of(FAULT, new VoltageReferenceStep("GEN", 2.5, 0.02), new PowerReferenceStep("GEN", 3.0, 0.05));
        EmtpOutput blackBox = runTwoBus(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAndGovernor(), "black-box-avr-governor-steps", settings, steps);
        EmtpOutput white = runTwoBus(ExampleNetworks.createTwoBusNetworkWithAvrAndTgov1(), "black-box-avr-governor-steps-white", settings, steps);
        EmtpOutput unstepped = runTwoBus(ExampleNetworks.createTwoBusNetworkWithAvrAndTgov1(), "black-box-avr-governor-unstepped", settings, List.of(FAULT));
        EmtpOutput voltageOnly = runTwoBus(ExampleNetworks.createTwoBusNetworkWithAvrAndTgov1(), "black-box-avr-governor-voltage-step", settings,
                steps.subList(0, 2));
        String b1 = EmtpNetlistWriter.voltageScope("B1", 'A');
        double voltage = blackBox.fundamentalPhasor(b1, FREQUENCY, 2.90, 2.98).magnitude() / unstepped.fundamentalPhasor(b1, FREQUENCY, 2.90, 2.98).magnitude();
        double speed = blackBox.mean("control:GEN_DW", 4.90, 4.98) - voltageOnly.mean("control:GEN_DW", 4.90, 4.98);
        System.out.printf(Locale.ROOT, "avr-governor steps: voltage x %.6f at 2.9 s, speed %+.6f pu at 4.9 s%n", voltage, speed);
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(voltage).as("bus voltage, stepped over unstepped").isCloseTo(1.02, within(0.005));
        softly.assertThat(speed).as("speed, stepped less the voltage step's alone").isGreaterThan(2e-4);
        for (double[] window : new double[][] {{0.20, 0.22}, {0.45, 0.47}, {2.40, 2.42}, {2.56, 2.58}, {2.96, 2.98}, {3.06, 3.08}, {4.90, 4.98}}) {
            double pm = white.mean("control:GEN_PM", window[0], window[1]);
            double dw = white.mean("control:GEN_DW", window[0], window[1]);
            double actualPm = blackBox.mean("control:GEN_PM", window[0], window[1]);
            double actualDw = blackBox.mean("control:GEN_DW", window[0], window[1]);
            System.out.printf(Locale.ROOT, "avr-governor steps %.2f-%.2f s: white Pm %.6f Dw %+.3e, black box %+.2e %+.2e%n", window[0], window[1], pm, dw,
                    actualPm - pm, actualDw - dw);
            softly.assertThat(actualPm).as("Pm, %s-%s s", window[0], window[1]).isCloseTo(pm, within(2e-6));
            softly.assertThat(actualDw).as("Dw, %s-%s s", window[0], window[1]).isCloseTo(dw, within(2.5e-7));
            for (String bus : List.of("B1", "B2")) {
                String scope = EmtpNetlistWriter.voltageScope(bus, 'A');
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "avr-governor steps %sA %.2f-%.2f s: black box %+.2e off white%n", bus, window[0], window[1],
                        actual / expected - 1.0);
                softly.assertThat(actual).as("%sA, %s-%s s", bus, window[0], window[1]).isCloseTo(expected, within(1e-5 * expected));
            }
        }
        softly.assertAll();
    }

    private static EmtpOutput runTwoBus(Network network, String name, EmtpSimulationSettings settings, List<EmtEvent> events) {
        return EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(network), Path.of("target", "emtp", name), settings, events),
                EmtpSettings.defaults()).output();
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest} on the excitation with the turbine-governor inside it, in EMTP through a fault - EMTP
     * steps no load -: the islanded machine's simplified AVR and TGOV1 as this backend writes them and as {@code avr_tgov1_win32.dll}, phase
     * A of B2 faulted from 0.3 to 0.4 s, run 3 s; the power, the speed and the bus voltages held as the governor alone's, the bus voltages
     * 1e-5 for the AVR's part.
     *
     * <p>Run 2026-11-26, the speed up to 4.8e-3 pu, the power from 1.006 to 0.987 pu: the power within 5.9e-7, the speed 1.4e-7, the bus
     * voltages 5.4e-6 - the DLL fed the step's own inputs.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxAvrWithTheGovernorRunsAsItsWhiteModels() {
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, 3.0, FREQUENCY);
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAndGovernor()),
                Path.of("target", "emtp", "black-box-avr-and-governor"), settings, List.of(FAULT)), EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithAvrAndTgov1()),
                Path.of("target", "emtp", "black-box-avr-and-governor-white"), settings, List.of(FAULT)), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.20, 0.22}, {0.32, 0.34}, {0.45, 0.47}, {1.00, 1.02}, {2.00, 2.02}, {2.96, 2.98}}) {
            double pm = white.mean("control:GEN_PM", window[0], window[1]);
            double dw = white.mean("control:GEN_DW", window[0], window[1]);
            double actualPm = blackBox.mean("control:GEN_PM", window[0], window[1]);
            double actualDw = blackBox.mean("control:GEN_DW", window[0], window[1]);
            System.out.printf(Locale.ROOT, "avr-governor %.2f-%.2f s: white Pm %.6f Dw %+.3e, black box %+.2e %+.2e%n", window[0], window[1], pm, dw,
                    actualPm - pm, actualDw - dw);
            softly.assertThat(actualPm).as("Pm, %s-%s s", window[0], window[1]).isCloseTo(pm, within(2e-6));
            softly.assertThat(actualDw).as("Dw, %s-%s s", window[0], window[1]).isCloseTo(dw, within(2.5e-7));
            for (String bus : List.of("B1", "B2")) {
                String scope = EmtpNetlistWriter.voltageScope(bus, 'A');
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "avr-governor %sA %.2f-%.2f s: black box %+.2e off white%n", bus, window[0], window[1], actual / expected - 1.0);
                softly.assertThat(actual).as("%sA, %s-%s s", bus, window[0], window[1]).isCloseTo(expected, within(1e-5 * expected));
            }
        }
        softly.assertAll();
    }

    /**
     * The excitation, its stabilizer and the turbine-governor in one black box ({@code 2c46b376}): {@code avr_pss1a_tgov1_win32.dll} on the
     * terminal voltage and the speed, its field voltage on the machine's, its power on the mass's ({@code Pm_1}), its stabilizer's output
     * recorded as a typed PSS1A's; one device.
     */
    @Test
    void writesTheExcitationWithItsPssAndTheGovernorsDllDevice(@TempDir Path tempDir) throws IOException {
        Network network = ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrPssAndGovernor());
        List<String> netlist = Files.readAllLines(EmtpNetlists.write(network, tempDir, SETTINGS), StandardCharsets.ISO_8859_1);
        assertThat(tempDir.resolve("avr_pss1a_tgov1_win32.dll")).exists();
        int device = netlist.indexOf("_cm_dll;GEN_BBX;7;7;GEN_Vf,GEN_BBPM,GEN_VS,GEN_VT,GEN_Omega_1,GEN_BBX_DVref,GEN_BBX_DPref,");
        assertThat(device).as("the black box's device").isNotNegative();
        assertThat(netlist.get(device + 1)).isEqualTo("3,4,3,S0,");
        assertThat(netlist.stream().filter(line -> line.startsWith("_cm_dll;"))).hasSize(1);
        assertThat(netlist).contains("_c_fu;GEN_PM;2;2;GEN_Pm_1,GEN_BBPM,", "_c_fu;GEN_EFD;2;2;GEN_EFD,GEN_Vf,", "_c_fu;GEN_P1VS;2;2;GEN_P1VS,GEN_VS,")
                .anyMatch(line -> line.startsWith("_SM;GENa;") && line.contains("GEN_Pm_1,GEN_Vf,"));
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxAvrWithItsPssAndGovernorRunsAsItsWhiteModels} ({@code 2c46b376}) in
     * EMTP, through a fault - EMTP steps no load -: the islanded machine's simplified AVR, PSS1A and TGOV1 as this backend writes them and
     * as {@code avr_pss1a_tgov1_win32.dll}, one device on the terminal voltage and the speed giving the field voltage, the power and the
     * stabilizer's output, phase A of B2 faulted from 0.3 to 0.4 s, run 3 s; the power, the speed, Vs and the bus voltages held as Kestrel
     * holds them, the bus voltages 1e-5 as the excitation with the governor alone's.
     *
     * <p>Run 2026-11-29, Vs up to 0.088: the power within 1.1e-6, the speed 2.4e-7, Vs 2.8e-6, the bus voltages 5.8e-6 - the DLL fed the
     * step's own inputs.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxAvrWithItsPssAndGovernorRunsAsItsWhiteModels() {
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, 3.0, FREQUENCY);
        Path blackBoxNetlist = EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrPssAndGovernor()),
                Path.of("target", "emtp", "black-box-avr-pss-governor"), settings, List.of(FAULT));
        EmtpOutput blackBox = EmtpRunner.run(blackBoxNetlist, EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithAvrPss1aAndTgov1()),
                Path.of("target", "emtp", "black-box-avr-pss-governor-white"), settings, List.of(FAULT)), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(blackBoxNetlist.resolveSibling("avr_pss1a_tgov1_win32.dll")).as("the DLL copied beside the netlist").exists();
        for (double[] window : new double[][] {{0.20, 0.22}, {0.32, 0.34}, {0.45, 0.47}, {1.00, 1.02}, {2.00, 2.02}, {2.96, 2.98}}) {
            for (String[] signal : new String[][] {{"GEN_PM", "2.5e-6"}, {"GEN_DW", "2.5e-7"}, {"GEN_P1VS", "5e-5"}}) {
                double expected = white.mean("control:" + signal[0], window[0], window[1]);
                double actual = blackBox.mean("control:" + signal[0], window[0], window[1]);
                System.out.printf(Locale.ROOT, "avr-pss-governor %s %.2f-%.2f s: white %+.6f, black box %+.2e%n", signal[0], window[0], window[1], expected,
                        actual - expected);
                softly.assertThat(actual).as("%s, %s-%s s", signal[0], window[0], window[1]).isCloseTo(expected, within(Double.parseDouble(signal[1])));
            }
            for (String bus : List.of("B1", "B2")) {
                String scope = EmtpNetlistWriter.voltageScope(bus, 'A');
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "avr-pss-governor %sA %.2f-%.2f s: black box %+.2e off white%n", bus, window[0], window[1], actual / expected - 1.0);
                softly.assertThat(actual).as("%sA, %s-%s s", bus, window[0], window[1]).isCloseTo(expected, within(1e-5 * expected));
            }
        }
        softly.assertAll();
    }

    /** Example 3's VSC2 under its grid-forming control: the core of it white ({@code -gfm}) or as {@code gfm_vsc_win32.dll} ({@code
     * -blackbox}), the whole of it as the flat files give it (no suffix) or as that DLL ({@code -full-blackbox}); or VSC2 whole, its
     * electrical part with that control, as {@code gfm_converter_win32.dll} ({@code -converter-blackbox}). */
    static Network gridFormingBench(String variant) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-infinite-buses-3" + variant, EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /*
     * The grid-forming comparisons since the current is turned on the limit's circle toward (E - v) / Zv's direction (upstream's
     * 6f9178d1, gfm_vsc and gfm_converter 1.4.0, EmtpGridFormingControls), the white control's virtual admittance stepped as the DLL's -
     * its rates, its limit and its reference from the state a step back -, P and Q compared as drawn instantaneously on both sides
     * ({@link #instantaneous}). Measured 2026-12-07 in EMTP, worst of the three benches: the bus voltages 1.9e-4 in the fault, 2e-5 out
     * of it; the means 1.7e-3 in the fault (VSC2's Q), VSC1's P 9.3e-3 in the core control's swing at 0.77 s; 5.2e-4 through an
     * out-of-phase reclosing, where upstream's Xyce, comparing the white control's lagged P and Q, is held to 1.7e-2. Each held to 1.5
     * times its gap. Solved within the step instead, the white control's current on the circle drifted from the DLL's: 9.6e-4, 1.8e-2
     * and, lagged, 1.24e-2 (2026-12-06).
     */
    private static final double GRID_FORMING_VOLTAGE = 3e-5;
    private static final double GRID_FORMING_FAULT_VOLTAGE = 3e-4;
    private static final double GRID_FORMING_MEAN = 1.5e-2;
    private static final double GRID_FORMING_FAULT_MEAN = 2.6e-3;
    private static final double GRID_FORMING_RECLOSING_MEAN = 8e-4;

    /** Phase A of VSC2's bus, the grid-forming converter's, as upstream's solver tests fault it. */
    private static final BusFault GRID_FORMING_FAULT = new BusFault("FLTA", "B2", 'A', 0.3, 0.35, FaultClearing.AT_CURRENT_ZERO);

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxGridFormingControlRunsAsItsWhiteModel} ({@code 4be43235}) in EMTP:
     * example 3's VSC2 under the core of its grid-forming control as this backend writes it and as {@code gfm_vsc_win32.dll}, phase A of B2
     * faulted from 0.3 to 0.35 s; held as Kestrel holds them out of the fault, but the bus voltages within 2e-5 and, in the fault, as the
     * grid-following DLL ({@link #theReferenceBlackBoxConverterControlRunsAsItsWhiteModel}): its indices turned a step on.
     *
     * <p>Run 2026-12-07 (DLLs 1.4.0, the current limit's direction upstream's {@code 6f9178d1}, the virtual admittance stepped as the
     * DLL's, P and Q compared as drawn): the bus voltages 2.1e-8 before the fault, 1.9e-4 in it, 1.6e-5 just after, 2e-5 at 0.77 s;
     * VSC2's P 3.5e-6 before, 1.6e-3 in the fault, 1.7e-3 in its virtual machine's swing at 0.77 s - VSC1's 9.3e-3 there -, its Q 1.5e-3
     * in the fault.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxGridFormingControlRunsAsItsWhiteModel() {
        compareGridForming("black-box-gfm", "-blackbox", "-gfm", "gfm_vsc_win32.dll");
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxWholeGridFormingControlRunsAsItsWhiteModel} ({@code c41ce582}) in
     * EMTP: example 3's whole grid-forming control - its steady-state current limit, its transient damping, its DC voltage droop - as this
     * backend writes it from the flat files and as {@code gfm_vsc_win32.dll}, phase A of B2 faulted from 0.3 to 0.35 s; held as the core's.
     *
     * <p>Run 2026-12-07: the bus voltages 9.6e-9 before the fault, 1.8e-4 in it, 9.1e-6 just after, 8.1e-7 at 0.77 s; VSC2's P 7.6e-7
     * before, 5e-4 in the fault, 4.5e-5 at 0.77 s, its Q 1.7e-3 in the fault, its DC voltage 8.3e-4 just after it.
     */
    @Test
    @Tag("emtp")
    void theWholeReferenceBlackBoxGridFormingControlRunsAsItsWhiteModel() {
        compareGridForming("black-box-gfm-full", "-full-blackbox", "", "gfm_vsc_win32.dll");
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxGridFormingControlCarriesTheIslandAsItsWhiteModel} ({@code 2e1fe126})
     * in EMTP: the island bench's BRK2 opened at 0.3 s, VSC2 left alone with its load under its whole grid-forming control, as {@code
     * gfm_vsc_win32.dll} and as the flat files give it, run 2 s; held as Kestrel holds them.
     *
     * <p>Run 2026-12-07: B2A within 9.7e-6, the means 1.9e-5 - Kestrel's 3.1e-7 and 8.7e-5 (2026-11-30).
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxGridFormingControlCarriesTheIslandAsItsWhiteModel() {
        compareIsland("black-box-gfm-island", "-full-blackbox", 2.0, List.of(SwitchOperation.opening("BRK2", 0.3)), 1.5e-5, 2e-3, 2e-3);
    }

    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#theReferenceBlackBoxGridFormingControlRidesAnOutOfPhaseReclosingAsItsWhiteModel} in EMTP:
     * BRK2 opened at 0.3 s and closed again at 0.8 s, out of phase, run 1.6 s; the means held as Kestrel holds them, but through the
     * reclosing's 200 ms rather than 100: VSC1's P is still 2e-3 off at 0.92-0.94 s, VSC2's swing settling back in step with the grid.
     *
     * <p>Run 2026-12-07: B2A within 9.7e-6 throughout; the means 5.2e-4 in the period after the reclosing, 1.9e-4 out of it - 1.13e-2
     * there, VSC2's Q, with the white control's lagged P and Q.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxGridFormingControlRidesAnOutOfPhaseReclosingAsItsWhiteModel() {
        compareIsland("black-box-gfm-reclosing", "-full-blackbox", 1.6, List.of(SwitchOperation.opening("BRK2", 0.3), SwitchOperation.closing("BRK2", 0.8)), 1.5e-5, 2e-3,
                GRID_FORMING_RECLOSING_MEAN);
    }

    /**
     * Upstream's {@code AtpBlackBoxTest#theReferenceBlackBoxGridFormingConverterRunsAsItsWhiteModel} ({@code fabd4f11}) in EMTP: example
     * 3's VSC2 whole - its electrical part with its whole grid-forming control - as {@code gfm_converter_win32.dll}, this backend building
     * its phase reactor and DC capacitor around the EMFs and the DC current it returns, against that control as the flat files give it,
     * phase A of B2 faulted from 0.3 to 0.35 s; held as the whole control's DLL ({@link
     * #theWholeReferenceBlackBoxGridFormingControlRunsAsItsWhiteModel}).
     *
     * <p>Run 2026-12-07: the bus voltages 1.1e-8 before the fault, 1.7e-4 in it, 7.6e-6 just after, 6.5e-7 at 0.77 s; VSC2's P 7.7e-7
     * before, 5.2e-4 in the fault, 3.4e-5 at 0.77 s, its Q 1.7e-3 in the fault, its DC voltage 1e-3 just after it; VSC1's P 6.2e-4 in the
     * fault - the control's DLL's 1.6e-4.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxGridFormingConverterRunsAsItsWhiteModel() {
        compareGridForming("black-box-gfm-converter", "-converter-blackbox", "", "gfm_converter_win32.dll");
    }

    /**
     * Upstream's {@code AtpBlackBoxTest#theReferenceBlackBoxGridFormingConverterCarriesTheIslandAsItsWhiteModel} ({@code fabd4f11}) in
     * EMTP: the island bench's BRK2 opened at 0.3 s, VSC2 whole as {@code gfm_converter_win32.dll}, run 2 s; held as the whole control's
     * DLL ({@link #theReferenceBlackBoxGridFormingControlCarriesTheIslandAsItsWhiteModel}).
     *
     * <p>Run 2026-12-07: B2A within 8.9e-6, the means 1.2e-4.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxGridFormingConverterCarriesTheIslandAsItsWhiteModel() {
        compareIsland("black-box-gfm-converter-island", "-converter-blackbox", 2.0, List.of(SwitchOperation.opening("BRK2", 0.3)), 1.5e-5, 2e-3, 2e-3);
    }

    /**
     * Upstream's {@code AtpBlackBoxTest#theReferenceBlackBoxGridFormingConverterRidesAnOutOfPhaseReclosingAsItsWhiteModel} ({@code
     * fabd4f11}) in EMTP: BRK2 opened at 0.3 s and closed again at 0.8 s, out of phase, VSC2 whole as {@code gfm_converter_win32.dll}, run
     * 1.6 s; held as the whole control's DLL ({@link #theReferenceBlackBoxGridFormingControlRidesAnOutOfPhaseReclosingAsItsWhiteModel}).
     *
     * <p>Run 2026-12-07: B2A within 8.9e-6 throughout; the means 5e-4 through the reclosing, 2.1e-4 out of it.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxGridFormingConverterRidesAnOutOfPhaseReclosingAsItsWhiteModel() {
        compareIsland("black-box-gfm-converter-reclosing", "-converter-blackbox", 1.6, List.of(SwitchOperation.opening("BRK2", 0.3),
                SwitchOperation.closing("BRK2", 0.8)), 1.5e-5, 2e-3, GRID_FORMING_RECLOSING_MEAN);
    }

    /** The island bench, VSC2 under its whole grid-forming control: white (no suffix) or as {@code gfm_vsc_win32.dll} ({@code
     * -full-blackbox}); or VSC2 whole as {@code gfm_converter_win32.dll} ({@code -converter-blackbox}). */
    static Network islandBench(String variant) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-island" + variant, EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /** {@code signal}'s recorded column - a converter's P and Q as drawn instantaneously ({@code control:<id>_PN}, {@code _QN}): the black
     * box's own are unfiltered, the white control's measured ones through its 1 ms lag, whose share of a 10 ms mean through a power step
     * (5.8e-2 of VSC2's P at the fault's onset, 1.1e-2 of its Q after a reclosing, 2026-12-07) the comparison would otherwise hold. */
    private static String instantaneous(String signal) {
        return "control:" + (signal.endsWith("_P") || signal.endsWith("_Q") ? signal + "N" : signal);
    }

    /** The island bench's {@code events} run to {@code runEnd}, the black box {@code blackBoxVariant} against the white control, every 20
     * ms but the periods BRK2 operates in: B2A within {@code voltage}, VSC2's P and Q and VSC1's P and DC voltage within {@code mean}, {@code throughReclosing} in
     * the 200 ms after a reclosing at 0.8 s. */
    private static void compareIsland(String name, String blackBoxVariant, double runEnd, List<EmtEvent> events, double voltage, double mean, double throughReclosing) {
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, runEnd, FREQUENCY);
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(islandBench(blackBoxVariant), Path.of("target", "emtp", name), settings, events),
                EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(islandBench(""), Path.of("target", "emtp", name + "-white"), settings, events),
                EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        String scope = EmtpNetlistWriter.voltageScope("B2", 'A');
        double worstVoltage = 0.0;
        double worstMean = 0.0;
        double worstReclosing = 0.0;
        for (double start = 0.02; start < runEnd - 1.0e-9; start += 0.02) {
            double end = start + 0.02;
            if (start < 0.3 + 1.0e-9 && end > 0.3 + 1.0e-9 || start < 0.8 + 1.0e-9 && end > 0.8 + 1.0e-9) {
                continue;
            }
            boolean reclosed = events.size() > 1 && start > 0.8 && start < 1.0 - 1.0e-9;
            double expected = white.fundamentalPhasor(scope, FREQUENCY, start, end).magnitude();
            double gap = Math.abs(blackBox.fundamentalPhasor(scope, FREQUENCY, start, end).magnitude() / expected - 1.0);
            worstVoltage = Math.max(worstVoltage, gap);
            softly.assertThat(gap).as("|B2A| from %.2f s", start).isLessThan(voltage);
            for (String signal : List.of("VSC2_P", "VSC2_Q", "VSC1_P", "VSC1_VDC")) {
                double difference = Math.abs(blackBox.mean(instantaneous(signal), start, end) - white.mean(instantaneous(signal), start, end));
                if (reclosed) {
                    worstReclosing = Math.max(worstReclosing, difference);
                } else {
                    worstMean = Math.max(worstMean, difference);
                }
                softly.assertThat(difference).as("%s from %.2f s", signal, start).isLessThan(reclosed ? throughReclosing : mean);
            }
        }
        System.out.printf(Locale.ROOT, "%s: |B2A| %.2e at worst, means %.2e, through the reclosing %.2e%n", name, worstVoltage, worstMean, worstReclosing);
        softly.assertAll();
    }

    /*
     * The blocked benches are examples 2 and 3 behind their converter transformers ({@code -transformers}, upstream's VscCommonModePath):
     * blockable, a converter's EMFs are centred on its DC midpoint, 250 kV on these monopoles, which, tied straight to the infinite buses'
     * earthed stars, drove some 70 kA of DC zero sequence through them (2026-12-03), unseen in P, Q and the fundamentals.
     */

    /** VSC2 of example 3 blocked by its order at 0.3 s, deblocked at 0.5 s. */
    private static final List<EmtEvent> DEBLOCKING_VSC2 = List.of(new ConverterBlocking("VSC2", 0.3), new ConverterDeblocking("VSC2", 0.5));
    /** VSC1 of example 2 - its power station - blocked by its order at 0.3 s, deblocked at 0.5 s. */
    private static final List<EmtEvent> DEBLOCKING_VSC1 = List.of(new ConverterBlocking("VSC1", 0.3), new ConverterDeblocking("VSC1", 0.5));

    /**
     * Upstream's {@code AtpBlackBoxTest#theReferenceBlackBoxWholeGridFormingControlRestartsAsItsWhiteModel} ({@code 3837a194}) in EMTP:
     * example 3's VSC2 as {@code gfm_vsc_win32.dll} with its whole grid-forming control blocked at 0.3 s, deblocked at 0.5 s - told so
     * through its {@code CONVERTER_BLOCKED} input, pre-synchronised while blocked, its currents and inner loop restarted from zero -
     * against that control as the flat files give it.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxWholeGridFormingControlRestartsAsItsWhiteModel() {
        compareDeblocked("black-box-gfm-full-deblocked", gridFormingBench("-transformers-full-blackbox"), gridFormingBench("-transformers"), DEBLOCKING_VSC2,
                List.of(new String[] {"B1", "A"}, new String[] {"B2", "A"}, new String[] {"B2", "B"}), DEBLOCKED_VOLTAGE, DEBLOCKED_MEAN);
    }

    /** The same, VSC2 whole as {@code gfm_converter_win32.dll}. */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxGridFormingConverterRestartsAsItsWhiteModel() {
        compareDeblocked("black-box-gfm-converter-deblocked", gridFormingBench("-transformers-converter-blackbox"), gridFormingBench("-transformers"),
                DEBLOCKING_VSC2,
                List.of(new String[] {"B1", "A"}, new String[] {"B2", "A"}, new String[] {"B2", "B"}), DEBLOCKED_VOLTAGE, DEBLOCKED_MEAN);
    }

    /**
     * Upstream's {@code AtpBlackBoxTest#theReferenceBlackBoxWholeConverterControlRestartsAsItsWhiteModel} ({@code 3837a194}) in EMTP:
     * example 2's converters as {@code gfl_vsc_win32.dll} 2.2, their whole grid-following control, VSC1 blocked at 0.3 s, deblocked at
     * 0.5 s - restarted from zero, its power ramped back from 0 at its recovery ramp's 2 pu/s - against that control as the flat files give
     * it.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxWholeConverterControlRestartsAsItsWhiteModel() {
        compareDeblocked("black-box-gfl-all-deblocked", vscBench("transformers-all-blackbox"), vscBench("transformers"), DEBLOCKING_VSC1,
                List.of(new String[] {"B1", "A"}, new String[] {"B1", "B"}, new String[] {"B2", "A"}), DEBLOCKED_VOLTAGE, DEBLOCKED_MEAN);
    }

    /**
     * The same converters, VSC1 under an overcurrent protection of 2 pu restarting it once ({@code AutomaticRestart(0.5, 0.02, 0.1, 1)}): a
     * 10 ohm fault on its DC terminal DC1P from 0.3 to 0.35 s trips it - the black box told so through its {@code CONVERTER_BLOCKED} input,
     * its running flag the protection's - and it restarts at 0.39 s, its power ramped back; against the white control so protected.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxWholeConverterControlTripsAndRestartsAsItsWhiteModel() {
        compareDeblocked("black-box-gfl-all-protected", protectedVsc1(vscBench("transformers-all-blackbox")), protectedVsc1(vscBench("transformers")),
                List.of(new DcFault("FDC", "DC1P", 10.0, 0.3, 0.35)),
                List.of(new String[] {"B1", "A"}, new String[] {"B1", "B"}, new String[] {"B2", "A"}), DEBLOCKED_VOLTAGE, DEBLOCKED_MEAN);
    }

    /**
     * The same converters unprotected through a 1 ohm fault on VSC1's DC terminal from 0.3 to 0.35 s, the DC voltage down to 0.02 pu:
     * each black box's EMF built back over its DC voltage floored as it divided by it ({@code BlackBoxModels#MODULATION_DC_VOLTAGE_FLOOR_PU},
     * upstream's {@code blackbox-modulation-dc-floor}), the EMF the control commands, as the white control's. Over the DC voltage itself,
     * the EMF a fraction of the command below the floor, VSC1's P rose to 2.9 pu and the run diverged 12 ms in.
     *
     * <p>Run 2026-12-07: the bus voltages within 4.8e-5 of the white control, the means 5.1e-3 (VSC2's DC voltage just after the fault) -
     * 2.8e-2 with the white control's lagged P (2026-12-06).
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxWholeConverterControlRidesADeepDcFaultAsItsWhiteModel() {
        compareDeblocked("black-box-gfl-all-dc-fault", vscBench("transformers-all-blackbox"), vscBench("transformers"),
                List.of(new DcFault("FDC", "DC1P", 1.0, 0.3, 0.35)),
                List.of(new String[] {"B1", "A"}, new String[] {"B1", "B"}, new String[] {"B2", "A"}), DEBLOCKED_VOLTAGE, DEBLOCKED_MEAN);
    }

    /**
     * Upstream's {@code b8a570ec} in EMTP: the symmetric monopole's two MMCs ({@code vsc-symmetric-monopole-mmc}) under {@code
     * gfl_vsc_win32.dll}, their whole grid-following control, driving their averagedMmcModel, against that control white; phase A of B1
     * faulted from 0.3 to 0.35 s, cleared at its current's zero; P and Q as drawn ({@link #instantaneous}), as upstream compares its
     * solvers' terminal powers.
     *
     * <p>Run 2026-12-21: at rest within 1e-6; in the fault the bus voltages 7.2e-4 (B1A), VSC1's Q 6.7e-3 - upstream's ATP DLL against
     * its TACS module 6.5e-3, Kestrel's DLL against the white control 3.5e-3 -, its P 8.3e-4, the DC voltages 1.6e-3 (VSC2's just after
     * the clearing). Held to 1.5 times that, as upstream. The controls' own measured P and Q part by 2.5e-2 just after the clearing: the
     * white DDSRF control's positive sequence through its filter, the black box's whole power.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxConverterControlDrivesAnMmcAsItsWhiteModel() {
        List<EmtEvent> fault = List.of(new BusFault("FLTA", "B1", 'A', 0.3, 0.35, FaultClearing.AT_CURRENT_ZERO));
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(mmcBench(true), Path.of("target", "emtp", "black-box-gfl-mmc"), SETTINGS, fault),
                EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(mmcBench(false), Path.of("target", "emtp", "black-box-gfl-mmc-white"), SETTINGS, fault),
                EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.20, 0.22}, {0.32, 0.34}, {0.37, 0.39}, {0.45, 0.47}, {0.76, 0.78}}) {
            for (String[] phase : List.of(new String[] {"B1", "A"}, new String[] {"B1", "B"}, new String[] {"B2", "A"})) {
                String scope = EmtpNetlistWriter.voltageScope(phase[0], phase[1].charAt(0));
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "black-box-gfl-mmc %s%s %.2f-%.2f s: black box %+.2e off white%n", phase[0], phase[1], window[0],
                        window[1], actual / expected - 1.0);
                softly.assertThat(actual).as("%s%s, %s-%s s", phase[0], phase[1], window[0], window[1]).isCloseTo(expected, within(MMC_VOLTAGE * expected));
            }
            for (String signal : List.of("VSC1_P", "VSC1_Q", "VSC1_VDC", "VSC2_P", "VSC2_Q", "VSC2_VDC")) {
                double expected = white.mean(instantaneous(signal), window[0], window[1]);
                double actual = blackBox.mean(instantaneous(signal), window[0], window[1]);
                System.out.printf(Locale.ROOT, "black-box-gfl-mmc %s %.2f-%.2f s: white %.6f, black box %+.2e%n", signal, window[0], window[1], expected,
                        actual - expected);
                softly.assertThat(actual).as("%s, %s-%s s", signal, window[0], window[1])
                        .isCloseTo(expected, within(signal.endsWith("_VDC") ? MMC_DC_VOLTAGE : MMC_POWER));
            }
        }
        softly.assertAll();
    }

    private static final double MMC_VOLTAGE = 1.1e-3;
    private static final double MMC_POWER = 1e-2;
    private static final double MMC_DC_VOLTAGE = 2.5e-3;

    /** The symmetric monopole's two MMCs, their whole grid-following control white, or as {@code gfl_vsc} driving their averagedMmcModel. */
    private static Network mmcBench(boolean blackBox) {
        Network network = ExampleNetworks.readVscBench("vsc-symmetric-monopole-mmc", EmtExtensionsXmlReader::readNetwork);
        if (blackBox) {
            ExampleNetworks.withGridFollowingBlackBoxControl(network, "VSC1");
            ExampleNetworks.withGridFollowingBlackBoxControl(network, "VSC2");
        }
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /** {@code network} with VSC1 under an overcurrent protection of 2 pu restarting it once. */
    private static Network protectedVsc1(Network network) {
        network.getVoltageSourceConverter("VSC1").addExtension(VscProtectionModel.class,
                new OvercurrentProtection(2.0, 0.0, new AutomaticRestart(0.5, 0.02, 0.1, 1)));
        return network;
    }

    /**
     * The deblocked benches' tolerances: the bus voltages' fundamentals, relative; the converters' powers' and DC voltages' 20 ms means, pu
     * - upstream's ATP's 3e-2, a bridge left to its diodes measured meanwhile -, P and Q as drawn on both sides ({@link #instantaneous}).
     *
     * <p>Run 2026-12-07: {@code gfl_vsc}, VSC2's P 1.85e-2 along VSC1's ramp after the deblocking; protected, 2.9e-3 (VSC1's DC voltage
     * after the restart); {@code gfm_vsc} and {@code gfm_converter}, 1.2e-3 (VSC2's DC voltage). With the white control's lagged P and Q:
     *
     * <p>Run 2026-12-03, behind the converter transformers: {@code gfl_vsc}, the bus voltages 8.1e-5, VSC2's P 2.3e-2 just after the
     * deblocking, VSC1's 1.4e-2 along its ramp; protected, 4.3e-5 and 2.2e-2 (VSC1's P just after the restart); {@code gfm_vsc} and {@code
     * gfm_converter}, 1.7e-6 and 5.4e-3 (VSC2's P) - on the benches tied to the earthed buses, the DC zero sequence through them, {@code
     * gfm_converter}'s bus voltages had been 1.45e-4 and VSC2's Q 1.3e-2 while blocked.
     */
    private static final double DEBLOCKED_VOLTAGE = 1e-4;
    private static final double DEBLOCKED_MEAN = 3e-2;

    /** {@code blackBox} against {@code white} through {@code events}' block and deblocking, as upstream's ATP holds them. */
    private static void compareDeblocked(String name, Network blackBoxNetwork, Network whiteNetwork, List<EmtEvent> events, List<String[]> phases,
                                         double voltage, double mean) {
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, 0.8, FREQUENCY);
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(blackBoxNetwork, Path.of("target", "emtp", name), settings, events),
                EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(whiteNetwork, Path.of("target", "emtp", name + "-white"), settings, events),
                EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double[] window : new double[][] {{0.20, 0.22}, {0.40, 0.42}, {0.52, 0.54}, {0.56, 0.58}, {0.62, 0.64}, {0.76, 0.78}}) {
            for (String[] phase : phases) {
                String scope = EmtpNetlistWriter.voltageScope(phase[0], phase[1].charAt(0));
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "%s %s%s %.2f-%.2f s: black box %+.2e off white%n", name, phase[0], phase[1], window[0], window[1],
                        actual / expected - 1.0);
                softly.assertThat(actual).as("%s%s, %s-%s s", phase[0], phase[1], window[0], window[1]).isCloseTo(expected, within(voltage * expected));
            }
            for (String signal : List.of("VSC1_P", "VSC1_Q", "VSC1_VDC", "VSC2_P", "VSC2_Q", "VSC2_VDC")) {
                double expected = white.mean(instantaneous(signal), window[0], window[1]);
                double actual = blackBox.mean(instantaneous(signal), window[0], window[1]);
                System.out.printf(Locale.ROOT, "%s %s %.2f-%.2f s: white %.6f, black box %+.2e%n", name, signal, window[0], window[1], expected, actual - expected);
                softly.assertThat(actual).as("%s, %s-%s s", signal, window[0], window[1]).isCloseTo(expected, within(mean));
            }
        }
        softly.assertAll();
    }

    /** The grid-forming bench {@code blackBoxVariant} against {@code whiteVariant}: the bus voltages within {@link
     * #GRID_FORMING_VOLTAGE} out of the fault, {@link #GRID_FORMING_FAULT_VOLTAGE} in it, the converters' powers and DC voltages within
     * {@link #GRID_FORMING_MEAN} out of it, {@link #GRID_FORMING_FAULT_MEAN} in it; {@code dll} the binary copied beside the netlist. */
    /**
     * Upstream's {@code KestrelBlackBoxSolverTest#thePreInitialisedBlackBoxGridFormingConverterRunsAsTheOneInitialisedOnTheLoadFlow}
     * ({@code a0050968}) in EMTP: example 3's VSC2 whole as {@code gfm_converter_rest_win32.dll}, built from rest, brought onto the load
     * flow by upstream's pre-initialisation wrapper - its voltage reference found, fed by the wrapper over the load flow's terminal voltage
     * this backend gives it -, against {@code gfm_converter_win32.dll} initialised on the load flow by its own data, through the fault;
     * held as the whole converter's DLL against its white control.
     *
     * <p>Run 2026-12-17: the wrapper settled 3.08 s into the binary's clock, its voltage reference at 1.060748, as upstream's; the bus
     * voltages within 7e-6, the fault's included; VSC1's and VSC2's P 9.4e-5 at most - Kestrel's 1.2e-4 -, with the wrapper's circuit a
     * step back as the DLL reads the bus: 3.4e-3 on the bus's own angle.
     */
    @Test
    @Tag("emtp")
    void thePreInitialisedBlackBoxGridFormingConverterRunsAsTheOneInitialisedOnTheLoadFlow() {
        compareGridForming("black-box-gfm-converter-preinit", "-converter-blackbox-preinit", "-converter-blackbox", "simuemt_preinit_VSC2.dll");
        assertThat(Path.of("target", "emtp", "black-box-gfm-converter-preinit", "simuemt_preinit_VSC2.log")).content().startsWith("settled ")
                .contains("\nvoltage-reference ");
    }

    /**
     * Upstream's {@code 7b43ab1a} in EMTP: example 3's VSC2 whole as {@code gfm_converter_published_win32.dll}, built as a vendor
     * publishes it - from rest, its EMFs in kV, its DC current in kA drawn from its DC terminal, the generator convention, its monitoring
     * output unread, its own release before the run -, brought onto the load flow by the pre-initialisation wrapper, against {@code
     * gfm_converter_win32.dll} initialised on the load flow, through the fault: within the pre-initialised one's bounds.
     *
     * <p>Run 2026-12-21: the wrapper settled 3.66 s into the binary's clock, its voltage reference at 1.060748, as upstream's; the bus
     * voltages within 1.4e-6, the fault's included; the powers within 1.7e-4 at most, as the pre-initialised one's.
     */
    @Test
    @Tag("emtp")
    void thePublishedBlackBoxGridFormingConverterRunsAsTheOneInitialisedOnTheLoadFlow() {
        compareGridForming("black-box-gfm-converter-published", "-converter-blackbox-published", "-converter-blackbox",
                "simuemt_preinit_VSC2.dll");
        assertThat(Path.of("target", "emtp", "black-box-gfm-converter-published", "simuemt_preinit_VSC2.log")).content().startsWith("settled ")
                .contains("\nvoltage-reference ");
    }

    private static void compareGridForming(String name, String blackBoxVariant, String whiteVariant, String dll) {
        Path blackBoxNetlist = EmtpNetlists.write(gridFormingBench(blackBoxVariant), Path.of("target", "emtp", name), SETTINGS, List.of(GRID_FORMING_FAULT));
        EmtpOutput blackBox = EmtpRunner.run(blackBoxNetlist, EmtpSettings.defaults()).output();
        EmtpOutput white = EmtpRunner.run(EmtpNetlists.write(gridFormingBench(whiteVariant), Path.of("target", "emtp", name + "-white"), SETTINGS,
                List.of(GRID_FORMING_FAULT)), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(blackBoxNetlist.resolveSibling(dll)).as("the DLL copied beside the netlist").exists();
        for (double[] window : new double[][] {{0.20, 0.22}, {0.32, 0.34}, {0.45, 0.47}, {0.76, 0.78}}) {
            boolean inFault = window[0] > 0.3 && window[1] < 0.35;
            for (String[] phase : new String[][] {{"B1", "A"}, {"B2", "A"}, {"B2", "B"}}) {
                String scope = EmtpNetlistWriter.voltageScope(phase[0], phase[1].charAt(0));
                double expected = white.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, window[0], window[1]).magnitude();
                System.out.printf(Locale.ROOT, "%s %s%s %.2f-%.2f s: black box %+.2e off white%n", name, phase[0], phase[1], window[0], window[1],
                        actual / expected - 1.0);
                double tolerance = inFault ? GRID_FORMING_FAULT_VOLTAGE : GRID_FORMING_VOLTAGE;
                softly.assertThat(actual).as("%s%s, %s-%s s", phase[0], phase[1], window[0], window[1]).isCloseTo(expected, within(tolerance * expected));
            }
            for (String signal : List.of("VSC1_P", "VSC1_Q", "VSC1_VDC", "VSC2_P", "VSC2_Q", "VSC2_VDC")) {
                double expected = white.mean(instantaneous(signal), window[0], window[1]);
                double actual = blackBox.mean(instantaneous(signal), window[0], window[1]);
                System.out.printf(Locale.ROOT, "%s %s %.2f-%.2f s: white %.6f, black box %+.2e%n", name, signal, window[0], window[1], expected, actual - expected);
                softly.assertThat(actual).as("%s, %s-%s s", signal, window[0], window[1]).isCloseTo(expected, within(inFault ? GRID_FORMING_FAULT_MEAN : GRID_FORMING_MEAN));
            }
        }
        softly.assertAll();
    }
}
