/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VoltageSourceConverter;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.hvdc.AveragedVscModel;
import com.powsybl.simuemt.extensions.hvdc.OvercurrentProtection;
import com.powsybl.simuemt.extensions.hvdc.VoltageSourceConverterModel;
import com.powsybl.simuemt.extensions.hvdc.VscProtectionModel;
import com.powsybl.simuemt.preprocessing.EmtEventsXml;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Upstream's {@code CigreDcs2BlackBoxTest} ({@code 0ebcdf0b}, {@code 1f71cc38}, weekly there, in ATP, Xyce and Kestrel) in EMTP: CIGRE B4
 * DCS2's offshore stations CME1 and CMF1 under their grid-forming control as reference black boxes - {@code gfm_vsc_win32.dll}, their
 * controls ({@code full}), and {@code gfm_converter_win32.dll}, their electrical part with them ({@code converter}) -, or every station a
 * black box ({@code all}), the onshore CMB2 and CMB3 on their DC droops as {@code gfl_vsc_win32.dll} - against the same stations typed,
 * through upstream's scenarios but its power steps, which this backend does not write on a converter: CMF1 blocked by its order, the
 * onshore AC fault, and the DC fault the offshore stations' own protections block them on - the black box told it through its {@code
 * CONVERTER_BLOCKED} input ({@link EmtpBlackBoxes#converterControl}).
 *
 * <p>Held as upstream holds them, every 20 ms through the whole run: the offshore stations' P and Q - the black box's, recorded
 * unfiltered, passed through the typed control's 1 ms measurement lag - within 1e-3 pu; the onshore stations' the terminal's,
 * instantaneous in both ({@code control:<id>_PN}, {@code _QN}) - their typed control records its DDSRF's positive sequence, which a black
 * box's host cannot read -, within 1.5e-3; the DC nodes' voltages within 7e-4 pu of 400 kV. But the onshore stations as {@code
 * gfl_vsc_win32.dll} ({@code all}) within 5e-3, as upstream keeps Kestrel's within a tolerance of its own: in the 20 ms after the onshore
 * AC fault's clearing, CMB3's Q stood 4.6e-3 off its typed control, 1.5e-3 at most in the windows after and 9e-4 before - the typed
 * control's PLL angle written a step ahead of the network, the black box's, inside the binary, not. The DLL sampled every 20 us, no
 * smaller time step tells whether it is EMTP's step (run 2026-12-02).
 *
 * <p>Run 2026-12-02, the largest gaps: the offshore stations' powers 4.2e-4 (DC fault, {@code converter}); the onshore stations' 4.5e-4
 * but in the AC fault's {@code all}; the DC nodes' voltages 3e-4 ({@code all}, AC fault), 4e-5 otherwise.
 *
 * <p>Tagged {@code emtp}: run with {@code mvn test -Pemtp}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("emtp")
class EmtpCigreDcs2BlackBoxTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    private static final double WINDOW_SECONDS = 0.02;
    private static final List<String> CONVERTERS = List.of("CMB2", "CMB3", "CME1", "CMF1");
    private static final List<String> DC_NODES = List.of("BMB2", "BMB3", "BMB5", "BME1", "BMF1");
    private static final double DC_BASE_VOLTS = 400.0e3;
    /** The typed grid-forming control's measurement lag, through which it records its power. */
    private static final double MEASUREMENT_SECONDS = 0.001;
    private static final double NODE_TOLERANCE = 7.0e-4;
    private static final double OFFSHORE_TOLERANCE = 1.0e-3;
    private static final double ONSHORE_TOLERANCE = 1.5e-3;
    /** The onshore stations' as {@code gfl_vsc_win32.dll} ({@code all}). */
    private static final double BLACK_BOX_ONSHORE_TOLERANCE = 5.0e-3;

    @Test
    void theOffshoreBlackBoxesLoseTheWindParkAsTheirTypedControls() {
        compare("dcs2-trip", "converter-blocking-cmf1-wtf1-0.3", 3.0, false);
    }

    @Test
    void theOffshoreBlackBoxesClearTheDcFaultAsTheirTypedControls() {
        compare("dcs2-dc-fault", "dc-fault-bmf1-solid-0.3-cmb2-cmb3-wtf1-0.302-onshore-open-0.36", 1.2, true);
    }

    @Test
    void theOffshoreBlackBoxesRideTheOnshoreAcFaultAsTheirTypedControls() {
        compare("dcs2-ac-fault", "fault-bab3-abc-0.3-0.4", 3.0, false);
    }

    private static void compare(String name, String eventsFile, double runEnd, boolean protectedBench) {
        List<EmtEvent> events = EmtEventsXml.read(ExampleNetworks.resource("/events/" + eventsFile + ".xml"));
        EmtpSimulationSettings settings = new EmtpSimulationSettings(TIME_STEP, runEnd, FREQUENCY);
        EmtpOutput typed = run(bench("", protectedBench), name + "-typed", settings, events);
        SoftAssertions softly = new SoftAssertions();
        for (String variant : List.of("full", "converter", "all")) {
            EmtpOutput blackBox = run(bench(variant, protectedBench), name + "-" + variant, settings, events);
            double worstOffshore = 0.0;
            double worstOnshore = 0.0;
            double worstNode = 0.0;
            for (double start = 0.0; start < runEnd - 1.0e-9; start += WINDOW_SECONDS) {
                double end = start + WINDOW_SECONDS;
                for (String converter : CONVERTERS) {
                    boolean offshore = "CME1".equals(converter) || "CMF1".equals(converter);
                    for (String quantity : List.of("P", "Q")) {
                        // The onshore stations' powers the terminal's, instantaneous in both.
                        String column = "control:" + converter + "_" + (offshore ? quantity : quantity + "N");
                        double actual = offshore
                                ? blackBox.meanOfFirstOrderLag(column, MEASUREMENT_SECONDS, blackBox.mean(column, 0.0, WINDOW_SECONDS), start, end)
                                : blackBox.mean(column, start, end);
                        double gap = Math.abs(actual - typed.mean(column, start, end));
                        if (offshore) {
                            worstOffshore = Math.max(worstOffshore, gap);
                        } else {
                            worstOnshore = Math.max(worstOnshore, gap);
                        }
                        softly.assertThat(gap).as("%s's %s from %.2f s, %s %s against typed", converter, quantity, start, name, variant)
                                .isLessThan(offshore ? OFFSHORE_TOLERANCE : "all".equals(variant) ? BLACK_BOX_ONSHORE_TOLERANCE : ONSHORE_TOLERANCE);
                    }
                }
                for (String node : DC_NODES) {
                    String scope = EmtpVoltageSourceConverters.dcVoltageScope(node);
                    double gap = Math.abs(blackBox.mean(scope, start, end) - typed.mean(scope, start, end)) / DC_BASE_VOLTS;
                    worstNode = Math.max(worstNode, gap);
                    softly.assertThat(gap).as("%s from %.2f s, %s %s against typed, pu", node, start, name, variant).isLessThan(NODE_TOLERANCE);
                }
            }
            System.out.printf(Locale.ROOT, "%s %s: offshore powers %.2e, onshore %.2e, DC nodes %.2e at worst%n", name, variant, worstOffshore,
                    worstOnshore, worstNode);
        }
        softly.assertAll();
    }

    private static EmtpOutput run(Network network, String directory, EmtpSimulationSettings settings, List<EmtEvent> events) {
        return EmtpRunner.run(EmtpNetlistWriter.write(network, Path.of("target", "emtp", directory), settings, events), EmtpSettings.defaults()).output();
    }

    /**
     * CIGRE DCS2 from its flat files - protected, each station against its arms' overcurrent at 2 pu and CMF1 behind a 100 mH DC reactor,
     * as upstream's DC fault bench - with CME1 and CMF1 typed ({@code ""}), as {@code gfm_vsc_win32.dll} ({@code "full"}) or as {@code
     * gfm_converter_win32.dll} ({@code "converter"}); or every station a black box ({@code "all"}): CMB2 and CMB3 as {@code
     * gfl_vsc_win32.dll}, CME1 and CMF1 as {@code gfm_vsc_win32.dll}.
     */
    private static Network bench(String variant, boolean protectedBench) {
        Network network = EmtExtensionsXmlReader.readNetwork(ExampleNetworks.resource("/cigre-dcs2.xiidm"),
                ExampleNetworks.resource("/cigre-dcs2-extensions.xml"));
        if (protectedBench) {
            for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
                if ("CMF1".equals(converter.getId())) {
                    AveragedVscModel model = (AveragedVscModel) converter.getExtension(VoltageSourceConverterModel.class);
                    converter.addExtension(VoltageSourceConverterModel.class, new AveragedVscModel(model.getRatedApparentPower(),
                            model.getPhaseReactorResistance(), model.getPhaseReactorReactance(), model.getDcCapacitorEnergyConstant(), 0.1,
                            model.getBridgeInductance()));
                }
                converter.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.0, 0.0));
            }
        }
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
