/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.commons.PowsyblException;
import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.DcNode;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.TwoSides;
import com.powsybl.iidm.network.VoltageSourceConverter;
import com.powsybl.simuemt.extensions.circuit.NumericalAids;
import com.powsybl.simuemt.extensions.event.BranchOperation;
import com.powsybl.simuemt.extensions.event.BreakerAction;
import com.powsybl.simuemt.extensions.event.ConverterBlocking;
import com.powsybl.simuemt.extensions.event.ConverterDeblocking;
import com.powsybl.simuemt.extensions.event.DcFault;
import com.powsybl.simuemt.extensions.event.DcSwitchOperation;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.FaultClearing;
import com.powsybl.simuemt.extensions.hvdc.AutomaticRestart;
import com.powsybl.simuemt.extensions.hvdc.AveragedConverterModel;
import com.powsybl.simuemt.extensions.hvdc.AveragedVscModel;
import com.powsybl.simuemt.extensions.hvdc.OvercurrentProtection;
import com.powsybl.simuemt.extensions.hvdc.VoltageSourceConverterModel;
import com.powsybl.simuemt.extensions.hvdc.VscProtectionModel;
import com.powsybl.simuemt.extensions.hvdc.control.FaultRideThrough;
import com.powsybl.simuemt.extensions.hvdc.control.GridFollowingControl;
import com.powsybl.simuemt.extensions.hvdc.control.GridFormingControl;
import com.powsybl.simuemt.extensions.hvdc.control.SrfPll;
import com.powsybl.simuemt.extensions.hvdc.control.VscControlModel;
import com.powsybl.simuemt.preprocessing.EmtEventsXml;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * Upstream's VSC monopole between infinite buses, its second variant ({@code vsc-monopole-infinite-buses-2}): B1 and B2 on 5000 MVA
 * infinite buses, VSC1 at B1 on its active power (200 MW into it), VSC2 at B2 on the DC voltage with an averaged chopper, each 250 MVA
 * behind its 0.002 + j0.15 pu reactor, an SRF PLL and a single-sequence current control; the 5 ohm, 0.3 H DC line between them, each
 * return solidly earthed.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
class EmtpVoltageSourceConverterTest {

    private static final double FREQUENCY = 50.0;
    private static final double RATING_MVA = 250.0;

    /** Each converter written: its EMFs behind its reactor, their stand-ins, its probes, its DC current source and capacitor, the DC
     * pole's stand-in, its control. */
    @Test
    void writesEachConverterAndItsDcSide(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(bench(), tempDir, new EmtpSimulationSettings(20.0e-6, 0.2, FREQUENCY)),
                StandardCharsets.ISO_8859_1);

