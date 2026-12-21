/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.pscadpro;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.event.FaultClearing;
import com.powsybl.simuemt.extensions.event.LoadStep;
import com.powsybl.simuemt.extensions.event.SwitchOperation;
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
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.within;

/**
 * Upstream's reference black boxes ({@code bf288b4a}) in PSCAD Professional, from their win64 DLLs through upstream's Fortran wrapper,
 * as upstream's {@code PscadBlackBoxModelTest} ran them in PSCAD Free: each bench from rest, released at 2 s, phase A faulted at 2.5 s
 * and cleared at its current's zero. Each black box is held to its white model run alike in PSCAD Professional, and to the same black box
 * in EMTP - its win32 build, from the steady state, faulted 2.2 s earlier ({@link com.supergrid.simuemt.emtp.EmtpBlackBoxTest}): the same
 * DLL's wiring checked in the overlay's two solvers. Held as upstream holds PSCAD Free's against the white model - the bus voltages'
 * fundamental crests, the converters' powers and DC voltages by means - and to EMTP's within what the two solvers part by, a fault window
 * being one from the fault's start to 100 ms past its clearing.
 *
 * <p>Run 2026-11-23, 3 min 36 the four: against the white model as upstream measured in PSCAD Free - the AVR 2.8e-6, the converter's
 * voltages 1.8e-5 and its powers 8.6e-4 pu in the fault, the machine, white PSCAD's own, 1.7e-3 in the fault and 2.6e-4 after it, the
 * regulated one 1.7e-3 and 2.3e-4. Against EMTP: the AVR 1.3e-3 in the fault, the two solvers' own machines on either side, 1.6e-4 at
 * 2.8 s; the converter's voltages 7.8e-4 in the fault and 1.2e-6 out of it, its powers 2.3e-3 pu in it; the black-box machines, the
 * same DLL in both solvers, closer than PSCAD's machine to them: 1.7e-4 in the fault, 5.1e-5 out of it.
 *
 * <p>Upstream's black boxes on the rotor's speed ({@code 4295f31d}), run 2026-11-25, 4 min 25 the four: against PSCAD Professional's own
 * PSS1A, simplified AVR and TGOV1, as upstream measured PSCAD Free's - the stabilizer's Vs 1.8e-5 and the bus voltages 9.6e-6, the AVR
 * with its stabilizer 1.8e-5 and 1.1e-5, the governor's power 3.7e-7 through the fault and 1.2e-6 through upstream's load rejection, its
 * speed 1.8e-7, B1A 3.6e-6. Against EMTP, the two solvers' own machines on either side: the bus voltages 1.5e-3 in the fault, 2.3e-4
 * out of it, Vs 4.7e-4; the governor's power 1.2e-4, the speed 3.7e-5. EMTP steps no load: the load rejection is held to PSCAD alone.
 *
 * <p>Upstream's black-box excitation with the turbine-governor inside it ({@code d4e647ca}), run 2026-11-26, 3 min 20 with the governor's
 * load rejection: against PSCAD Professional's own simplified AVR and TGOV1 - through the fault the power 8.6e-7, the speed 1.8e-7, the
 * bus voltages 8.3e-6; through upstream's load rejection 1.7e-6, 1.6e-7 and 9.7e-6. Against EMTP through the fault: the power 1.2e-4,
 * the speed 2.9e-5, the bus voltages 1.3e-3 in the fault.
 *
 * <p>Upstream's black boxes of {@code c41ce582}, run 2026-11-29. {@code avr_pss1a_tgov1.dll}, the excitation, its stabilizer and the
 * turbine-governor in one DLL, against PSCAD Professional's own simplified AVR, PSS1A and TGOV1: through the fault the power 2.3e-6, the
 * speed 4.7e-7, Vs 1.8e-5, the bus voltages 1.2e-5; through upstream's load rejection 7e-7, 1.2e-7 and 2.9e-6, as upstream measured
 * PSCAD Free's. Against EMTP through the fault: the power 1.2e-4, the speed 3e-5, Vs 4.5e-4, the bus voltages 1.3e-3 in the fault.
 * {@code gfm_vsc.dll} on example 3's VSC2, phase A of B2 faulted from 2.5 to 2.55 s, against PSCAD Professional's white control: the core
 * of it - the bus voltages 2e-6, VSC2's P 3.1e-3 in its virtual machine's swing, the black box's P and Q unfiltered, the white control's
 * through its 1 ms lag, as upstream measured PSCAD Free's -, the whole of it - 1.1e-6, VSC2's P and Q 1.1e-3 in the fault. Against EMTP,
 * PSCAD's bench started from rest and released at 2 s, its virtual machine swinging from there, EMTP's from the steady state: the core
 * control's bus voltages 6.7e-4 in the fault, 1.4e-4 out of it, VSC2's P 2.1e-2 - upstream's PSCAD Free against Xyce 4.1e-4 and 2e-2 -;
 * the whole control's, its angle held to its PLL's, 4.9e-4, 4e-5 and 5.3e-3 (VSC1's P).
 *
 * <p>Tagged {@code pscad} and {@code emtp}: run with {@code mvn test -Ppscad,emtp}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("pscad")
@Tag("emtp")
class PscadProBlackBoxTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    /** PSCAD's fault time less EMTP's. */
    private static final double SHIFT = 2.2;
    private static final List<String[]> PHASES = List.of(new String[] {"B1", "A"}, new String[] {"B1", "B"}, new String[] {"B2", "A"});
    /** The converters' powers and DC voltages, pu: to the white model as upstream holds them, to EMTP as {@code EmtpBlackBoxTest} holds
     * them to the white control. */
    private static final double MEASUREMENT_TOLERANCE = 2e-3;
    private static final double EMTP_MEASUREMENT_TOLERANCE = 3e-3;

    private static final Tolerances MACHINE = new Tolerances(2.5e-3, 5e-4, 3e-4, 1e-4);
    /** The regulated machine's: its black-box regulators against PSCAD's own, then against EMTP's machine. */
    private static final Tolerances REGULATED = new Tolerances(3e-5, 3e-5, 2e-3, 3e-4);
    private static final double[] REGULATED_STARTS = {2.04, 2.4, 2.52, 2.58, 2.65, 2.8, 3.0, 3.5};
    /** The stabilizer's output, pu. */
    private static final Measurement STABILIZER = new Measurement("GEN_VS", "control:GEN_P1VS", 0.0, 4e-5, 1e-3);
    /** The governor's power and the speed, per unit; EMTP records the speed's deviation. */
    private static final Measurement GOVERNOR_POWER = new Measurement("GEN_PMT", "control:GEN_PM", 0.0, 2.5e-6, 3e-4);
    private static final Measurement GOVERNOR_SPEED = new Measurement("GEN_W", "control:GEN_DW", 1.0, 3.5e-7, 1e-4);

    @Test
    void theReferenceBlackBoxAvrRunsAsItsWhiteModel() {
        compare("black-box-avr", () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvr()),
                () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithEmtExtensions()), 4.0, "B2", 2.5, 2.6,
                new double[] {2.4, 2.52, 2.65, 2.8, 3.5}, List.of(),
                new Tolerances(1e-5, 1e-5, 2e-3, 3e-4));
    }

    @Test
    void theReferenceBlackBoxConverterControlRunsAsItsWhiteModel() {
        compare("black-box-gfl", () -> vscBench("blackbox"), () -> vscBench("gfl"), 3.2, "B1", 2.5, 2.55, new double[] {2.1, 2.4, 2.52, 2.6, 3.0},
                Stream.of("VSC1_P", "VSC1_Q", "VSC1_VDC", "VSC2_P", "VSC2_VDC").map(PscadProBlackBoxTest::converterMeasurement).toList(),
                new Tolerances(5e-5, 5e-5, 1e-3, 2e-5));
    }

    /**
     * Upstream's {@code b8a570ec} asks the Professional repository to run it - no MMC bench fits PSCAD Free's 15 nodes: {@code
     * vsc-symmetric-monopole-mmc}'s two MMCs under {@code gfl_vsc.dll}, their whole grid-following control, driving their averagedMmcModel,
     * against that control white, and against EMTP's same black box; from rest, released at 2 s, phase A of B1 faulted from 2.5 to 2.55 s,
     * cleared at its current's zero; upstream's windows 2.2 s later.
     *
     * <p>Upstream holds its solvers' terminal powers, which PSCAD does not record: each control records its own, the white DDSRF control
     * its positive sequence through its filter, the black box its whole power - 2.5e-2 apart on VSC1's P just after the clearing, where
     * EMTP's terminal powers part by 5.5e-5 ({@link com.supergrid.simuemt.emtp.EmtpBlackBoxTest#theReferenceBlackBoxConverterControlDrivesAnMmcAsItsWhiteModel}).
     * So P and Q are held to the white control out of the fault's windows only, as upstream within 5e-3; through the fault, to EMTP's black
     * box, recorded alike.
     *
     * <p>Run 2026-12-21, 1 min 7: against the white control the bus voltages 3.6e-4 in the fault, 7e-5 out of it; the DC voltages 1.5e-3
     * (VSC2's just after the clearing); P and Q out of the fault 2.9e-3 (VSC1's Q 100 ms after the clearing). Against EMTP: the bus
     * voltages 6.2e-4 in the fault, 5e-5 out of it; P and Q 3.3e-3 (VSC1's Q in the fault), the DC voltages 1.5e-4. The white controls
     * of the two solvers 2.1e-4 apart.
     */
    @Test
    void theReferenceBlackBoxConverterControlDrivesAnMmcAsItsWhiteModel() {
        compare("black-box-gfl-mmc", () -> mmcBench(true), () -> mmcBench(false), 3.0, "B1", 2.5, 2.55, new double[] {2.4, 2.52, 2.57, 2.65, 2.96},
                Stream.concat(Stream.of("VSC1_P", "VSC1_Q", "VSC2_P", "VSC2_Q").map(m -> new Measurement(m, "control:" + m, 0.0, 5e-3, 5e-3, Double.NaN)),
                        Stream.of("VSC1_VDC", "VSC2_VDC").map(m -> converterMeasurement(m, 2.2e-3, 5e-4))).toList(),
                new Tolerances(6e-4, 1.5e-4, 1e-3, 1.5e-4));
    }

    /** The symmetric monopole's two MMCs ({@code vsc-symmetric-monopole-mmc}), their whole grid-following control white, or as {@code
     * gfl_vsc.dll} driving their averagedMmcModel. */
    private static Network mmcBench(boolean blackBox) {
        Network network = ExampleNetworks.readVscBench("vsc-symmetric-monopole-mmc", EmtExtensionsXmlReader::readNetwork);
        if (blackBox) {
            ExampleNetworks.withGridFollowingBlackBoxControl(network, "VSC1");
            ExampleNetworks.withGridFollowingBlackBoxControl(network, "VSC2");
        }
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    @Test
    void theReferenceBlackBoxMachineRunsAsItsWhiteModel() {
        compare("black-box-machine", () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxMachine()),
                () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithHeldSubtransientMachine()), 4.0, "B2", 2.5, 2.6,
                new double[] {2.04, 2.4, 2.52, 2.58, 2.65, 2.8, 3.0, 3.5}, List.of(), MACHINE);
    }

    @Test
    void theReferenceBlackBoxMachineRunsUnderTypedRegulatorsAsItsWhiteModel() {
        compare("black-box-machine-regulated", () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxMachineAndTypedRegulators()),
                () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithRegulatedSubtransientMachine()), 4.0, "B2", 2.5, 2.6,
                new double[] {2.04, 2.4, 2.52, 2.58, 2.65, 2.8, 3.0, 3.5}, List.of(), MACHINE);
    }

    @Test
    void theReferenceBlackBoxPssRunsAsItsWhiteModel() {
        compare("black-box-pss", () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxPss()),
                () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithRegulatedSubtransientMachine()), 4.0, "B2", 2.5, 2.6,
                REGULATED_STARTS, List.of(STABILIZER), REGULATED);
    }

    @Test
    void theReferenceBlackBoxAvrWithItsPssRunsAsItsWhiteModels() {
        compare("black-box-avr-pss", () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAndPss()),
                () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithRegulatedSubtransientMachine()), 4.0, "B2", 2.5, 2.6,
                REGULATED_STARTS, List.of(STABILIZER), REGULATED);
    }

    @Test
    void theReferenceBlackBoxGovernorRunsAsItsWhiteModelThroughAFault() {
        compare("black-box-governor", () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxGovernor()),
                () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithTgov1()), 5.0, "B2", 2.5, 2.6,
                new double[] {2.4, 2.52, 2.65, 3.0, 4.0, 4.96}, List.of(GOVERNOR_POWER, GOVERNOR_SPEED), REGULATED);
    }

    /**
     * Upstream's own scenario for {@code tgov1.dll} ({@code PscadBlackBoxModelTest}), in PSCAD Professional: from rest, released at 2 s, the
     * islanded machine's load stepped to 0.6 of its own at 2.7 s, run 7.2 s; held to PSCAD Professional's TGOV1 as upstream holds PSCAD
     * Free's - the power 2.5e-6, the speed 3.5e-7, B1A and B2A 1e-5. EMTP steps no load: it is held to EMTP through the fault above.
     */
    @Test
    void theReferenceBlackBoxGovernorRunsAsItsWhiteModelThroughALoadRejection() {
        rejection("black-box-governor-rejection", ExampleNetworks.createTwoBusNetworkWithBlackBoxGovernor(), ExampleNetworks.createTwoBusNetworkWithTgov1(),
                1e-5);
    }

    /** Upstream's black-box excitation with the turbine-governor inside it ({@code d4e647ca}, {@code avr_tgov1.dll}) through the fault,
     * against PSCAD Professional's simplified AVR and TGOV1 and against EMTP's same black box. */
    @Test
    void theReferenceBlackBoxAvrWithTheGovernorRunsAsItsWhiteModelsThroughAFault() {
        compare("black-box-avr-governor", () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAndGovernor()),
                () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithAvrAndTgov1()), 5.0, "B2", 2.5, 2.6,
                new double[] {2.4, 2.52, 2.65, 3.0, 4.0, 4.96}, List.of(GOVERNOR_POWER, GOVERNOR_SPEED), REGULATED);
    }

    /** The same through upstream's own scenario for it, the islanded machine's 40 % load rejection, held to PSCAD Professional's white
     * models as upstream holds PSCAD Free's - its bus voltages 1.5e-5, the AVR's part moving them (PSCAD Free 9.8e-6). */
    @Test
    void theReferenceBlackBoxAvrWithTheGovernorRunsAsItsWhiteModelsThroughALoadRejection() {
        rejection("black-box-avr-governor-rejection", ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrAndGovernor(),
                ExampleNetworks.createTwoBusNetworkWithAvrAndTgov1(), 1.5e-5);
    }

    /** Upstream's excitation, stabilizer and turbine-governor in one black box ({@code 2c46b376}, {@code avr_pss1a_tgov1.dll}) through the
     * fault, against PSCAD Professional's simplified AVR, PSS1A and TGOV1 and against EMTP's same black box. */
    @Test
    void theReferenceBlackBoxAvrWithItsPssAndTheGovernorRunsAsItsWhiteModelsThroughAFault() {
        compare("black-box-avr-pss-governor", () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrPssAndGovernor()),
                () -> ExampleNetworks.withLoadFlow(ExampleNetworks.createTwoBusNetworkWithAvrPss1aAndTgov1()), 5.0, "B2", 2.5, 2.6,
                new double[] {2.4, 2.52, 2.65, 3.0, 4.0, 4.96}, List.of(STABILIZER, GOVERNOR_POWER, SPEED_WITH_PSS), REGULATED);
    }

    /** The speed under a stabilizer too, which the fault swings up to 4.9e-3 pu: within 7e-7 of the white models (4.7e-7 measured). */
    private static final Measurement SPEED_WITH_PSS = new Measurement("GEN_W", "control:GEN_DW", 1.0, 7e-7, 1e-4);

    /** The same through upstream's own scenario for it, the islanded machine's 40 % load rejection, held to PSCAD Professional's white
     * models as the excitation with the governor's. */
    @Test
    void theReferenceBlackBoxAvrWithItsPssAndTheGovernorRunsAsItsWhiteModelsThroughALoadRejection() {
        rejection("black-box-avr-pss-governor-rejection", ExampleNetworks.createTwoBusNetworkWithBlackBoxAvrPssAndGovernor(),
                ExampleNetworks.createTwoBusNetworkWithAvrPss1aAndTgov1(), 1.5e-5);
    }

    /** Upstream's grid-forming black box ({@code 4be43235}, {@code gfm_vsc.dll}) on example 3's VSC2, the core of its control, phase A of
     * B2 faulted at 2.5 s: against PSCAD Professional's white core control ({@code -gfm}) and against EMTP's same black box. */
    @Test
    void theReferenceBlackBoxGridFormingControlRunsAsItsWhiteModel() {
        compare("black-box-gfm", () -> gridFormingBench("-blackbox"), () -> gridFormingBench("-gfm"), 3.2, "B2", 2.5, 2.55, GRID_FORMING_STARTS,
                GRID_FORMING_MEASUREMENTS.stream().map(m -> converterMeasurement(m, 6e-3, 3e-2)).toList(), new Tolerances(5e-6, 5e-6, 1e-3, 2.5e-4));
    }

    /** The same black box with example 3's whole grid-forming control in it ({@code c41ce582}): against the flat files' control in PSCAD
     * Professional and against EMTP's same black box. */
    @Test
    void theWholeReferenceBlackBoxGridFormingControlRunsAsItsWhiteModel() {
        compare("black-box-gfm-full", () -> gridFormingBench("-full-blackbox"), () -> gridFormingBench(""), 3.2, "B2", 2.5, 2.55, GRID_FORMING_STARTS,
                GRID_FORMING_MEASUREMENTS.stream().map(m -> converterMeasurement(m, 3e-3, 1e-2)).toList(), new Tolerances(5e-6, 5e-6, 1e-3, 1e-4));
    }

    /** Upstream's whole grid-forming converter as one black box ({@code fabd4f11}, {@code gfm_converter.dll}): VSC2's electrical part
     * with its whole control on example 3, PSCAD building its phase reactor and DC capacitor around the EMFs and DC current it returns;
     * against the flat files' control in PSCAD Professional and against EMTP's same black box, held as {@code gfm_vsc.dll}'s.
     *
     * <p>Run 2026-11-30: against the white control the bus voltages 2.7e-7 just after the release, 1.1e-6 in the fault; VSC2's P and Q
     * 1.1e-3 in it, its DC voltage 5.8e-4 - as upstream measured PSCAD Free's. Against EMTP the bus voltages 4.8e-4 in the fault; VSC1's
     * P 5.3e-3 at 2.4 s, PSCAD's bench still settling from its release. */
    @Test
    void theReferenceBlackBoxGridFormingConverterRunsAsItsWhiteModel() {
        compare("black-box-gfm-converter", () -> gridFormingBench("-converter-blackbox"), () -> gridFormingBench(""), 3.2, "B2", 2.5, 2.55, GRID_FORMING_STARTS,
                GRID_FORMING_MEASUREMENTS.stream().map(m -> converterMeasurement(m, 3e-3, 1e-2)).toList(), new Tolerances(5e-6, 5e-6, 1e-3, 1e-4));
    }

    /**
     * Upstream's island bench under the grid-forming black box ({@code 2e1fe126}): VSC2's whole control as {@code gfm_vsc.dll} on {@code
     * vsc-monopole-island-full-blackbox}, from rest, released at 2 s, BRK2 opened at 2.5 s and closed again, out of phase, at 3 s, run 3.8 s
     * as upstream's PSCAD Free run; held to PSCAD Professional's white control as upstream holds PSCAD Free's - the bus voltages 1.5e-5, the
     * means 1e-3, 1.7e-2 in the period after the reclosing as upstream's Xyce since its {@code 6f9178d1} -, and to EMTP's same black box,
     * its breaker operated 2.2 s earlier: the bus voltages 5e-5, the means 1e-2.
     *
     * <p>Run 2026-12-06 (DLLs 1.4.0, the current limit's direction upstream's {@code 6f9178d1}): against the white control the bus voltages
     * 6.2e-6, the means 2.9e-4 just after the release and 1.1e-2 in the period after the reclosing - VSC2's Q, the black box's unfiltered,
     * the white control's through its 1 ms lag; EMTP's black box 1.3e-3 off PSCAD's there -, 2.3e-4 after it. Against EMTP the bus voltages
     * 9.7e-6; the means 4.4e-3 at 2.4 s, PSCAD's bench still settling from its release, 6.2e-5 in the island, 2.2e-3 at 3.2 s, 4.7e-4 at
     * 3.76 s.
     */
    @Test
    void theReferenceBlackBoxGridFormingControlCarriesTheIslandThroughAnOutOfPhaseReclosingAsItsWhiteModel() {
        island("black-box-gfm-island", "-full-blackbox", "gfm-island-pro");
    }

    /**
     * Upstream's whole grid-forming converter as one black box ({@code fabd4f11}): VSC2's electrical part with its whole control as {@code
     * gfm_converter.dll} on {@code vsc-monopole-island-converter-blackbox}, PSCAD building its phase reactor and DC capacitor around the
     * EMFs and the DC current it returns; the island and its out-of-phase reclosing held as {@code gfm_vsc.dll}'s ({@link
     * #theReferenceBlackBoxGridFormingControlCarriesTheIslandThroughAnOutOfPhaseReclosingAsItsWhiteModel}).
     *
     * <p>Run 2026-12-06: against the white control the bus voltages 6.2e-6, the means 2.9e-4 just after the release, 1.1e-2 in the period
     * after the reclosing; against EMTP the bus voltages 2.5e-5, the means 4.4e-3 at 2.4 s, 2.2e-3 at 3.2 s.
     */
    @Test
    void theReferenceBlackBoxGridFormingConverterCarriesTheIslandThroughAnOutOfPhaseReclosingAsItsWhiteModel() {
        island("black-box-gfm-converter-island", "-converter-blackbox", "gfmc-island-pro");
    }

    /** The island bench {@code variant} against its white control in PSCAD Professional and against EMTP's same black box, run in {@code
     * emtpDirectory} - a name keeping the DLL's path, cut at 100 characters, off a line starting with '_'. */
    private static void island(String name, String variant, String emtpDirectory) {
        double seconds = 3.8;
        PscadSimulationSettings settings = new PscadSimulationSettings(TIME_STEP, seconds, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.ON_TIME_STEP);
        List<SwitchOperation> reclosing = List.of(SwitchOperation.opening("BRK2", 2.5), SwitchOperation.closing("BRK2", 3.0));
        PscadProSimulation.PscadProRun blackBox = PscadProRuns.run(islandBench(variant), Path.of("target", name), settings,
                reclosing, PscadProSettings.defaults());
        PscadProSimulation.PscadProRun white = PscadProRuns.run(islandBench(""), Path.of("target", name + "-white"), settings, reclosing,
                PscadProSettings.defaults());
        EmtpOutput emtp = EmtpRunner.run(EmtpNetlists.write(islandBench(variant), Path.of("target", "emtp", emtpDirectory),
                new EmtpSimulationSettings(TIME_STEP, seconds - SHIFT, FREQUENCY), List.of(SwitchOperation.opening("BRK2", 2.5 - SHIFT),
                        SwitchOperation.closing("BRK2", 3.0 - SHIFT))), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        PscadOutput pro = blackBox.output();
        for (double start : new double[] {2.1, 2.4, 2.6, 2.8, 3.02, 3.06, 3.2, 3.5, 3.76}) {
            boolean reclosed = start == 3.02;
            for (String bus : List.of("B1", "B2")) {
                double actual = pro.fundamentalPhasor(blackBox.project().circuit().voltageChannel(bus, 'A'), FREQUENCY, start, start + 0.02).magnitude();
                double expected = white.output().fundamentalPhasor(white.project().circuit().voltageChannel(bus, 'A'), FREQUENCY, start, start + 0.02)
                        .magnitude();
                double inEmtp = start < SHIFT + 0.1 ? Double.NaN
                        : emtp.fundamentalPhasor(EmtpNetlistWriter.voltageScope(bus, 'A'), FREQUENCY, start - SHIFT, start - SHIFT + 0.02).magnitude();
                System.out.printf(Locale.ROOT, "%s %sA at %.2f s: PSCAD Pro black box %+.2e off its white model, %+.2e off EMTP's black box%n",
                        name, bus, start, actual / expected - 1.0, actual / inEmtp - 1.0);
                softly.assertThat(actual).as("%sA at %s s, against the white model", bus, start).isCloseTo(expected, within(1.5e-5 * expected));
                if (!Double.isNaN(inEmtp)) {
                    softly.assertThat(actual).as("%sA at %s s, against EMTP", bus, start).isCloseTo(inEmtp, within(ISLAND_EMTP_VOLTAGE * inEmtp));
                }
            }
            for (String measurement : List.of("VSC1_P", "VSC1_VDC", "VSC2_P", "VSC2_Q", "VSC2_VAC")) {
                double actual = pro.mean(measurement, start, start + 0.02);
                double expected = white.output().mean(measurement, start, start + 0.02);
                double inEmtp = start < SHIFT + 0.1 ? Double.NaN : emtp.mean("control:" + measurement, start - SHIFT, start - SHIFT + 0.02);
                System.out.printf(Locale.ROOT, "%s %s at %.2f s: PSCAD Pro black box %.7f, %+.2e off its white model, %+.2e off EMTP's black box%n",
                        name, measurement, start, actual, actual - expected, actual - inEmtp);
                softly.assertThat(actual).as("%s at %s s, against the white model", measurement, start).isCloseTo(expected, within(reclosed ? 1.7e-2 : 1e-3));
                if (!Double.isNaN(inEmtp)) {
                    softly.assertThat(actual).as("%s at %s s, against EMTP", measurement, start).isCloseTo(inEmtp, within(ISLAND_EMTP_MEAN));
                }
            }
        }
        softly.assertAll();
    }

    private static final double ISLAND_EMTP_VOLTAGE = 5e-5;
    private static final double ISLAND_EMTP_MEAN = 1e-2;

    /** The island bench, VSC2 under its whole grid-forming control: white (no suffix) or as {@code gfm_vsc.dll} ({@code -full-blackbox});
     * or VSC2 whole as {@code gfm_converter.dll} ({@code -converter-blackbox}). */
    private static Network islandBench(String variant) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-island" + variant, EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    private static final double[] GRID_FORMING_STARTS = {2.1, 2.4, 2.52, 2.6, 2.8, 3.0};
    private static final List<String> GRID_FORMING_MEASUREMENTS = List.of("VSC1_P", "VSC1_Q", "VSC1_VDC", "VSC2_P", "VSC2_Q", "VSC2_VDC");

    /** Example 3's VSC2 under its grid-forming control: the core white ({@code -gfm}) or as {@code gfm_vsc.dll} ({@code -blackbox}), the
     * whole as the flat files give it (no suffix) or as that DLL ({@code -full-blackbox}); or VSC2 whole, its electrical part with that
     * control, as {@code gfm_converter.dll} ({@code -converter-blackbox}). */
    private static Network gridFormingBench(String variant) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-infinite-buses-3" + variant, EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /** {@code blackBoxNetwork} and {@code whiteNetwork} from rest, released at 2 s, the load stepped to 0.6 of its own at 2.7 s, run 7.2 s:
     * the power within 2.5e-6, the speed 3.5e-7, B1A and B2A {@code voltageTolerance}. */
    private static void rejection(String name, Network blackBoxNetwork, Network whiteNetwork, double voltageTolerance) {
        PscadSimulationSettings settings = new PscadSimulationSettings(TIME_STEP, 7.2, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.ON_TIME_STEP);
        List<LoadStep> rejection = List.of(new LoadStep("LOAD", 2.7, 0.6));
        PscadProSimulation.PscadProRun blackBox = PscadProRuns.run(ExampleNetworks.withLoadFlow(blackBoxNetwork), Path.of("target", name), settings,
                rejection, PscadProSettings.defaults());
        PscadProSimulation.PscadProRun white = PscadProRuns.run(ExampleNetworks.withLoadFlow(whiteNetwork), Path.of("target", name + "-white"), settings,
                rejection, PscadProSettings.defaults());
        SoftAssertions softly = new SoftAssertions();
        for (double start : new double[] {1.0, 2.5, 2.72, 3.2, 4.2, 5.7, 7.16}) {
            for (String[] channel : new String[][] {{"GEN_PMT", "2.5e-6"}, {"GEN_W", "3.5e-7"}}) {
                double expected = white.output().mean(channel[0], start, start + 0.02);
                double actual = blackBox.output().mean(channel[0], start, start + 0.02);
                System.out.printf(Locale.ROOT, "%s %s at %.2f s: white %.7f, black box %+.2e%n", name, channel[0], start, expected, actual - expected);
                softly.assertThat(actual).as("%s at %s s", channel[0], start).isCloseTo(expected, within(Double.parseDouble(channel[1])));
            }
            for (String bus : List.of("B1", "B2")) {
                double expected = white.output().fundamentalPhasor(white.project().circuit().voltageChannel(bus, 'A'), FREQUENCY, start, start + 0.02).magnitude();
                double actual = blackBox.output().fundamentalPhasor(blackBox.project().circuit().voltageChannel(bus, 'A'), FREQUENCY, start, start + 0.02)
                        .magnitude();
                System.out.printf(Locale.ROOT, "%s %sA at %.2f s: black box %+.2e off white%n", name, bus, start, actual / expected - 1.0);
                softly.assertThat(actual).as("%sA at %s s", bus, start).isCloseTo(expected, within(voltageTolerance * expected));
            }
        }
        softly.assertAll();
    }

    /** Example 2's VSC1 under the core of its grid-following control, white ({@code -gfl}) or as its DLL ({@code -blackbox}). */
    private static Network vscBench(String variant) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-infinite-buses-2-" + variant, EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    private static void compare(String name, Supplier<Network> blackBoxNetwork, Supplier<Network> whiteNetwork, double seconds, String faultBus,
                                double faultStart, double faultEnd, double[] starts, List<Measurement> measurements, Tolerances tolerances) {
        PscadSimulationSettings settings = new PscadSimulationSettings(TIME_STEP, seconds, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.ON_TIME_STEP);
        BusFault fault = new BusFault("FLTA", faultBus, 'A', faultStart, faultEnd, FaultClearing.AT_CURRENT_ZERO);
        PscadProSimulation.PscadProRun blackBox = PscadProRuns.run(blackBoxNetwork.get(), Path.of("target", name), settings, List.of(fault),
                PscadProSettings.defaults());
        PscadProSimulation.PscadProRun white = PscadProRuns.run(whiteNetwork.get(), Path.of("target", name + "-white"), settings, List.of(fault),
                PscadProSettings.defaults());
        BusFault emtpFault = new BusFault("FLTA", faultBus, 'A', faultStart - SHIFT, faultEnd - SHIFT, FaultClearing.AT_CURRENT_ZERO);
        EmtpOutput emtp = EmtpRunner.run(EmtpNetlists.write(blackBoxNetwork.get(), Path.of("target", "emtp", name + "-pro"),
                new EmtpSimulationSettings(TIME_STEP, seconds - SHIFT, FREQUENCY), List.of(emtpFault)), EmtpSettings.defaults()).output();

        SoftAssertions softly = new SoftAssertions();
        PscadOutput pro = blackBox.output();
        for (double start : starts) {
            boolean inFault = start >= faultStart && start < faultEnd + 0.1;
            double whiteTolerance = inFault ? tolerances.whiteFault() : tolerances.white();
            double emtpTolerance = inFault ? tolerances.emtpFault() : tolerances.emtp();
            for (String[] phase : PHASES) {
                char p = phase[1].charAt(0);
                double actual = pro.fundamentalPhasor(blackBox.project().circuit().voltageChannel(phase[0], p), FREQUENCY, start, start + 0.02).magnitude();
                double expected = white.output().fundamentalPhasor(white.project().circuit().voltageChannel(phase[0], p), FREQUENCY, start, start + 0.02)
                        .magnitude();
                double inEmtp = start < SHIFT + 0.1 ? Double.NaN : emtp.fundamentalPhasor(EmtpNetlistWriter.voltageScope(phase[0], p), FREQUENCY,
                        start - SHIFT, start - SHIFT + 0.02).magnitude();
                System.out.printf(Locale.ROOT, "%s %s%s at %.2f s: PSCAD Pro black box %+.2e off its white model, %+.2e off EMTP's black box%n", name,
                        phase[0], phase[1], start, actual / expected - 1.0, actual / inEmtp - 1.0);
                softly.assertThat(actual).as("%s%s at %s s, against the white model", phase[0], phase[1], start).isCloseTo(expected, within(whiteTolerance * expected));
                if (!Double.isNaN(inEmtp)) {
                    softly.assertThat(actual).as("%s%s at %s s, against EMTP", phase[0], phase[1], start).isCloseTo(inEmtp, within(emtpTolerance * inEmtp));
                }
            }
            for (Measurement measurement : measurements) {
                double actual = pro.mean(measurement.channel(), start, start + 0.02);
                double expected = white.output().mean(measurement.channel(), start, start + 0.02);
                double inEmtp = start < SHIFT + 0.1 ? Double.NaN
                        : emtp.mean(measurement.emtpScope(), start - SHIFT, start - SHIFT + 0.02) + measurement.emtpOffset();
                System.out.printf(Locale.ROOT, "%s %s at %.2f s: PSCAD Pro black box %.7f, %+.2e off its white model, %+.2e off EMTP's black box%n", name,
                        measurement.channel(), start, actual, actual - expected, actual - inEmtp);
                double toWhite = inFault ? measurement.whiteFault() : measurement.white();
                if (!Double.isNaN(toWhite)) {
                    softly.assertThat(actual).as("%s at %s s, against the white model", measurement.channel(), start).isCloseTo(expected, within(toWhite));
                }
                if (!Double.isNaN(inEmtp)) {
                    softly.assertThat(actual).as("%s at %s s, against EMTP", measurement.channel(), start).isCloseTo(inEmtp, within(measurement.emtp()));
                }
            }
        }
        softly.assertAll();
    }

    /** A converter's power or DC voltage, pu, recorded under the same name by the two solvers. */
    private static Measurement converterMeasurement(String name) {
        return converterMeasurement(name, MEASUREMENT_TOLERANCE, EMTP_MEASUREMENT_TOLERANCE);
    }

    /** The same, held within {@code white} to the white model, {@code emtp} to EMTP. */
    private static Measurement converterMeasurement(String name, double white, double emtp) {
        return new Measurement(name, "control:" + name, 0.0, white, emtp);
    }

    /**
     * A signal PSCAD records on {@code channel} and EMTP on {@code emtpScope}, plus {@code emtpOffset}; held within {@code white} to the
     * white model - {@code whiteFault} in the fault's windows, not at all if NaN -, {@code emtp} to EMTP.
     */
    private record Measurement(String channel, String emtpScope, double emtpOffset, double white, double emtp, double whiteFault) {

        Measurement(String channel, String emtpScope, double emtpOffset, double white, double emtp) {
            this(channel, emtpScope, emtpOffset, white, emtp, white);
        }
    }

    /** The bus voltages' relative tolerances: against the white model in and out of the fault's windows, then against EMTP. */
    private record Tolerances(double whiteFault, double white, double emtpFault, double emtp) {
    }
}
