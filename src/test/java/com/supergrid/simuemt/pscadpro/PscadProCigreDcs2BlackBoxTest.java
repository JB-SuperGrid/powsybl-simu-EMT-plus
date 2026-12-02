/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.pscadpro;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.pscad.PscadOutput;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Upstream's {@code CigreDcs2BlackBoxTest} ({@code 0ebcdf0b}, {@code 1f71cc38}, ATP, Xyce and Kestrel only - CIGRE DCS2 is past PSCAD
 * Free's 15 nodes) in PSCAD Professional: CIGRE B4 DCS2's offshore stations CME1 and CMF1 under their grid-forming control as reference
 * black boxes - {@code gfm_vsc.dll}, their controls ({@code full}), and {@code gfm_converter.dll}, their electrical part with them ({@code
 * converter}) -, or every station a black box ({@code all}), the onshore CMB2 and CMB3 on their DC droops as {@code gfl_vsc.dll}, their
 * power steps through its power reference input (upstream's {@code 0b32f768}) - against the same stations typed, through the scenarios
 * of {@link PscadProCases} that block no black box - upstream's PSCAD writer refuses a black-box converter's blocking: the onshore
 * stations' power steps and the onshore AC fault, from rest, released at 2 s.
 *
 * <p>Held as upstream holds its three solvers, every 20 ms from 2.1 s to the end: each station's P and Q - the black box's, recorded
 * unfiltered, passed through the typed control's 1 ms measurement lag - within 1e-3 pu offshore, 1.2e-3 onshore; the onshore stations'
 * DC voltages - PSCAD records no DC node's - within 5e-4 pu, a black box's through the same lag. The offshore stations' own DC voltage is
 * not compared: the typed control and the black box do not read it at the same point.
 *
 * <p>The onshore stations as black boxes ({@code all}), their P and Q printed, not held: their typed control records its DDSRF's
 * positive sequence through its lag, the black box its whole power, and PSCAD records no terminal power to hold both to, as upstream's
 * test and {@code EmtpCigreDcs2BlackBoxTest} do - through the AC fault's clearing, CMB3's 7.7e-2 pu apart, 4.1e-3 at the power steps,
 * upstream's 0.07 alike. Both alike in PSCAD and EMTP, measured 2026-12-02 on the AC fault: PSCAD's black boxes on EMTP's and PSCAD's typed
 * controls on EMTP's within 2e-3 pu every 20 ms, the gap between typed and black box the same in both solvers - unfiltered, the onshore
 * DC voltages stood 5.8e-3 apart, through the lag 1.3e-4.
 *
 * <p>Tagged {@code pscad}: run with {@code mvn test -Ppscad}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("pscad")
class PscadProCigreDcs2BlackBoxTest {

    private static final double WINDOW_SECONDS = 0.02;
    private static final double FIRST_WINDOW_SECONDS = 2.1;
    private static final List<String> CONVERTERS = List.of("CMB2", "CMB3", "CME1", "CMF1");
    /** The typed grid-forming control's measurement lag, through which it records its power. */
    private static final double MEASUREMENT_SECONDS = 0.001;
    private static final double VOLTAGE_TOLERANCE = 5.0e-4;
    private static final double OFFSHORE_TOLERANCE = 1.0e-3;
    private static final double ONSHORE_TOLERANCE = 1.2e-3;

    @Test
    void theOffshoreBlackBoxesShareThePowerStepsAsTheirTypedControls() {
        compare("cigre-dcs2-power-steps", 5.0);
    }

    @Test
    void theOffshoreBlackBoxesRideTheOnshoreAcFaultAsTheirTypedControls() {
        compare("cigre-dcs2-ac-fault-bab3", 4.0);
    }

    private static void compare(String name, double runEnd) {
        PscadProCases.Case scenario = PscadProCases.all().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
        PscadSimulationSettings settings = new PscadSimulationSettings(scenario.settings().timeStepSeconds(), runEnd,
                scenario.settings().nominalFrequencyHz(), scenario.settings().edition(), scenario.settings().switching());
        PscadOutput typed = run(bench(""), Path.of("target", name + "-typed"), settings, scenario.events());
        SoftAssertions softly = new SoftAssertions();
        for (String variant : List.of("full", "converter", "all")) {
            PscadOutput blackBox = run(bench(variant), Path.of("target", name + "-" + variant), settings, scenario.events());
            double worstOffshore = 0.0;
            double worstOnshore = 0.0;
            double worstVoltage = 0.0;
            for (double start = FIRST_WINDOW_SECONDS; start < runEnd - 1.0e-9; start += WINDOW_SECONDS) {
                double end = start + WINDOW_SECONDS;
                for (String converter : CONVERTERS) {
                    boolean offshore = "CME1".equals(converter) || "CMF1".equals(converter);
                    // An onshore black box's quantities - every station's but its own DC voltage a black box's in "all" - through the typed
                    // control's lag too.
                    boolean onshoreBlackBox = !offshore && "all".equals(variant);
                    for (String quantity : List.of("P", "Q")) {
                        String column = converter + "_" + quantity;
                        double actual = offshore || onshoreBlackBox
                                ? blackBox.meanOfFirstOrderLag(column, MEASUREMENT_SECONDS, blackBox.mean(column, 0.0, WINDOW_SECONDS), start, end)
                                : blackBox.mean(column, start, end);
                        double gap = Math.abs(actual - typed.mean(column, start, end));
                        if (offshore) {
                            worstOffshore = Math.max(worstOffshore, gap);
                        } else {
                            worstOnshore = Math.max(worstOnshore, gap);
                        }
                        if (!onshoreBlackBox) {
                            softly.assertThat(gap).as("%s's %s from %.2f s, %s %s against typed", converter, quantity, start, name, variant)
                                    .isLessThan(offshore ? OFFSHORE_TOLERANCE : ONSHORE_TOLERANCE);
                        }
                    }
                    if (!offshore) {
                        String column = converter + "_VDC";
                        double actual = onshoreBlackBox
                                ? blackBox.meanOfFirstOrderLag(column, MEASUREMENT_SECONDS, blackBox.mean(column, 0.0, WINDOW_SECONDS), start, end)
                                : blackBox.mean(column, start, end);
                        double gap = Math.abs(actual - typed.mean(column, start, end));
                        worstVoltage = Math.max(worstVoltage, gap);
                        softly.assertThat(gap).as("%s's DC voltage from %.2f s, %s %s against typed, pu", converter, start, name, variant)
                                .isLessThan(VOLTAGE_TOLERANCE);
                    }
                }
            }
            System.out.printf(Locale.ROOT, "%s %s: offshore powers %.2e, onshore %.2e (held but in all), onshore DC voltages %.2e at worst%n", name, variant,
                    worstOffshore, worstOnshore, worstVoltage);
        }
        softly.assertAll();
    }

    private static PscadOutput run(Network network, Path directory, PscadSimulationSettings settings, List<? extends EmtEvent> events) {
        return PscadProSimulation.run(ExampleNetworks.withLoadFlow(network), directory, settings, events, PscadProSettings.defaults()).output();
    }

    /** CIGRE DCS2 from its flat files, CME1 and CMF1 typed ({@code ""}), as {@code gfm_vsc.dll} ({@code "full"}) or as {@code
     * gfm_converter.dll} ({@code "converter"}); or every station a black box ({@code "all"}): CMB2 and CMB3 as {@code gfl_vsc.dll}, CME1
     * and CMF1 as {@code gfm_vsc.dll}. */
    private static Network bench(String variant) {
        Network network = PscadProCases.bench("cigre-dcs2");
        if ("all".equals(variant)) {
            ExampleNetworks.withGridFollowingBlackBoxControl(network, "CMB2");
            ExampleNetworks.withGridFollowingBlackBoxControl(network, "CMB3");
        }
        for (String id : List.of("CME1", "CMF1")) {
            switch (variant) {
                case "full", "all" -> ExampleNetworks.withGridFormingBlackBoxControl(network, id);
                case "converter" -> ExampleNetworks.withGridFormingConverterBlackBox(network, id);
                default -> {
                }
            }
        }
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }
}
