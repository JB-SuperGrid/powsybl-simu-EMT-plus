/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModelStore;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.PowerReferenceStep;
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
 * A generator's whole inverter as a black box in EMTP ({@link EmtpBlackBoxes#machine}): upstream's wind bench
 * ({@code ExampleNetworks#createWindTurbineNetworkWithBlackBoxInverter}), the reference WT4B inverter's win32 DLL through upstream's
 * pre-initialisation wrapper, its EMFs behind its coupling, against the typed WT4B as this backend writes it ({@link EmtpWindTurbines}) -
 * as upstream's {@code PscadBlackBoxInverterTest} holds PSCAD's.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
class EmtpBlackBoxInverterTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    private static final EmtpSimulationSettings SETTINGS = new EmtpSimulationSettings(TIME_STEP, 1.0, FREQUENCY);

    /** WT1's device calls the pre-initialisation wrapper's copy around the reference inverter's DLL, both beside the netlist; its EMFs
     * behind the coupling and its damping, their star point isolated - held to earth by its reference resistance only -, the typed WT4B's
     * controls gone. */
    @Test
    void writesTheInverterThroughItsPreInitialisationWrapper(@TempDir Path tempDir) throws IOException {
        Path netlist = EmtpNetlists.write(bench(), tempDir, SETTINGS, List.of(ExampleNetworks.WIND_TURBINE_DIP));
        List<String> lines = Files.readAllLines(netlist, StandardCharsets.ISO_8859_1);
        assertThat(lines).contains("_RLC;WT1_LDa;2;2;WT1_Ja,B3a,", "_RLC;WT1_NREF;1;1;WT1_N,")
                .anyMatch(line -> line.startsWith("_cV;WT1_CVa;6;6;WT1_Ma,WT1_N,"))
                .noneMatch(line -> line.contains("WT1_PLL") || line.contains("WT1_TH"));
        assertThat(String.join("\n", lines)).contains("simuemt_preinit_WT1");
        assertThat(BlackBoxModelStore.sha256(Files.readAllBytes(tempDir.resolve("wt4b_inverter_win32.dll"))))
                .isEqualTo(ExampleNetworks.WT4B_INVERTER_WIN32_DLL_SHA256);
        assertThat(tempDir.resolve("simuemt_preinit_WT1.txt")).content().contains("vendor wt4b_inverter_win32.dll");
    }

    /**
     * The black box and the typed WT4B ({@code ExampleNetworks#createWindTurbineNetwork}) through the bench's dip ({@code
     * WIND_TURBINE_DIP}, 20 ohm at B2 from 0.2 to 0.35 s), run 1 s in EMTP, kept in {@code target/emtp/black-box-inverter} and {@code
     * -typed}: the buses' voltages on 20 ms windows, as upstream holds PSCAD's two projects - within 3e-3 in the fault's period and its
     * clearing's two, 1e-3 in the period after each, 1.5e-4 elsewhere.
     *
     * <p>Run 2026-12-23: 2.8e-5 in the first period, 1e-7 before the fault; 2.2e-3 in its period, 4.8e-4 in the next, 9.5e-5 from the third;
     * 6.1e-4 in the period the fault clears in, 2.0e-3 in the next, 1.3e-4 in the third, 5.6e-5 at 0.5 s, 2e-7 at the end - where upstream's
     * PSCAD Free projects are within 2e-3, 5e-3 and 2.5e-4: the same inverter twice, but for the DLL's reading the bus a step late.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxInverterRunsAsTheTypedWt4b() {
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(bench(), Path.of("target", "emtp", "black-box-inverter"), SETTINGS,
                List.of(ExampleNetworks.WIND_TURBINE_DIP)), EmtpSettings.defaults()).output();
        EmtpOutput typed = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createWindTurbineNetwork()),
                Path.of("target", "emtp", "black-box-inverter-typed"), SETTINGS, List.of(ExampleNetworks.WIND_TURBINE_DIP)), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double start : new double[] {0.0, 0.1, 0.18, 0.2, 0.22, 0.26, 0.3, 0.32, 0.34, 0.36, 0.38, 0.4, 0.5, 0.8, 0.96}) {
            for (String bus : List.of("B3", "B2", "B1")) {
                String scope = EmtpNetlistWriter.voltageScope(bus, 'A');
                double expected = typed.fundamentalPhasor(scope, FREQUENCY, start, start + 0.02).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, start, start + 0.02).magnitude();
                System.out.printf(Locale.ROOT, "|%s| %.2f s: typed %.6f, black box %+.2e%n", bus, start, expected, actual / expected - 1.0);
                softly.assertThat(actual).as("|%s| at %s s", bus, start).isCloseTo(expected, within(tolerance(start) * expected));
            }
        }
        softly.assertAll();
    }

    /** Upstream's PV park events ({@code PscadBlackBoxPvParkTest}) 2.2 s earlier, EMTP starting on the load flow: Plant_pref stepped by
     * -0.1 pu at 0.2 s, then the bench's dip from 0.8 s. */
    private static final List<EmtEvent> PV_EVENTS = List.of(new PowerReferenceStep("PV1", 0.2, -0.1),
            new BusFault("F", "B2", "ABC", true, 20.0, 0.8, 0.95, ExampleNetworks.WIND_TURBINE_DIP.clearing()));
    private static final EmtpSimulationSettings PV_SETTINGS = new EmtpSimulationSettings(TIME_STEP, 1.8, FREQUENCY);

    /** PV1's device calls the wrapper's copy around the reference park's DLL: B2's voltages read on probes of their own, the inverter's
     * current as the plant's, Plant_pref's step on the time step. */
    @Test
    void writesThePvParkThroughItsPreInitialisationWrapper(@TempDir Path tempDir) throws IOException {
        Path netlist = EmtpNetlists.write(pvBench(), tempDir, PV_SETTINGS, PV_EVENTS);
        List<String> lines = Files.readAllLines(netlist, StandardCharsets.ISO_8859_1);
        assertThat(lines).anyMatch(line -> line.startsWith("_cI;PV1_PPRa;6;6;B2a,"))
                .anyMatch(line -> line.startsWith("_c_fu;PV1dPref;"))
                .noneMatch(line -> line.contains("PV1_REPC") || line.contains("PV1_TH"));
        assertThat(BlackBoxModelStore.sha256(Files.readAllBytes(tempDir.resolve("pv_park_win32.dll")))).isEqualTo(ExampleNetworks.PV_PARK_WIN32_DLL_SHA256);
        assertThat(tempDir.resolve("simuemt_preinit_PV1.txt")).content().contains("vendor pv_park_win32.dll", "plant-voltage ");
    }

    /**
     * The black-box park and the typed one ({@code ExampleNetworks#createWindAndPvNetworkWithGroupTransformer}) through Plant_pref's step
     * and the dip, run 1.8 s in EMTP, kept in {@code target/emtp/black-box-pv-park} and {@code -typed}: the buses' voltages on 20 ms
     * windows, as upstream holds PSCAD's two projects - within 3e-3 in the fault's period and its clearing's two, 1e-3 in the period after
     * each, 5e-4 elsewhere, upstream's.
     *
     * <p>Run 2026-12-23: 1.6e-5 in the first period, 2.6e-5 through Plant_pref's step, 5.4e-5 before the fault; 1.2e-3 in its period,
     * 3.9e-4 in the next, 4e-5 through the dip; 3.3e-4 in the period the fault clears in, 1.1e-3 in the next, 1.9e-4 in the third,
     * 2.3e-4 at worst after - where upstream's PSCAD Free projects are within 7.4e-4, 1.3e-4, 1.8e-3, 3.2e-3 and 1.7e-4.
     */
    @Test
    @Tag("emtp")
    void theReferenceBlackBoxPvParkRunsAsTheTypedPark() {
        EmtpOutput blackBox = EmtpRunner.run(EmtpNetlists.write(pvBench(), Path.of("target", "emtp", "black-box-pv-park"), PV_SETTINGS, PV_EVENTS),
                EmtpSettings.defaults()).output();
        EmtpOutput typed = EmtpRunner.run(EmtpNetlists.write(ExampleNetworks.withLoadFlow(ExampleNetworks.createWindAndPvNetworkWithGroupTransformer()),
                Path.of("target", "emtp", "black-box-pv-park-typed"), PV_SETTINGS, PV_EVENTS), EmtpSettings.defaults()).output();
        SoftAssertions softly = new SoftAssertions();
        for (double start : new double[] {0.0, 0.1, 0.18, 0.2, 0.22, 0.3, 0.5, 0.78, 0.8, 0.82, 0.88, 0.92, 0.94, 0.96, 0.98, 1.0, 1.1, 1.3, 1.76}) {
            for (String bus : List.of("PVB1", "B2", "B1", "B3")) {
                String scope = EmtpNetlistWriter.voltageScope(bus, 'A');
                double expected = typed.fundamentalPhasor(scope, FREQUENCY, start, start + 0.02).magnitude();
                double actual = blackBox.fundamentalPhasor(scope, FREQUENCY, start, start + 0.02).magnitude();
                System.out.printf(Locale.ROOT, "PV |%s| %.2f s: typed %.6f, black box %+.2e%n", bus, start, expected, actual / expected - 1.0);
                softly.assertThat(actual).as("|%s| at %s s", bus, start).isCloseTo(expected, within(pvTolerance(start) * expected));
            }
        }
        softly.assertAll();
    }

    /** The gap allowed in the 20 ms window from {@code start}: the fault's period and the clearing's two, the period after each, the
     * rest. */
    private static double tolerance(double start) {
        if (near(start, 0.2) || near(start, 0.34) || near(start, 0.36)) {
            return 3.0e-3;
        }
        return near(start, 0.22) || near(start, 0.38) ? 1.0e-3 : 1.5e-4;
    }

    /** The same for the PV park's run, its fault from 0.8 to 0.95 s. */
    private static double pvTolerance(double start) {
        if (near(start, 0.8) || near(start, 0.94) || near(start, 0.96)) {
            return 3.0e-3;
        }
        return near(start, 0.82) || near(start, 0.98) ? 1.0e-3 : 5.0e-4;
    }

    private static boolean near(double a, double b) {
        return Math.abs(a - b) < 1.0e-9;
    }

    /** Upstream's PV park bench, its group transformer in, the load flow run. */
    private static Network pvBench() {
        return ExampleNetworks.withLoadFlow(ExampleNetworks.createWindAndPvNetworkWithBlackBoxPvPark());
    }

    /** Upstream's bench, the load flow run. */
    private static Network bench() {
        return ExampleNetworks.withLoadFlow(ExampleNetworks.createWindTurbineNetworkWithBlackBoxInverter());
    }
}