        assertThat(lines).contains("_RLC;DCL;2;2;DC1P,DC2P,", "5.000000000000000,0.3000000000000000,0,0,0,", "_RLC;DCG1;1;1;DC1G,",
                "_cV;VSC1_CVa;6;6;VSC1_Ma,VSC1_N,VSC1_EMFa,VSC1_CVVa,VSC1_Ia,VSC1_CVPa,", "_Vsine;VSC1_STDa;2;2;VSC1_Ka,VSC1_Ma,",
                "_cI;VSC1_PRa;6;6;B1a,,VSC1_ZERO,VSC1_Va,VSC1_PRIa,VSC1_PRPa,", "_cI;VSC1_DC;6;6;VSC1_DCP,VSC1_DCR,VSC1_IDCS,VSC1_DCV,VSC1_DCI,VSC1_DCPW,",
                "_Sw0;VSC1_DCSW;2;2;VSC1_DCS,DC1P,", "_c_fu;VSC2_DCH;3;3;VSC2_DCH,VSC2_VDP,VSC2_VDR,");
        // The stand-in of VSC1's EMF, phase a: the load flow's, active in the steady state only.
        String standIn = lines.get(lines.indexOf("_Vsine;VSC1_STDa;2;2;VSC1_Ka,VSC1_Ma,") + 1);
        assertThat(standIn).endsWith(",-1,1E-15,");
        // No chopper on VSC1, P_PCC; VSC2's DC voltage loop.
        assertThat(lines).noneMatch(line -> line.startsWith("_c_fu;VSC1_DCH;"));
    }

    /** A DDSRF's control (example 1): each converter's negative frame, its sequences decoupled, its PLL on the positive sequence's
     * decoupled q-axis voltage, a current loop per sequence and the EMFs of both; every line within EMTP's 100 characters, under the
     * bipole's five-character ids as well. */
    @Test
    void writesTheSequencesOfADdsrf(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(bench("vsc-monopole-infinite-buses"), tempDir.resolve("monopole"),
                new EmtpSimulationSettings(20.0e-6, 0.2, FREQUENCY)), StandardCharsets.ISO_8859_1);

        assertThat(lines).contains("_c_fu;VSC1_BND;5;5;VSC1_BND,VSC1_Va,VSC1_Vc,VSC1_Vb,VSC1_TH,", "_c_fs;VSC1_BF3;2;2;VSC1_BF3,VSC1_BE3,",
                "_c_fs;VSC1_PLI;2;2;VSC1_PLI,VSC1_BE2,", "_c_fu;VSC1_EDN;4;4;VSC1_EDN,VSC1_BF3,VSC1_ZE4,VSC1_UDN,",
                "_c_fu;VSC1_EMFa;6;6;VSC1_EMFa,VSC1_ED,VSC1_EQ,VSC1_TH,VSC1_EDN,VSC1_EQN,");
        List<String> bipole = Files.readAllLines(EmtpNetlists.write(bench("vsc-bipole-infinite-buses"), tempDir.resolve("bipole"),
                new EmtpSimulationSettings(20.0e-6, 0.2, FREQUENCY)), StandardCharsets.ISO_8859_1);
        assertThat(bipole).filteredOn(line -> !line.startsWith("!")).allMatch(line -> line.length() <= EmtpNetlistWriter.MAX_LINE);
    }

    /** A protected grid-forming converter (example 3, {@link EmtpVscFaultAgainstPscadTest#protectedGridForming}): written, no longer
     * refused - its protection's detection on its meters, its running flag, its virtual machine's integrals held on it; every line within
     * EMTP's 100 characters. */
    @Test
    void writesAProtectedGridFormingConverter(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(EmtpVscFaultAgainstPscadTest.protectedGridForming(), tempDir,
                new EmtpSimulationSettings(20.0e-6, 0.2, FREQUENCY)), StandardCharsets.ISO_8859_1);

        assertThat(lines).contains("_c_fu;VSC2_PTI;5;5;VSC2_PTI,VSC2_IDCM,VSC2_IMa,VSC2_IMb,VSC2_IMc,");
        assertThat(lines).anyMatch(line -> line.startsWith("_c_fu;VSC2_RUN;"));
        assertThat(lines).filteredOn(line -> !line.startsWith("!")).allMatch(line -> line.length() <= EmtpNetlistWriter.MAX_LINE);
    }

    /**
     * InterOPERA's onshore converters ({@code interopera-3t}): their PLL frozen below 0.5 pu on their measured AC voltage - the integral's
     * input and the speed's deviation gated by it -, their dynamic braking system's share from its deactivation voltage, 1.03 pu, times
     * its latch, set above 1.05 pu, the energy it burns integrated against its 2000 MJ - an MMC's, across its DC terminal -; its power
     * recorded, pu of the converter's rating.
     */
    @Test
    void writesAFrozenPllAndALatchedDynamicBrakingSystem(@TempDir Path tempDir) throws IOException {
        Network network = EmtExtensionsXmlReader.readNetwork(ExampleNetworks.resource("/interopera-3t.xiidm"),
                ExampleNetworks.resource("/interopera-3t-extensions.xml"));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        List<String> lines = Files.readAllLines(EmtpNetlists.write(network, tempDir, new EmtpSimulationSettings(20.0e-6, 0.1, FREQUENCY)),
                StandardCharsets.ISO_8859_1);

        assertThat(lines).contains("_c_fu;CNWP_PLG;3;3;CNWP_PLG,CNWP_BE2,CNWP_VAC,", "_c_fu;CNWP_PLD;4;4;CNWP_PLD,CNWP_BE2,CNWP_PLI,CNWP_VAC,",
                "_c_fu;CNWP_CHG;3;3;CNWP_CHG,CNWP_CHLY,CNWP_DCH,", "_c_fu;CNWP_CHW;4;4;CNWP_CHW,CNWP_CHG,CNWP_VDP,CNWP_VDR,");
        assertThat(lines).anyMatch(line -> line.startsWith("_c_fs;CNWP_PLI;2;2;CNWP_PLI,CNWP_PLG,"))
                .anyMatch(line -> line.startsWith("_c_fs;CNWP_CHE;2;2;CNWP_CHE,CNWP_CHW,"))
                .anyMatch(line -> line.startsWith("_c_fu;CNWP_PCHOP;4;4;CNWP_PCHOP,CNWP_CHG,CNWP_VDP,CNWP_VDR,"))
                .anyMatch(line -> line.contains("0.5*(1+SIGN(u[2]-0.5000000000000000))*u[1]"));
        // An MMC's, across its DC terminal, on its own current source.
        assertThat(lines).contains("_c_fu;CNWP_ICH;4;4;CNWP_ICH,CNWP_CHG,CNWP_VDP,CNWP_VDR,");
        // CNEP, offshore and grid-forming, neither.
        assertThat(lines).noneMatch(line -> line.startsWith("_c_fu;CNEP_PLG;") || line.startsWith("_c_fu;CNEP_CHG;"));
        assertThat(lines).filteredOn(line -> !line.startsWith("!")).allMatch(line -> line.length() <= EmtpNetlistWriter.MAX_LINE);
    }

    /** An MMC's chopper across its DC terminal (PROMOTioN's A1 and B1): its current source from its DC terminal's node to its return's,
     * between ties of its own, its RC across it, its current {@code -d u / R} on its terminal's voltage - no term of the MMC's DC current. */
    @Test
    void writesAnMmcsChopperAcrossItsDcTerminal(@TempDir Path tempDir) throws IOException {
        Network network = EmtExtensionsXmlReader.readNetwork(EmtpVoltageSourceConverterTest.class.getResourceAsStream("/promotion-dc.xiidm"),
                EmtpVoltageSourceConverterTest.class.getResourceAsStream("/promotion-dc-extensions.xml"));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        List<String> lines = Files.readAllLines(EmtpNetlists.write(network, tempDir, new EmtpSimulationSettings(20.0e-6, 0.1, FREQUENCY)),
                StandardCharsets.ISO_8859_1);

        assertThat(lines).contains("_cI;CA1_CH;6;6;CA1_CHP,CA1_CHR,CA1_ICH,CA1_CHV,CA1_CHI,CA1_CHPW,", "_c_fu;CA1_ICH;4;4;CA1_ICH,CA1_DCH,CA1_VDP,CA1_VDR,")
                .anyMatch(line -> line.startsWith("_RLC;CA1_CHS;2;2;"));
        assertThat(lines).filteredOn(line -> line.startsWith("_c_fu;CA1_IDCF;")).allMatch(line -> !line.contains("CA1_DCH"));
        assertThat(lines).filteredOn(line -> !line.startsWith("!")).allMatch(line -> line.length() <= EmtpNetlistWriter.MAX_LINE);
    }

    /** A hybrid DC breaker opened through a DC fault (example 4 with DCB): its main branch's switch closed from the steady state, opened
     * at the order whatever its current; its ZnO absorber across it, its first segment from 1e-3 pu; the fault's switch and resistance. */
    @Test
    void writesAHybridBreakerOpenedThroughADcFault(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(bench("vsc-three-terminal-dc-breaker"), tempDir,
                new EmtpSimulationSettings(20.0e-6, 0.2, FREQUENCY), List.of(new DcFault("FDC", "DC2L", 10.0, 0.1, 1.0),
                        DcSwitchOperation.opening("DCB", 0.103))), StandardCharsets.ISO_8859_1);

        assertThat(lines).contains("_Sw0;DCB;2;2;DCB_S,DC2L,", "_RLC;DCB_R;2;2;DC2P,DCB_S,", "_ZnO;DCB_ZNO;2;2;DC2P,DC2L,",
                "750000.0000000000,,,1e-06,15,5,1,?i,", "10000.00000000000 26.00000000000000 0.001000000000000000", "_Sw0;FDC;2;2;DC2L,DFLT1,");
        String main = lines.get(lines.indexOf("_Sw0;DCB;2;2;DCB_S,DC2L,") + 1);
        assertThat(main).startsWith("-1," + EmtpNetlistWriter.number(NumericalAids.switchingInstant(0.103, 20.0e-6)) + ",1000000000.000000,");
    }

    /** A hybrid DC breaker opened then reclosed: a main branch's switch per interval closed, the second closing at the reclosing's order and
     * never opening, beside the first. */
    @Test
    void writesAHybridBreakerReclosed(@TempDir Path tempDir) throws IOException {
        List<String> lines = Files.readAllLines(EmtpNetlists.write(bench("vsc-three-terminal-dc-breaker"), tempDir,
                new EmtpSimulationSettings(20.0e-6, 0.3, FREQUENCY), List.of(new DcFault("FDC", "DC2L", 10.0, 0.1, 0.15),
                        DcSwitchOperation.opening("DCB", 0.103), new DcSwitchOperation("DCB", 0.2, BreakerAction.CLOSE))), StandardCharsets.ISO_8859_1);

        assertThat(lines).contains("_Sw0;DCB;2;2;DCB_S,DC2L,", "_Sw0;DCB_2;2;2;DCB_S,DC2L,");
        String second = lines.get(lines.indexOf("_Sw0;DCB_2;2;2;DCB_S,DC2L,") + 1);
        assertThat(second).startsWith(EmtpNetlistWriter.number(NumericalAids.switchingInstant(0.2, 20.0e-6)) + ",1E15,");
    }

    /**
     * Upstream's {@code AtpSolverIntegrationTest#aReclosedDcBreakerRechargesTheDeadLine}: example 4's MMC grid with its DC breaker, every
     * station protected at 2 pu, the solid fault on DC3P from 0.3 to 0.5 s, DCB opened at 0.302 s and reclosed at 0.6 s onto the dead line,
     * T3 opened at 0.36 s ({@code dc-fault-dc3p-solid-0.3-0.5-breaker-dcb-0.302-reclose-0.6-t3-open-0.36}) - held to ATP's checks: VSC3
     * blocked by its protection; DC3P 0.15 to 0.3 pu before the reclosing, VSC3's cut current in its capacitor; its crest once reclosed
     * 1.1 to 1.35 pu; within 2e-4 pu of DC2P from 0.9 s - from 0.8 s before upstream's 1f71cc38, ATP 4.2e-4 at 0.8 s since -; VSC1 and
     * VSC2 never blocked, their powers within 4e-3 pu of the load flow's
     * without VSC3 at 1.5-2.0 s. Kept in {@code target/emtp/dc-breaker-reclose}.
     *
     * <p>Run 2026-11-15: DC3P 0.211 pu before the reclosing, its crest 1.242 pu (ATP 1.24), 1.6e-4 pu from DC2P at 0.8 s; VSC1 0.578 and
     * VSC2 -0.573 pu at the end, on the load flow's without VSC3.
     */
    @Test
    @Tag("emtp")
    void aReclosedDcBreakerRechargesTheDeadLine() {
        double runEnd = 2.0;
        Network network = ExampleNetworks.readVscBench("vsc-three-terminal-dc-breaker-mmc", EmtExtensionsXmlReader::readNetwork);
        network.getVoltageSourceConverters().forEach(c -> c.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.0, 0.0)));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        List<EmtEvent> events = EmtEventsXml.read(ExampleNetworks.resource("/events/dc-fault-dc3p-solid-0.3-0.5-breaker-dcb-0.302-reclose-0.6-t3-open-0.36.xml"));
        EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(network, Path.of("target", "emtp", "dc-breaker-reclose"), new EmtpSimulationSettings(20.0e-6, runEnd,
                FREQUENCY), events), EmtpSettings.defaults()).output();
        Network withoutVsc3 = ExampleNetworks.readVscBench("vsc-three-terminal-dc-breaker-mmc", EmtExtensionsXmlReader::readNetwork);
        withoutVsc3.getVoltageSourceConverter("VSC3").getTerminal1().disconnect();
        ExampleNetworks.runLoadFlow(withoutVsc3);
        String dc3p = EmtpVoltageSourceConverters.dcVoltageScope("DC3P");
        String dc2p = EmtpVoltageSourceConverters.dcVoltageScope("DC2P");
        double base = 5.0e5;
        System.out.printf(Locale.ROOT, "DC3P %.3f pu before the reclosing, crest %.3f pu after, %.2e pu from DC2P at 0.8-0.82 s; VSC1 %.4f, VSC2 %.4f pu%n",
                output.mean(dc3p, 0.55, 0.6) / base, output.peakAbsolute(dc3p, 0.6, runEnd) / base,
                (output.mean(dc3p, 0.8, 0.82) - output.mean(dc2p, 0.8, 0.82)) / base, output.mean("control:VSC1_P", 1.5, runEnd),
                output.mean("control:VSC2_P", 1.5, runEnd));
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(output.firstTimeBelow("control:VSC3_RUN", 0.5, 0.1)).as("VSC3 blocked at, s: by its protection").isBetween(0.3, 0.301);
        softly.assertThat(output.mean(dc3p, 0.55, 0.6) / base).as("DC3P before the reclosing, pu").isBetween(0.15, 0.3);
        softly.assertThat(output.peakAbsolute(dc3p, 0.6, runEnd) / base).as("DC3P's crest once reclosed, pu").isBetween(1.1, 1.35);
        for (double start = 0.9; start < runEnd - 1.0e-9; start += 0.1) {
            softly.assertThat(output.mean(dc3p, start, start + 0.02) / base).as("DC3P from %.1f s, pu: DC2P's", start)
                    .isCloseTo(output.mean(dc2p, start, start + 0.02) / base, within(2.0e-4));
        }
        for (String id : List.of("VSC1", "VSC2")) {
            VoltageSourceConverter left = withoutVsc3.getVoltageSourceConverter(id);
            double rating = ((AveragedConverterModel) network.getVoltageSourceConverter(id).getExtension(VoltageSourceConverterModel.class)).getRatedApparentPower();
            softly.assertThat(output.firstTimeBelow("control:" + id + "_RUN", 0.5, 0.1)).as("%s blocked, s: never", id).isNaN();
            softly.assertThat(output.mean("control:" + id + "_P", 1.5, runEnd)).as("%s power at the end, pu: its droop's without VSC3", id)
                    .isCloseTo(left.getTerminal1().getP() / rating, within(0.004));
        }
        softly.assertAll();
    }

    /**
     * Upstream's {@code AtpSolverIntegrationTest#aMeshedGridsFaultedLineIsCutOffAtBothEndsNoStationBlocked}: example 4 meshed, its three
     * MMC stations protected at 2.3 pu - 2 pu before upstream's {@code 1f71cc38}: the droop's power loop's proportional gain since took
     * VSC3's arms past it -, a solid fault at DCL2's midpoint from 0.3 to 0.5 s, DCB and DCB3 opened at 0.302 s and reclosed at
     * 0.6 s ({@code dc-fault-dc2m-solid-0.3-0.5-breakers-dcb-dcb3-0.302-reclose-0.6}) - held to ATP's checks: no station blocked; each
     * power back within 2e-4 pu of its before the fault's at 1-2 s; each DC voltage within 0.02 pu of 1 through the isolation; VSC3's DC
     * current's crest 6.5 to 8.5 pu; VSC3's power 0.3 to 0.395 pu and VSC2's -0.8 to -0.73 through the isolation. Kept in {@code
     * target/emtp/meshed-reclose}.
     *
     * <p>Run 2026-11-15: no station blocked; VSC3's DC current's crest 7.58 pu (ATP 7.5); VSC3's power 0.329 pu through the isolation (ATP
     * 0.33), VSC2's -0.764; every power back within 5e-6 pu, the DC voltages 0.995 to 1.000 through the isolation.
     */
    @Test
    @Tag("emtp")
    void aMeshedGridsFaultedLineIsCutOffAtBothEndsNoStationBlocked() {
        double runEnd = 2.0;
        Network network = ExampleNetworks.readVscBench("vsc-three-terminal-meshed-mmc", EmtExtensionsXmlReader::readNetwork);
        network.getVoltageSourceConverters().forEach(c -> c.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.3, 0.0)));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        List<EmtEvent> events = EmtEventsXml.read(ExampleNetworks.resource("/events/dc-fault-dc2m-solid-0.3-0.5-breakers-dcb-dcb3-0.302-reclose-0.6.xml"));
        EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(network, Path.of("target", "emtp", "meshed-reclose"), new EmtpSimulationSettings(20.0e-6, runEnd,
                FREQUENCY), events), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (int index = 1; index <= 3; index++) {
            String id = "VSC" + index;
            double before = output.mean("control:" + id + "_P", 0.2, 0.3);
            System.out.printf(Locale.ROOT, "%s power %.4f before, %.4f through the isolation, %.2e back; DC voltage %.4f through%n", id, before,
                    output.mean("control:" + id + "_P", 0.4, 0.5), output.mean("control:" + id + "_P", 1.0, runEnd) - before,
                    output.mean("control:" + id + "_VDC", 0.35, 0.6));
            softly.assertThat(output.firstTimeBelow("control:" + id + "_RUN", 0.5, 0.1)).as("%s blocked, s: never", id).isNaN();
            softly.assertThat(output.mean("control:" + id + "_P", 1.0, runEnd)).as("%s power at the end, pu: before the fault's", id)
                    .isCloseTo(before, within(2.0e-4));
            softly.assertThat(output.mean("control:" + id + "_VDC", 0.35, 0.6)).as("%s DC voltage through the isolation, pu", id).isCloseTo(1.0, within(0.02));
        }
        System.out.printf(Locale.ROOT, "VSC3 DC current's crest %.3f pu%n", output.peakAbsolute("control:VSC3_IDC", 0.3, 0.31));
        softly.assertThat(output.peakAbsolute("control:VSC3_IDC", 0.3, 0.31)).as("VSC3's DC current's crest, pu").isBetween(6.5, 8.5);
        softly.assertThat(output.mean("control:VSC3_P", 0.4, 0.5)).as("VSC3's power through the isolation, pu").isBetween(0.3, 0.395);
        softly.assertThat(output.mean("control:VSC2_P", 0.4, 0.5)).as("VSC2's power through the isolation, pu").isBetween(-0.8, -0.73);
        softly.assertAll();
    }

    /**
     * Run live from EMTP's steady state over 0.5 s: every bus within 1e-4 pu and 0.01 degree of the load flow, every DC node within 1e-4
     * pu, VSC1's powers within 1e-3 pu; VSC2, on the DC voltage, carries the converters' reactor losses besides the load flow's, its power
     * within 5e-3 pu - as upstream's backends and PSCAD Professional ({@code PscadProExampleCoverageTest}). Kept in {@code
     * target/emtp/vsc-monopole-2}.
     *
     * <p>Run 2026-11-14: the buses within 2.0e-5 pu and 5.2e-3 degree, the DC nodes within 8 V of 500 kV, VSC1 within 1e-4 pu, VSC2 2.6e-3
     * pu from the load flow's. The EMFs a step ahead of the PLL's angle: a step behind, as EMTP's network takes them, the run started
     * 0.09 degree off and took 0.3 s to settle.
     */
    @Test
    @Tag("emtp")
    void theMonopoleRunsOnItsLoadFlow() {
        Network network = bench();
        EmtpSimulationSettings settings = new EmtpSimulationSettings(20.0e-6, 0.5, FREQUENCY);
        EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(network, Path.of("target", "emtp", "vsc-monopole-2"), settings), EmtpSettings.defaults()).output();
        double[] last = {0.48, 0.5};
        SoftAssertions softly = new SoftAssertions();
        for (Bus bus : network.getBusBreakerView().getBuses()) {
            double crest = bus.getV() * 1.0e3 * Math.sqrt(2.0 / 3.0);
            var phasor = output.fundamentalPhasor(EmtpNetlistWriter.voltageScope(bus.getId(), 'A'), FREQUENCY, last[0], last[1]);
            double pu = phasor.magnitude() / crest - 1.0;
            double degrees = Math.IEEEremainder(-Math.toDegrees(phasor.angleRadians()) - bus.getAngle(), 360.0);
            System.out.printf(Locale.ROOT, "%s: %.2e pu, %.2e degree%n", bus.getId(), pu, degrees);
            softly.assertThat(pu).as("%s, pu", bus.getId()).isCloseTo(0.0, within(1.0e-4));
            softly.assertThat(degrees).as("%s, degrees", bus.getId()).isCloseTo(0.0, within(0.01));
        }
        for (DcNode node : network.getDcNodes()) {
            double kv = output.mean(EmtpVoltageSourceConverters.dcVoltageScope(node.getId()), last[0], last[1]) / 1.0e3;
            System.out.printf(Locale.ROOT, "%s: %.4f kV, load flow %.4f%n", node.getId(), kv, node.getV());
            softly.assertThat((kv - node.getV()) / node.getNominalV()).as("%s, pu", node.getId()).isCloseTo(0.0, within(1.0e-4));
        }
        for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            String id = converter.getId();
            double p = output.mean("control:" + id + "_P", last[0], last[1]) - converter.getTerminal1().getP() / RATING_MVA;
            double q = output.mean("control:" + id + "_Q", last[0], last[1]) - converter.getTerminal1().getQ() / RATING_MVA;
            System.out.printf(Locale.ROOT, "%s: P %.2e pu, Q %.2e pu off the load flow%n", id, p, q);
            double tolerance = "VSC2".equals(id) ? 5.0e-3 : 1.0e-3;
            softly.assertThat(p).as("%s's power, pu", id).isCloseTo(0.0, within(tolerance));
            softly.assertThat(q).as("%s's reactive power, pu", id).isCloseTo(0.0, within(1.0e-3));
        }
        softly.assertAll();
    }

    /**
     * A symmetric monopole - each converter's DC capacitor split, its midpoint earthed - through a solid pole-to-earth fault on DC2P from
     * 0.3 s to the end, run 1 s: its DC side shifted to earth, DC2P at earth and the negative poles at some -500 kV from 0.5 s on - what
     * upstream holds ATP, Xyce and Kestrel to alike ({@code BackendComparisonTest#allThreeBackendsCarryASymmetricMonopoleThroughAPoleToEarthFault}:
     * DC2P within 10 V of earth, DC1N 490 to 502 kV below it). PSCAD refuses a converter's own DC earthing. Kept in {@code
     * target/emtp/<bench>-dc-fault}.
     *
     * <p>Run 2026-11-15: DC2P 0.75 V, DC1N 497.81 kV below earth from 0.5 s, on the two-level converters and the MMCs alike - the DC
     * voltage station holding 500 kV across its terminals either way.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"vsc-symmetric-monopole-infinite-buses", "vsc-symmetric-monopole-mmc"})
    @Tag("emtp")
    void aSymmetricMonopoleShiftsToEarthThroughAPoleToEarthFault(String name) {
        EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(bench(name), Path.of("target", "emtp", name + "-dc-fault"),
                new EmtpSimulationSettings(20.0e-6, 1.0, FREQUENCY), List.of(new DcFault("F", "DC2P", 0.0, 0.3, 10.0))), EmtpSettings.defaults()).output();
        double dc2p = output.mean(EmtpVoltageSourceConverters.dcVoltageScope("DC2P"), 0.5, 1.0);
        double dc1n = output.mean(EmtpVoltageSourceConverters.dcVoltageScope("DC1N"), 0.5, 1.0);
        System.out.printf(Locale.ROOT, "%s: DC2P %.2f V, DC1N %.2f kV after the fault%n", name, dc2p, dc1n / 1.0e3);
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(dc2p).as("%s, DC2P after the fault, V", name).isCloseTo(0.0, within(10.0));
        softly.assertThat(-dc1n / 1.0e3).as("%s, DC1N after the fault, kV below earth", name).isBetween(490.0, 502.0);
        softly.assertAll();
    }

    /** A blockable MMC earthing its midpoint: its equivalent capacitor behind a diode on both sides - its halves from {@code _CQ} to {@code
     * _CE}, its DC current's return tie on {@code _CE}, a diode from {@code _CE} into the return, bypassed while it runs. */
    @Test
    void writesASymmetricMonopolesBlockedMmcBehindDiodesOnBothSides(@TempDir Path tempDir) throws IOException {
        Network network = bench("vsc-symmetric-monopole-mmc");
        List<String> lines = Files.readAllLines(EmtpNetlists.write(network, tempDir, new EmtpSimulationSettings(20.0e-6, 1.0, FREQUENCY),
                List.of(new ConverterBlocking("VSC2", 0.3))), StandardCharsets.ISO_8859_1);
        String ret = EmtpVoltageSourceConverters.dcNode(network.getVoltageSourceConverter("VSC2").getDcTerminal2().getDcNode());
        assertThat(lines).contains("_RLC;VSC2_CDC1;2;2;VSC2_CQ,VSC2_MID,", "_RLC;VSC2_CDC2;2;2;VSC2_MID,VSC2_CE,", "_RLC;VSC2_TR;2;2;VSC2_DCR,VSC2_CE,",
                "_D0;VSC2_CDIE;2;2;VSC2_CL," + ret + ",", "_RLC;VSC2_CDRE;2;2;VSC2_CE,VSC2_CL,").noneMatch(l -> l.startsWith("_RLC;VSC1_CDC2;2;2;VSC1_MID,VSC1_CE"));
    }

    /** A converter under a plant control (upstream's REPC_A, typed or as a black box) refused by name, not written without it. */
    @Test
    void refusesAConvertersPlantControl(@TempDir Path tempDir) {
        EmtpSimulationSettings settings = new EmtpSimulationSettings(20.0e-6, 0.1, FREQUENCY);
        Network typed = ExampleNetworks.withRepcAPlantControl(bench(), "VSC2");
        assertThatThrownBy(() -> EmtpNetlists.write(typed, tempDir.resolve("typed"), settings)).isInstanceOf(PowsyblException.class)
                .hasMessageContaining("VSC2").hasMessageContaining("its plant control (REPC_A, typed or black box) is not written");
        Network box = ExampleNetworks.withBlackBoxRepcAPlantControl(ExampleNetworks.withRepcAPlantControl(bench(), "VSC2"), "VSC2");
        assertThatThrownBy(() -> EmtpNetlists.write(box, tempDir.resolve("box"), settings)).isInstanceOf(PowsyblException.class)
                .hasMessageContaining("its plant control (REPC_A, typed or black box) is not written");
    }

    /**
     * A blockable converter whose AC side is earthed refused, as upstream's backends refuse it ({@code VscCommonModePath#refuse}): blocked
     * between the infinite buses themselves ({@code vsc-monopole-infinite-buses-2}), VSC2's EMFs, centred on its DC midpoint, sit half its
     * DC voltage above the infinite bus's earthed star, which carried tens of kA of DC zero sequence (2026-12-03); behind its converter
     * transformer, its valve side an ungrounded star ({@code -transformers}), written.
     */
    @Test
    void refusesABlockableConverterWhoseAcSideIsEarthed(@TempDir Path tempDir) throws IOException {
        EmtpSimulationSettings settings = new EmtpSimulationSettings(20.0e-6, 1.0, FREQUENCY);
        List<EmtEvent> blocking = List.of(new ConverterBlocking("VSC2", 0.3));
        assertThatThrownBy(() -> EmtpNetlists.write(bench(), tempDir.resolve("earthed"), settings, blocking))
                .isInstanceOf(PowsyblException.class).hasMessageContaining("VSC2");
        assertThat(EmtpNetlists.write(bench("vsc-monopole-infinite-buses-2-transformers"), tempDir.resolve("isolated"), settings, blocking))
                .isRegularFile();
    }

    /**
     * Upstream's {@code AtpSolverIntegrationTest#aSymmetricMonopolesInverterBlockedAndDeblocked} on its MMCs ({@code
     * vsc-symmetric-monopole-mmc}, valve windings earthed through 5 kohm): VSC2 blocked at 0.3 s, deblocked at 0.5 s, run 1 s - its
     * equivalent capacitor behind a diode on both sides. Held to ATP's checks: VSC2 idle while blocked, VSC1's DC voltage peaking between
     * 1.02 and 1.12 pu, VSC2 back on -0.8 pu and the DC voltage on 1 pu at the end within 1e-3, each station's poles summing to within 1
     * kV of earth over every 20 ms. Kept in {@code target/emtp/mmc-symmetric-blocked}.
     *
     * <p>Run 2026-11-16: VSC2 2.24e-4 pu blocked (ATP 2e-4); VSC1's DC voltage up to 1.0879 pu (ATP 1.083); at the end VSC2 -0.7999 pu,
     * the DC voltage 0.9999; the poles' sum within 0.73 kV (ATP 0.52).
     */
    @Test
    @Tag("emtp")
    void aSymmetricMonopolesMmcBlockedAndDeblocked() {
        double runEnd = 1.0;
        EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(bench("vsc-symmetric-monopole-mmc"), Path.of("target", "emtp", "mmc-symmetric-blocked"),
                new EmtpSimulationSettings(20.0e-6, runEnd, FREQUENCY), List.of(new ConverterBlocking("VSC2", 0.3), new ConverterDeblocking("VSC2", 0.5))),
                EmtpSettings.defaults()).output();
        double blocked = output.mean("control:VSC2_P", 0.34, 0.5);
        double peak = output.peakAbsolute("control:VSC1_VDC", 0.3, 0.5);
        double p2 = output.mean("control:VSC2_P", runEnd - 0.1, runEnd);
        double vdc1 = output.mean("control:VSC1_VDC", runEnd - 0.1, runEnd);
        double worst = worstPoleSum(output, 0.0, runEnd);
        System.out.printf(Locale.ROOT, "VSC2 %.2e pu blocked; VSC1's DC voltage up to %.4f pu; at the end VSC2 %.4f pu, DC %.4f pu; poles' sum within %.2f kV%n",
                blocked, peak, p2, vdc1, worst / 1.0e3);
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(blocked).as("VSC2 power blocked, pu: an idle bridge").isCloseTo(0.0, within(1.0e-3));
        softly.assertThat(peak).as("VSC1 DC voltage's peak once VSC2 is blocked, pu").isBetween(1.02, 1.12);
        softly.assertThat(p2).as("VSC2 power at the end, pu: deblocked").isCloseTo(-0.8, within(1.0e-3));
        softly.assertThat(vdc1).as("VSC1 DC voltage at the end, pu").isCloseTo(1.0, within(1.0e-3));
        softly.assertThat(worst / 1.0e3).as("a station's poles, kV off symmetric about earth").isLessThan(1.0);
        softly.assertAll();
    }

    /**
     * Upstream's {@code AtpSolverIntegrationTest#aSymmetricMonopolesProtectionsBlockItOnAPoleToPoleFault} on its MMCs: protected at 2 pu,
     * no DC reactor added, through a solid pole-to-pole fault from DC2P to DC2N from 0.3 s, run 1 s - VSC2 blocked by its protection
     * first, VSC1 as the discharge reaches it, ATP's 0.22 and 3.6 ms after the fault, within 0.5 ms; then every 0.2 s VSC2's AC side a
     * bolted short behind its reactor, {@code Q X / V^2} within 0.03 of 1; a station's poles summing to within 2.2 kV of earth from 0.34
     * s. Kept in {@code target/emtp/mmc-symmetric-pole-to-pole}.
     *
     * <p>Run 2026-11-16: VSC2 blocked 0.25 ms after the fault, VSC1 3.59 ms (ATP 0.22 and 3.6); {@code Q X / V^2} 0.986 to 0.992 (ATP
     * 0.986); VSC1's DC voltage 0.0887 pu (ATP 0.089); the poles' sum within 1.56 kV (ATP 1.1).
     */
    @Test
    @Tag("emtp")
    void aSymmetricMonopolesMmcProtectionsBlockItOnAPoleToPoleFault() {
        double fault = 0.3;
        double runEnd = 1.0;
        Network network = ExampleNetworks.readVscBench("vsc-symmetric-monopole-mmc", EmtExtensionsXmlReader::readNetwork);
        network.getVoltageSourceConverters().forEach(c -> c.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.0, 0.0)));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(network, Path.of("target", "emtp", "mmc-symmetric-pole-to-pole"),
                new EmtpSimulationSettings(20.0e-6, runEnd, FREQUENCY), List.of(new DcFault("F", "DC2P", 0.0, fault, 10.0, "DC2N"))), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        String[] ids = {"VSC1", "VSC2"};
        double[] atp = {3.6e-3, 0.22e-3};
        for (int k = 0; k < 2; k++) {
            double blocked = output.firstTimeBelow("control:" + ids[k] + "_RUN", 0.5, 0.2) - NumericalAids.switchingInstant(fault, 20.0e-6);
            System.out.printf(Locale.ROOT, "%s blocked %.2f ms after the fault (ATP %.2f)%n", ids[k], blocked * 1.0e3, atp[k] * 1.0e3);
            softly.assertThat(blocked).as("%s blocked after the fault, s, against ATP's", ids[k]).isCloseTo(atp[k], within(0.5e-3));
        }
        double reactance = ((AveragedConverterModel) network.getVoltageSourceConverter("VSC2").getExtension(VoltageSourceConverterModel.class))
                .getPhaseReactorReactance();
        for (double start = 0.4; start < runEnd - 1.0e-9; start += 0.2) {
            double v2 = output.mean("control:VSC2_VAC", start, start + 0.2);
            double shortCircuit = output.mean("control:VSC2_Q", start, start + 0.2) / (v2 * v2) * reactance;
            System.out.printf(Locale.ROOT, "from %.1f s: VSC2 Q X / V^2 %.4f; VSC1 DC %.4f pu%n", start, shortCircuit, output.mean("control:VSC1_VDC", start, start + 0.2));
            softly.assertThat(shortCircuit).as("VSC2 Q X / V^2 from %.1f s", start).isCloseTo(1.0, within(0.03));
        }
        double worst = worstPoleSum(output, 0.34, runEnd);
        System.out.printf(Locale.ROOT, "the poles' sum within %.2f kV from 0.34 s%n", worst / 1.0e3);
        softly.assertThat(worst / 1.0e3).as("a station's poles from 0.34 s, kV off symmetric about earth").isLessThan(2.2);
        softly.assertAll();
    }

    /** The largest a station's two poles sum to, V, in absolute value, over each 20 ms from {@code from} to {@code to}. */
    private static double worstPoleSum(EmtpOutput output, double from, double to) {
        double worst = 0.0;
        for (double start = from; start < to - 1.0e-9; start += 0.02) {
            for (String station : List.of("1", "2")) {
                double end = Math.min(start + 0.02, to);
                worst = Math.max(worst, Math.abs(output.mean(EmtpVoltageSourceConverters.dcVoltageScope("DC" + station + "P"), start, end)
                        + output.mean(EmtpVoltageSourceConverters.dcVoltageScope("DC" + station + "N"), start, end)));
            }
        }
        return worst;
    }

    /**
     * Upstream's {@code dc-fault-protected}: example 4 on its droops, each station with a 100 mH DC reactor and protected against its arms'
     * overcurrent at 2 pu, no delay, through a solid fault on DC3P from 0.3 s to the end, no order to block, run 1.4 s - held to the checks
     * upstream holds ATP and Kestrel to, which the overlay holds PSCAD Professional to ({@code
     * PscadProConvertersTest#theStationsProtectionsBlockThemOnASolidDcFault}): the protections blocking VSC3, VSC2 and VSC1 in turn - ATP's
     * 0.85, 4.67 and 9.93 ms after the fault -; then every 0.2 s VSC3's AC side a bolted short behind its phase reactor, {@code Q / V^2} its
     * {@code 1 / X} within 0.07, its DC side at earth; VSC1 and VSC2 rectifying into the fault through the DC lines, VSC2's DC voltage within
     * [0.03, 0.15], VSC1's 0.01 above it, each drawing more than 0.4 pu. Kept in {@code target/emtp/dc-fault-protected}.
     *
     * <p>Run 2026-11-15: VSC3, VSC2 and VSC1 blocked 0.85, 4.67 and 9.93 ms after the fault - ATP's to the hundredth of a millisecond -;
     * VSC3's {@code Q / V^2} 6.650 to 6.702 against 6.667, its DC voltage within 2.6e-3 pu of earth, its capacitor ringing behind its bridge
     * inductance; VSC2's DC voltage 0.070 to 0.080 pu, VSC1's 0.103 to 0.119; their powers 0.50 to 0.95 pu, rising as their DC currents do.
     */
    @Test
    @Tag("emtp")
    void theStationsProtectionsBlockThemOnASolidDcFault() {
        blockedInTurnAndFedThroughTheBridges(protectedWithDcReactors(), "dc-fault-protected", new double[] {9.93e-3, 4.67e-3, 0.85e-3}, 0.07);
    }

    /**
     * Upstream's {@code mmc-protected}: example 4's MMC stations protected at 2 pu through the same solid fault on DC3P - each equivalent
     * capacitor behind its diode once blocked, charging, never discharging -, held to the same checks, ATP's instants 0.25, 3.09 and 6.93
     * ms after the fault and VSC3's {@code Q / V^2} within 0.6 of {@code 1 / X} ({@code PscadProConvertersTest#theMmcsProtectionsBlockThemOnASolidDcFault}).
     * Kept in {@code target/emtp/mmc-protected}.
     *
     * <p>Run 2026-11-15: VSC3, VSC2 and VSC1 blocked 0.25, 3.09 and 6.91 ms after the fault - ATP's 0.25, 3.09 and 6.93 -; VSC3's {@code Q /
     * V^2} 13.087 to 13.295 against 13.333 (PSCAD's 13.08 to 13.26), its DC voltage within 4e-4 pu of earth; VSC2's DC voltage 0.086 to
     * 0.100 pu, VSC1's 0.126 to 0.146.
     */
    @Test
    @Tag("emtp")
    void theMmcsProtectionsBlockThemOnASolidDcFault() {
        Network network = ExampleNetworks.readVscBench("vsc-three-terminal-all-droop-mmc", EmtExtensionsXmlReader::readNetwork);
        network.getVoltageSourceConverters().forEach(c -> c.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.0, 0.0)));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        blockedInTurnAndFedThroughTheBridges(network, "mmc-protected", new double[] {6.93e-3, 3.09e-3, 0.25e-3}, 0.6);
    }

    /**
     * Upstream's {@code dc-fault-stations-open}: the protected two-level stations with their DC reactors through the solid fault on DC3P
     * at 0.3 s, their transformers' station ends opened at 0.36 s at their currents' zeros - held to ATP's checks ({@code
     * AtpSolverIntegrationTest#theStationsAcBreakersCutTheBridgesOffASolidDcFault}, which {@code PscadProConvertersTest} holds PSCAD
     * Professional to): every station blocked by its protection before its breaker opens, nothing drawn from the AC side once it has;
     * VSC1's and VSC2's DC currents died out, their DC voltages at earth; VSC3's freewheeling through its bridge's diodes at 0.9193 of its
     * 0.4-0.6 s mean 0.6 s on, within 0.0015. Run 1.2 s, kept in {@code target/emtp/dc-fault-stations-open}.
     *
     * <p>Run 2026-11-15: the stations blocked 0.85, 4.67 and 9.93 ms after the fault, nothing drawn once cut off (1e-7 pu); VSC3's DC
     * current 20.51 pu, 0.9193 of it 0.6 s on - ATP's -, its capacitor ringing to 0.38 pu behind its bridge inductance (without it, left out
     * at first, 0.8516 and no ringing).
     */
    @Test
    @Tag("emtp")
    void theStationsAcBreakersCutTheBridgesOffASolidDcFault() {
        EmtpOutput output = stationsOpen(protectedWithDcReactors(), "dc-fault-stations-open");
        SoftAssertions softly = new SoftAssertions();
        cutOffTheirAcSides(softly, output);
        double early = output.mean("control:VSC3_IDC", 0.4, 0.6);
        double decay = output.mean("control:VSC3_IDC", 1.0, 1.2) / early;
        System.out.printf(Locale.ROOT, "VSC3 DC current %.3f pu at 0.4-0.6 s, %.4f of it at 1.0-1.2 s (ATP 0.9193); its DC voltage's crest %.3f%n", early, decay,
                output.peakAbsolute("control:VSC3_VDC", 1.0, 1.2));
        softly.assertThat(early).as("VSC3 DC current at 0.4-0.6 s, pu").isGreaterThan(15.0);
        softly.assertThat(decay).as("VSC3 DC current at 1.0-1.2 s against 0.4-0.6 s: ATP's").isCloseTo(0.9193, within(0.0015));
        softly.assertThat(output.peakAbsolute("control:VSC3_VDC", 1.0, 1.2)).as("VSC3 DC voltage at the end, pu: its capacitor ringing").isGreaterThan(0.2);
        softly.assertAll();
    }

    /**
     * Upstream's {@code mmc-stations-open}: the same with the protected MMC stations, no DC reactor added - held to ATP's checks ({@code
     * AtpSolverIntegrationTest#theStationsAcBreakersLetAnMmcsDcCurrentDieOut}): VSC3's DC current round its arms' DC equivalent ATP's
     * 5.8125 pu at 0.4-0.5 s within 0.03, 0.387 of it the next 0.1 s within 0.01, under 0.2% of it at 1.1-1.2 s. Kept in {@code
     * target/emtp/mmc-stations-open}.
     *
     * <p>Run 2026-11-15: VSC3's DC current 5.8185 pu, 0.3867 of it the next 0.1 s, 1.4e-3 of it at the end - ATP's 5.8125 and 0.387.
     */
    @Test
    @Tag("emtp")
    void theStationsAcBreakersLetAnMmcsDcCurrentDieOut() {
        Network network = ExampleNetworks.readVscBench("vsc-three-terminal-all-droop-mmc", EmtExtensionsXmlReader::readNetwork);
        network.getVoltageSourceConverters().forEach(c -> c.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.0, 0.0)));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        EmtpOutput output = stationsOpen(network, "mmc-stations-open");
        SoftAssertions softly = new SoftAssertions();
        cutOffTheirAcSides(softly, output);
        double current = output.mean("control:VSC3_IDC", 0.4, 0.5);
        double decay = output.mean("control:VSC3_IDC", 0.5, 0.6) / current;
        double end = output.mean("control:VSC3_IDC", 1.1, 1.2) / current;
        System.out.printf(Locale.ROOT, "VSC3 DC current %.4f pu at 0.4-0.5 s (ATP 5.8125), %.4f of it the next 0.1 s (ATP 0.387), %.2e at 1.1-1.2 s%n", current, decay,
                end);
        softly.assertThat(current).as("VSC3 DC current at 0.4-0.5 s, pu: ATP's").isCloseTo(5.8125, within(0.03));
        softly.assertThat(decay).as("VSC3 DC current at 0.5-0.6 s against 0.4-0.5 s: ATP's").isCloseTo(0.387, within(0.01));
        softly.assertThat(end).as("VSC3 DC current at 1.1-1.2 s against 0.4-0.5 s: died out").isLessThan(0.002);
        softly.assertAll();
    }

    /**
     * Upstream's {@code AtpSolverIntegrationTest#aStationRestartsItselfTwiceThenStaysBlocked}: example 4's MMC grid with its DC breaker,
     * every station protected at 2 pu, VSC3's protection restarting it ({@code AutomaticRestart}: above 0.5 pu for 20 ms, blocked 0.1 s at
     * least, twice at most), VSC3 with an active power recovery ramp of 2 pu/s; DC3P faulted three times ({@code
     * dc-faults-dc3p-solid-0.3-1.2-1.9-breaker-dcb-0.302-t3-open-0.36-close-0.55}), DCB opened and left open, T3 opened and reclosed - held
     * to ATP's checks: VSC3 blocked at each fault; restarted first on its DC voltage, 20 ms after it rose past 0.5 pu once T3 reclosed,
     * then on its minimum blocked time, 0.1 s after its second trip; blocked for good after its third; its section on its droop at 1.028
     * pu, its power about 0, while it runs; its DC current's crest 3 to 4.5 pu at its first restart; VSC1 and VSC2 never blocked. Run 2.5 s,
     * kept in {@code target/emtp/station-restart}.
     *
     * <p>Run 2026-11-15, ATP's to the step: VSC3 blocked at 0.3002, 1.2003 and 1.9003 s, restarted at 0.5746 s - its DC voltage up at
     * 0.5546 s - and 1.3003 s; its DC current's crest 3.67 pu at the first restart (ATP 3.7); its section at 1.0280 and 1.0281 pu running,
     * 0.723 blocked for good; its power -5e-4 and -1.2e-3 pu.
     * Since the restart reads its DC voltage raw (upstream's aba09df0, run 2026-12-14): restarted at 0.5735 s, 1.1 ms earlier, its
     * typed control's measurement lag - 20 ms after {@code VSC3_RVU}, the restart's own reading, rose.
     */
    @Test
    @Tag("emtp")
    void aStationRestartsItselfTwiceThenStaysBlocked() {
        double runEnd = 2.5;
        Network network = ExampleNetworks.readVscBench("vsc-three-terminal-dc-breaker-mmc", EmtExtensionsXmlReader::readNetwork);
        network.getVoltageSourceConverters().forEach(c -> c.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.0, 0.0)));
        VoltageSourceConverter vsc3 = network.getVoltageSourceConverter("VSC3");
        vsc3.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.0, 0.0, new AutomaticRestart(0.5, 0.02, 0.1, 2)));
        vsc3.addExtension(VscControlModel.class, GridFollowingControl.of(vsc3).withFaultRideThrough(new FaultRideThrough(0.9, 2.0, 2.0)));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        List<EmtEvent> events = EmtEventsXml.read(ExampleNetworks.resource("/events/dc-faults-dc3p-solid-0.3-1.2-1.9-breaker-dcb-0.302-t3-open-0.36-close-0.55.xml"));
        EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(network, Path.of("target", "emtp", "station-restart"), new EmtpSimulationSettings(20.0e-6, runEnd,
                FREQUENCY), events), EmtpSettings.defaults()).output();
        String run = "control:VSC3_RUN";
        double firstTrip = output.firstTimeBelow(run, 0.5, 0.1);
        double firstRestart = output.firstTimeAbove(run, 0.5, firstTrip);
        double secondTrip = output.firstTimeBelow(run, 0.5, firstRestart);
        double secondRestart = output.firstTimeAbove(run, 0.5, secondTrip);
        double thirdTrip = output.firstTimeBelow(run, 0.5, secondRestart);
        double voltageUp = output.firstTimeAbove("control:VSC3_VDC", 0.5, 0.5);
        // The restart's own reading, the DC voltage raw (upstream's aba09df0): above the threshold a measurement lag before VSC3_VDC.
        double rawUp = output.firstTimeAbove("control:VSC3_RVU", 0.5, 0.5);
        System.out.printf(Locale.ROOT, "VSC3 blocked %.4f s, voltage up %.4f s, restarted %.4f s, blocked %.4f s, restarted %.4f s, blocked %.4f s; DC voltage %.3f"
                + " blocked for good, %.4f and %.4f running, power %.4f and %.4f; DC current's crest %.2f pu%n", firstTrip, voltageUp, firstRestart, secondTrip,
                secondRestart, thirdTrip, output.mean("control:VSC3_VDC", 2.0, runEnd), output.mean("control:VSC3_VDC", 1.0, 1.2), output.mean("control:VSC3_VDC", 1.7, 1.9),
                output.mean("control:VSC3_P", 1.0, 1.2), output.mean("control:VSC3_P", 1.7, 1.9), output.peakAbsolute("control:VSC3_IDC", firstRestart, firstRestart + 0.05));
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(firstTrip).as("VSC3 blocked by its protection at, s: the first fault").isBetween(0.3, 0.301);
        softly.assertThat(voltageUp).as("VSC3's DC voltage above the threshold at, s: T3 reclosed").isBetween(0.55, 0.56);
        softly.assertThat(firstRestart - rawUp).as("VSC3's first restart after its DC voltage rose, s: the hold time").isCloseTo(0.02, within(2.0e-4));
        softly.assertThat(secondTrip).as("VSC3 blocked again at, s: the second fault").isBetween(1.2, 1.201);
        softly.assertThat(output.mean("control:VSC3_VDC", 1.26, 1.3)).as("VSC3's DC voltage before its second restart, pu").isBetween(0.7, 0.8);
        softly.assertThat(secondRestart - secondTrip).as("VSC3's second restart after its trip, s: the minimum blocked time").isCloseTo(0.1, within(2.0e-4));
        softly.assertThat(thirdTrip).as("VSC3 blocked again at, s: the third fault").isBetween(1.9, 1.901);
        softly.assertThat(output.firstTimeAbove(run, 0.5, thirdTrip)).as("VSC3 restarted after its third trip: never").isNaN();
        softly.assertThat(output.mean("control:VSC3_VDC", 2.0, runEnd)).as("VSC3's DC voltage blocked for good, pu: its diodes'").isBetween(0.6, 0.8);
        for (double[] running : new double[][] {{1.0, 1.2}, {1.7, 1.9}}) {
            softly.assertThat(output.mean("control:VSC3_VDC", running[0], running[1])).as("VSC3's DC voltage restarted, pu").isCloseTo(1.028, within(0.005));
            softly.assertThat(output.mean("control:VSC3_P", running[0], running[1])).as("VSC3's power restarted, pu").isCloseTo(0.0, within(0.01));
        }
        softly.assertThat(output.peakAbsolute("control:VSC3_IDC", firstRestart, firstRestart + 0.05)).as("VSC3's DC current's crest at its first restart, pu")
                .isBetween(3.0, 4.5);
        for (String id : List.of("VSC1", "VSC2")) {
            softly.assertThat(output.firstTimeBelow("control:" + id + "_RUN", 0.5, 0.1)).as("%s blocked, s: never, DCB open", id).isNaN();
        }
        softly.assertAll();
    }

    /**
     * Upstream's {@code AtpSolverIntegrationTest#aDeblockedGridFormingStationRestartsInStepWithItsBus}, on example 3 behind its converter
     * transformers ({@code vsc-monopole-infinite-buses-3-transformers}), its valve side isolated from the infinite buses' earth ({@code
     * VscCommonModePath}): its grid-forming VSC2 blocked at 0.3 s and deblocked at 0.5 s ({@code converter-blocking-vsc2-0.3-deblock-0.5}),
     * its AC side kept - held to ATP's checks but those the earth path made: blocked, its virtual machine pre-synchronised by its
     * steady-state current limit's PLL, {@code delta_IT} from over 0.14 rad to 0 within 1e-4, its speed on the bus's within 1e-3; restarted
     * in step, its reactive power under 0.5 pu from then on, its swing's crest 0.85 to 0.95 pu; back on the load flow's within 3e-3 pu at
     * 2.3-2.5 s, VSC1 too, its DC voltage within 1e-3. ATP's bus at 0.78 to 0.84 pu blocked, its diodes clamping, and its first 20 ms' power
     * -0.25 to 0 pu were the earthed bench's: its EMFs on their DC midpoint, half the DC voltage above earth, the diodes conducted into the
     * infinite bus's earthed star. Isolated, the blocked bridge's diodes stay off, its bus the infinite bus's above 0.95 pu, its first 20
     * ms' power within 0.25 pu either way. Kept in {@code target/emtp/gfm-deblock}.
     *
     * <p>Run 2026-12-04: blocked, its speed 0.99988, its bus 0.990 pu; its power 0.116 pu over the first 20 ms, its swing's crest 0.9254 pu,
     * its reactive power within 0.231 pu; back within 2.5e-3 pu at 2.3-2.5 s, VSC1 2.4e-3, its DC voltage 6e-5. On the earthed bench
     * (2026-11-15): its bus 0.810 pu, its first 20 ms -0.150 pu, its crest 0.9096 (ATP 0.9097).
     */
    @Test
    @Tag("emtp")
    void aDeblockedGridFormingStationRestartsInStepWithItsBus() {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-infinite-buses-3-transformers", EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        EmtpOutput output = gridFormingDeblocked(network, "gfm-deblock");
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(output.mean("control:VSC2_GLDY", 0.2, 0.3)).as("VSC2's delta_IT before the block, rad").isGreaterThan(0.14);
        softly.assertThat(output.mean("control:VSC2_GLDY", 0.4, 0.5)).as("VSC2's delta_IT blocked, rad: drawn to 0").isCloseTo(0.0, within(1.0e-4));
        softly.assertThat(output.mean("control:VSC2_GW", 0.4, 0.5)).as("VSC2's speed blocked: the bus's").isCloseTo(1.0, within(1.0e-3));
        restartedInStep(softly, output, 0.5, 0.85, 0.95, 3.0e-3, 2.3);
        softly.assertAll();
    }

    /**
     * Upstream's {@code AtpSolverIntegrationTest#aGridFormingStationRestartsInStepWithItsBusOnItsResynchronizationPll}: the same with no
     * steady-state current limit, VSC2 resynchronised by its own {@code resynchronizationPll}, the limit's PLL's gains - held to ATP's
     * checks as {@link #aDeblockedGridFormingStationRestartsInStepWithItsBus}: its speed blocked drawn to the bus's within 2e-3 over the
     * last 50 ms (ATP's 1e-3: 0.99908 on the earthed bench, 0.99856 isolated); restarted in step, its reactive power under
     * 0.55 pu from then on, its swing's crest 0.84 to 0.90 pu; back on the load flow's within 2.5e-3 pu, VSC1 within 3e-3. Kept in {@code
     * target/emtp/gfm-resynchronization-pll}.
     *
     * <p>Run 2026-12-04: its speed 0.99856 over the last 50 ms blocked, its bus 0.990 pu; its power 0.139 pu over the first 20 ms, its
     * swing's crest 0.8892 pu, its reactive power within 0.246 pu; back within 1.7e-3 pu, VSC1 1.6e-3. On the earthed bench (2026-11-15):
     * its first 20 ms -0.132 pu, its crest 0.867 (ATP 0.867).
     */
    @Test
    @Tag("emtp")
    void aGridFormingStationRestartsInStepWithItsBusOnItsResynchronizationPll() {
        EmtpOutput output = gridFormingDeblocked(resynchronizedStation(false), "gfm-resynchronization-pll");
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(output.mean("control:VSC2_GW", 0.45, 0.5)).as("VSC2's speed blocked: drawn to the bus's").isCloseTo(1.0, within(2.0e-3));
        restartedInStep(softly, output, 0.55, 0.84, 0.9, 2.5e-3, 2.3);
        softly.assertAll();
    }

    /**
     * Upstream's {@code AtpSolverIntegrationTest#aDroopGridFormingStationRestartsInStepWithItsBusOnItsResynchronizationPll}: the same on a
     * power-frequency droop ({@code ExampleNetworks#withThirdVscExampleDroop}) - held to ATP's checks as the virtual machine's: its speed
     * blocked drawn to the bus's within 2e-3 over the last 50 ms; restarted in step, its power within 0.25 pu over the first 20 ms, its
     * reactive power under 0.4 pu from then on, its crest 1.05 to 1.15 pu, the droop's answer; back on the load flow's within 1e-3 pu at
     * 2-2.5 s, VSC1 too, its DC voltage within 1e-3. Kept in {@code target/emtp/gfm-droop-resynchronization-pll}.
     *
     * <p>Run 2026-12-04: its speed 0.99856 over the last 50 ms blocked; its power 0.081 pu over the first 20 ms, its crest 1.0947 pu, its
     * reactive power within 0.130 pu; back within 2e-6 pu, VSC1 1.7e-4. On the earthed bench (2026-11-15): its first 20 ms -0.160 pu, its
     * crest 1.100 (ATP 1.10).
     */
    @Test
    @Tag("emtp")
    void aDroopGridFormingStationRestartsInStepWithItsBusOnItsResynchronizationPll() {
        EmtpOutput output = gridFormingDeblocked(resynchronizedStation(true), "gfm-droop-resynchronization-pll");
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(output.mean("control:VSC2_GW", 0.45, 0.5)).as("VSC2's speed blocked: drawn to the bus's").isCloseTo(1.0, within(2.0e-3));
        softly.assertThat(output.mean("control:VSC2_P", 0.5, 0.52)).as("VSC2's power over the deblocking's first 20 ms, pu: in step").isBetween(-0.25, 0.25);
        softly.assertThat(output.peakAbsolute("control:VSC2_Q", 0.52, 2.5)).as("VSC2's reactive power once restarted, pu").isLessThan(0.4);
        softly.assertThat(output.peakAbsolute("control:VSC2_P", 0.52, 2.5)).as("VSC2's power's crest once restarted, pu: the droop's answer").isBetween(1.05, 1.15);
        for (String signal : List.of("control:VSC2_P", "control:VSC1_P", "control:VSC1_VDC")) {
            softly.assertThat(output.mean(signal, 2.0, 2.5)).as("%s at the end: the load flow's", signal).isCloseTo(output.mean(signal, 0.2, 0.3), within(1.0e-3));
        }
        softly.assertAll();
    }

    /** Example 3 between infinite buses behind its converter transformers, its grid-forming VSC2 - on its virtual machine, or on a power-frequency droop if {@code droop} -
     * with no steady-state current limit, resynchronised by a {@code resynchronizationPll} of that limit's PLL's gains. */
    private static Network resynchronizedStation(boolean droop) {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-infinite-buses-3-transformers", EmtExtensionsXmlReader::readNetwork);
        if (droop) {
            ExampleNetworks.withThirdVscExampleDroop(network);
        }
        VoltageSourceConverter vsc2 = network.getVoltageSourceConverter("VSC2");
        GridFormingControl control = GridFormingControl.of(vsc2);
        SrfPll limitsPll = control.getSteadyStateCurrentLimit().orElseThrow().pll();
        vsc2.addExtension(VscControlModel.class, new GridFormingControl(control.getSynchronization(), control.getVoltageDroop(), control.getVirtualAdmittance(),
                control.getCurrentControl(), control.getCurrentLimit(), control.getMeasurement(), null, control.getTransientDamping().orElse(null),
                control.getDcVoltageDroop().orElse(null), limitsPll));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /** {@code network}'s VSC2 blocked at 0.3 s and deblocked at 0.5 s, run 2.5 s, kept in {@code target/emtp/<name>}. */
    private static EmtpOutput gridFormingDeblocked(Network network, String name) {
        List<EmtEvent> events = EmtEventsXml.read(ExampleNetworks.resource("/events/converter-blocking-vsc2-0.3-deblock-0.5.xml"));
        EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(network, Path.of("target", "emtp", name), new EmtpSimulationSettings(20.0e-6, 2.5, FREQUENCY),
                events), EmtpSettings.defaults()).output();
        System.out.printf(Locale.ROOT, "%s: speed %.5f blocked (last 50 ms), bus %.3f pu blocked; VSC2 P %.4f before, %.4f first 20 ms, crest %.4f, Q crest %.3f,"
                + " %.2e back; VSC1 %.2e back, its DC voltage %.2e%n", name, output.mean("control:VSC2_GW", 0.45, 0.5), output.mean("control:VSC2_VAC", 0.4, 0.5),
                output.mean("control:VSC2_P", 0.2, 0.3), output.mean("control:VSC2_P", 0.5, 0.52), output.peakAbsolute("control:VSC2_P", 0.52, 2.5),
                output.peakAbsolute("control:VSC2_Q", 0.52, 2.5), output.mean("control:VSC2_P", 2.3, 2.5) - output.mean("control:VSC2_P", 0.2, 0.3),
                output.mean("control:VSC1_P", 2.3, 2.5) - output.mean("control:VSC1_P", 0.2, 0.3),
                output.mean("control:VSC1_VDC", 2.3, 2.5) - output.mean("control:VSC1_VDC", 0.2, 0.3));
        return output;
    }

    /** ATP's checks of a grid-forming VSC2 restarted at 0.5 s in step with its bus, its valve side isolated: its diodes off blocked. */
    private static void restartedInStep(SoftAssertions softly, EmtpOutput output, double maxReactive, double crestLow, double crestHigh, double tolerance,
                                        double settled) {
        softly.assertThat(output.mean("control:VSC2_VAC", 0.4, 0.5)).as("VSC2's AC voltage blocked, pu: its diodes off").isGreaterThan(0.95);
        softly.assertThat(output.mean("control:VSC2_P", 0.5, 0.52)).as("VSC2's power over the deblocking's first 20 ms, pu: in step").isBetween(-0.25, 0.25);
        softly.assertThat(output.peakAbsolute("control:VSC2_Q", 0.52, 2.5)).as("VSC2's reactive power once restarted, pu: no inrush").isLessThan(maxReactive);
        softly.assertThat(output.peakAbsolute("control:VSC2_P", 0.52, 2.5)).as("VSC2's power's crest once restarted, pu").isBetween(crestLow, crestHigh);
        softly.assertThat(output.mean("control:VSC2_P", settled, 2.5)).as("VSC2's power at the end, pu: the load flow's")
                .isCloseTo(output.mean("control:VSC2_P", 0.2, 0.3), within(tolerance));
        softly.assertThat(output.mean("control:VSC1_P", settled, 2.5)).as("VSC1's power at the end, pu").isCloseTo(output.mean("control:VSC1_P", 0.2, 0.3),
                within(3.0e-3));
        softly.assertThat(output.mean("control:VSC1_VDC", settled, 2.5)).as("VSC1's DC voltage at the end, pu").isCloseTo(output.mean("control:VSC1_VDC", 0.2, 0.3),
                within(1.0e-3));
    }

    /** The solid fault on DC3P at 0.3 s, the transformers' station ends T1, T2, T3 opened at 0.36 s at their currents' zeros, run 1.2 s. */
    private static EmtpOutput stationsOpen(Network network, String name) {
        List<EmtEvent> events = new ArrayList<>(List.of(new DcFault("FDC", "DC3P", 0.0, 0.3, 10.0)));
        for (String transformer : List.of("T1", "T2", "T3")) {
            events.add(new BranchOperation(transformer, TwoSides.ONE, 0.36, BreakerAction.OPEN, FaultClearing.AT_CURRENT_ZERO));
        }
        return EmtpRunner.run(EmtpNetlists.write(network, Path.of("target", "emtp", name), new EmtpSimulationSettings(20.0e-6, 1.2, FREQUENCY), events),
                EmtpSettings.defaults()).output();
    }

    /** Every station blocked by its protection within 20 ms of the fault, before its breaker opens, nothing drawn from the AC side once it
     * has; VSC1's and VSC2's DC currents died out and their DC voltages at earth over the last 0.2 s. */
    private static void cutOffTheirAcSides(SoftAssertions softly, EmtpOutput output) {
        double fault = NumericalAids.switchingInstant(0.3, 20.0e-6);
        for (String id : List.of("VSC1", "VSC2", "VSC3")) {
            double blocked = output.firstTimeBelow("control:" + id + "_RUN", 0.5, 0.2);
            double p = output.peakAbsolute("control:" + id + "_P", 0.4, 1.2);
            double q = output.peakAbsolute("control:" + id + "_Q", 0.4, 1.2);
            System.out.printf(Locale.ROOT, "%s blocked %.2f ms after the fault; P %.1e, Q %.1e once cut off; DC current %.1e, voltage %.1e at the end%n", id,
                    (blocked - fault) * 1.0e3, p, q, output.peakAbsolute("control:" + id + "_IDC", 1.0, 1.2), output.peakAbsolute("control:" + id + "_VDC", 1.0, 1.2));
            softly.assertThat(blocked).as("%s blocked at, s: by its protection, before its breaker opens", id).isBetween(fault, fault + 0.02);
            softly.assertThat(p).as("%s power once its breaker has opened, pu", id).isLessThan(1.0e-4);
            softly.assertThat(q).as("%s reactive power once its breaker has opened, pu", id).isLessThan(1.0e-4);
        }
        for (String id : List.of("VSC1", "VSC2")) {
            softly.assertThat(output.peakAbsolute("control:" + id + "_IDC", 1.0, 1.2)).as("%s DC current at the end, pu: died out", id).isLessThan(0.01);
            softly.assertThat(output.peakAbsolute("control:" + id + "_VDC", 1.0, 1.2)).as("%s DC voltage at the end, pu: at earth", id).isLessThan(0.005);
        }
    }

    /** Example 4 through a solid fault on DC3P from 0.3 s to the end, run 1.4 s: its stations blocked in turn by their protections, as
     * upstream's ATP holds them - each within 20 ms of the fault, VSC3 within a millisecond, VSC2 a millisecond after it at least and a
     * millisecond before VSC1 -, ATP's instants {@code atp} printed: measured before upstream's {@code 1f71cc38}, whose droop stations'
     * proportional gain moved them (EMTP's within 0.5 ms of them until then, 1.3 ms off since); then upstream's checks every 0.2 s. */
    private static void blockedInTurnAndFedThroughTheBridges(Network network, String name, double[] atp, double shortCircuitTolerance) {
        double fault = 0.3;
        double runEnd = 1.4;
        EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(network, Path.of("target", "emtp", name),
                new EmtpSimulationSettings(20.0e-6, runEnd, FREQUENCY), List.of(new DcFault("FDC", "DC3P", 0.0, fault, 10.0))), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        String[] ids = {"VSC1", "VSC2", "VSC3"};
        double[] blocked = new double[3];
        for (int k = 0; k < 3; k++) {
            blocked[k] = output.firstTimeBelow("control:" + ids[k] + "_RUN", 0.5, 0.2) - NumericalAids.switchingInstant(fault, 20.0e-6);
            System.out.printf(Locale.ROOT, "%s blocked %.2f ms after the fault (ATP %.2f before 1f71cc38)%n", ids[k], blocked[k] * 1.0e3,
                    atp[k] * 1.0e3);
            softly.assertThat(blocked[k]).as("%s blocked after the fault, s: by its protection", ids[k]).isBetween(0.0, 0.02);
        }
        softly.assertThat(blocked[2]).as("VSC3 blocked after the fault, s: within a millisecond, on its pole").isLessThan(1.0e-3);
        softly.assertThat(blocked[1]).as("VSC2 blocked after the fault, s: after VSC3, before VSC1, the farther")
                .isBetween(blocked[2] + 1.0e-3, blocked[0] - 1.0e-3);
        double reactance = ((AveragedConverterModel) network.getVoltageSourceConverter("VSC3").getExtension(VoltageSourceConverterModel.class))
                .getPhaseReactorReactance();
        for (double start = 0.4; start < runEnd - 1.0e-9; start += 0.2) {
            double end = start + 0.2;
            double v3 = output.mean("control:VSC3_VAC", start, end);
            double shortCircuit = output.mean("control:VSC3_Q", start, end) / (v3 * v3);
            double vdc1 = output.mean("control:VSC1_VDC", start, end);
            double vdc2 = output.mean("control:VSC2_VDC", start, end);
            double vdc3 = output.mean("control:VSC3_VDC", start, end);
            double p1 = output.mean("control:VSC1_P", start, end);
            double p2 = output.mean("control:VSC2_P", start, end);
            System.out.printf(Locale.ROOT, "from %.1f s: VSC3 Q/V^2 %.3f (1/X %.3f), DC %.4f; VSC2 DC %.4f, VSC1 DC %.4f; P %.3f and %.3f%n", start, shortCircuit,
                    1.0 / reactance, vdc3, vdc2, vdc1, p1, p2);
            softly.assertThat(shortCircuit).as("VSC3 Q / V^2 from %.1f s", start).isCloseTo(1.0 / reactance, within(shortCircuitTolerance));
            softly.assertThat(vdc3).as("VSC3 DC voltage from %.1f s, pu", start).isCloseTo(0.0, within(0.005));
            softly.assertThat(vdc2).as("VSC2 DC voltage from %.1f s, pu", start).isBetween(0.03, 0.15);
            softly.assertThat(vdc1).as("VSC1 DC voltage from %.1f s, pu", start).isGreaterThan(vdc2 + 0.01);
            softly.assertThat(p1).as("VSC1 power from %.1f s, pu", start).isGreaterThan(0.4);
            softly.assertThat(p2).as("VSC2 power from %.1f s, pu", start).isGreaterThan(0.4);
        }
        softly.assertAll();
    }

    /** Example 4 on its droops, each station with a 100 mH DC reactor and protected against its arms' overcurrent at 2 pu, no delay:
     * upstream's {@code dc-fault-protected} bench. */
    static Network protectedWithDcReactors() {
        Network network = ExampleNetworks.readVscBench("vsc-three-terminal-all-droop", EmtExtensionsXmlReader::readNetwork);
        for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            AveragedVscModel model = (AveragedVscModel) converter.getExtension(VoltageSourceConverterModel.class);
            converter.addExtension(VoltageSourceConverterModel.class, new AveragedVscModel(model.getRatedApparentPower(), model.getPhaseReactorResistance(),
                    model.getPhaseReactorReactance(), model.getDcCapacitorEnergyConstant(), 0.1, model.getBridgeInductance()));
            converter.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.0, 0.0));
        }
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    static Network bench() {
        return bench("vsc-monopole-infinite-buses-2");
    }

    /** Upstream's VSC bench {@code name}, preprocessed. */
    static Network bench(String name) {
        Network network = ExampleNetworks.readVscBench(name, EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }
}
