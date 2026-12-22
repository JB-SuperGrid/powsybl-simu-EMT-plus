/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.AcDcConverter;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VoltageSourceConverter;
import com.powsybl.simuemt.extensions.event.BreakerAction;
import com.powsybl.simuemt.extensions.event.DcFault;
import com.powsybl.simuemt.extensions.event.DcSwitchOperation;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.hvdc.AveragedConverterModel;
import com.powsybl.simuemt.extensions.hvdc.AveragedVscInitialState;
import com.powsybl.simuemt.extensions.hvdc.DcVoltageDroopLaw;
import com.powsybl.simuemt.extensions.hvdc.VoltageSourceConverterModel;
import com.powsybl.simuemt.extensions.hvdc.VscProtectionModel;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadOutput;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.pscad.PscadSwitching;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import com.supergrid.simuemt.pscadpro.PscadProRuns;
import com.supergrid.simuemt.pscadpro.PscadProSettings;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleUnaryOperator;

import static org.assertj.core.api.Assertions.within;

/**
 * Upstream's {@code InterOperaScenarioTest} DC fault ({@code c81d81ac}, {@code df6bfb64}, ATP, Xyce and Kestrel only - {@code
 * interopera-3t-dc-fault} is past PSCAD Free's 15 nodes) in PSCAD Professional: the specifications' UC03-01, a solid fault on cable #2's
 * positive pole at its beginning, middle or end, its fault separation devices K51P and K13P tripped open-loop at 2.5 and 8 ms; the
 * converters' arm protections block them and restart them once their DC voltage is back, the offshore islands resynchronised - their
 * parks' PLL frequency bounded since {@code df6bfb64}. Run 2.5 s past the fault's 0.3 s, PSCAD from rest, its instants 2.2 s later.
 *
 * <p>Upstream's checks on PSCAD's run: every protected converter running from 0.4 s, CNEP's and CNEN's power back within 0.02 pu of
 * theirs before the fault, the faulted section within 1 kV of 0 from 0.4 s - PSCAD records no voltage of the faulted node itself, held
 * to the ground, nor of D2MP, cable #2's midpoint -, CNWP's DC voltage at its droop's floor, 0.9 pu within 1e-3, every droop on its law at the end within 1e-4 pu. And
 * against EMTP's run, as upstream holds its backends against ATP's, every 20 ms before the fault and from 1.5 s on: the converters' powers
 * within 0.015 pu, the poles' DC nodes within 2.5e-3 pu of 500 kV.
 *
 * <p>Tagged {@code emtp} and {@code pscad}: run with {@code mvn test -Ppscad,emtp}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("emtp")
@Tag("pscad")
class EmtpInterOperaDcFaultAgainstPscadTest {

    private static final String BENCH = "interopera-3t-dc-fault";
    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    private static final double WINDOW_SECONDS = 0.02;
    /** PSCAD's run from rest: upstream's instants this much later. */
    private static final double SHIFT_SECONDS = 2.2;
    private static final double EVENT = 0.3;
    private static final double RUN_END = 2.5;
    private static final double RESTARTED = 0.4;
    /** From when upstream holds its backends against each other again, the converters restarted and the islands back. */
    private static final double SETTLED = 1.5;
    private static final double DC_BASE_VOLTS = 500.0e3;
    private static final List<String> DC_NODES = List.of("DNWP", "DNWN", "DSWP", "DSWN", "DNEP", "DNEN", "DCP", "DCN", "D13P", "D2MP", "D51P");
    private static final List<String> FAULTED_SECTION = List.of("D13P", "D2MP", "D51P");
    private static final double LAW_TOLERANCE = 1.0e-4;
    private static final double POWER_GAP_TOLERANCE = 0.015;
    private static final double NODE_GAP_TOLERANCE = 2.5e-3;

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"d13p", "d2mp", "d51p"})
    void cableTwosFaultSeparationDevicesIsolateAPoleToGroundFaultInPscadProfessionalAsInEmtp(String location) {
        String faulted = location.toUpperCase(Locale.ROOT);
        Network network = bench();
        String name = "interopera-dc-fault-" + location;
        PscadOutput pscad = PscadProRuns.run(network, Path.of("target", "pscad", name),
                new PscadSimulationSettings(TIME_STEP, SHIFT_SECONDS + RUN_END, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.INTERPOLATED),
                events(faulted, SHIFT_SECONDS), PscadProSettings.defaults()).output();
        EmtpOutput emtp = EmtpRunner.run(EmtpNetlists.write(bench(), Path.of("target", "emtp", name),
                new EmtpSimulationSettings(TIME_STEP, RUN_END, FREQUENCY), events(faulted, 0.0)), EmtpSettings.defaults()).output();

        SoftAssertions softly = new SoftAssertions();
        for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            String id = converter.getId();
            double before = pscad.mean(id + "_P", at(0.2), at(EVENT));
            double after = pscad.mean(id + "_P", at(RUN_END - 0.1), at(RUN_END));
            System.out.printf(Locale.ROOT, "IO3T PSCAD DCF %s %s: P %.4f pu before, %.4f at the end%n", location, id, before, after);
            if (converter.getExtension(VscProtectionModel.class) != null) {
                // Every protected converter running again once its DC voltage is back - its protection's restarts not exhausted.
                double blocked = (1.0 - pscad.mean(id + "_RUN", at(EVENT), at(RUN_END))) * (RUN_END - EVENT) * 1.0e3;
                System.out.printf(Locale.ROOT, "IO3T PSCAD DCF %s %s: blocked %.2f ms%n", location, id, blocked);
                softly.assertThat(pscad.mean(id + "_RUN", at(RESTARTED), at(RUN_END))).as("%s running from %.2f s", id, RESTARTED)
                        .isCloseTo(1.0, within(1.0e-6));
                if (id.startsWith("CNE")) {
                    // The offshore grid-forming converters resynchronised on their islands, their parks' power through them again.
                    softly.assertThat(after).as("%s's power at the end, back to before, pu", id).isCloseTo(before, within(0.02));
                }
            }
            if (converter.getControlMode() == AcDcConverter.ControlMode.DC_DROOP) {
                AveragedConverterModel model = (AveragedConverterModel) converter.getExtension(VoltageSourceConverterModel.class);
                double vdc = pscad.mean(id + "_VDC", at(RUN_END - 0.1), at(RUN_END));
                double expected = converter.getTerminal1().getP() / model.getRatedApparentPower()
                        - DcVoltageDroopLaw.of(converter, AveragedVscInitialState.of(converter, model)).orElseThrow().powerReduction(vdc);
                System.out.printf(Locale.ROOT, "IO3T PSCAD DCF %s %s law: P %.5f pu, expected %.5f at %.5f pu%n", location, id, after, expected, vdc);
                softly.assertThat(after).as("%s's power at the end, on its droop's law, pu", id).isCloseTo(expected, within(LAW_TOLERANCE));
            }
        }
        // The faulted section isolated by its two fault separation devices, discharged through the fault.
        for (String node : FAULTED_SECTION) {
            if (pscad.curves().containsKey("V_" + node)) {
                double kv = pscad.mean("V_" + node, at(RESTARTED), at(RUN_END)) / 1.0e3;
                System.out.printf(Locale.ROOT, "IO3T PSCAD DCF %s %s from %.2f s: %.3f kV%n", location, node, RESTARTED, kv);
                softly.assertThat(kv).as("%s from %.2f s, kV", node, RESTARTED).isCloseTo(0.0, within(1.0));
            }
        }
        // CNWP, cable #2 its pole's only link to the hub, left at its droop's floor with nothing to draw.
        double cnwp = pscad.mean("CNWP_VDC", at(RUN_END - 0.1), at(RUN_END));
        System.out.printf(Locale.ROOT, "IO3T PSCAD DCF %s CNWP %.5f pu at the end%n", location, cnwp);
        softly.assertThat(cnwp).as("CNWP's DC voltage at the end, pu").isCloseTo(0.9, within(1.0e-3));

        // Against EMTP, 20 ms windows before the fault and from SETTLED on; each quantity's largest gap, the transient's printed.
        for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            String id = converter.getId();
            compare(softly, location, id, start -> pscad.mean(id + "_P", at(start), at(start + WINDOW_SECONDS)),
                    start -> emtp.mean("control:" + id + "_P", start, start + WINDOW_SECONDS), 1.0, POWER_GAP_TOLERANCE);
        }
        for (String node : DC_NODES) {
            if (node.equals(faulted) || !pscad.curves().containsKey("V_" + node)) {
                continue;
            }
            compare(softly, location, node, start -> pscad.mean("V_" + node, at(start), at(start + WINDOW_SECONDS)),
                    start -> emtp.mean(EmtpVoltageSourceConverters.dcVoltageScope(node), start, start + WINDOW_SECONDS), DC_BASE_VOLTS,
                    NODE_GAP_TOLERANCE);
        }
        softly.assertAll();
    }

    /** {@code quantity}'s largest gap between PSCAD's and EMTP's 20 ms means over {@code base}, before the fault and from {@link #SETTLED}
     * on - held to {@code tolerance} -, and through the transient between - printed. */
    private static void compare(SoftAssertions softly, String location, String quantity, DoubleUnaryOperator pscad,
                                DoubleUnaryOperator emtp, double base, double tolerance) {
        double settled = 0.0;
        double settledAt = 0.0;
        double moving = 0.0;
        double movingAt = 0.0;
        for (double start = 0.0; start < RUN_END - 1.0e-9; start += WINDOW_SECONDS) {
            double gap = Math.abs(pscad.applyAsDouble(start) - emtp.applyAsDouble(start)) / base;
            if (start + WINDOW_SECONDS <= EVENT + 1.0e-9 || start >= SETTLED - 1.0e-9) {
                if (gap > settled) {
                    settled = gap;
                    settledAt = start;
                }
            } else if (gap > moving) {
                moving = gap;
                movingAt = start;
            }
        }
        System.out.printf(Locale.ROOT, "IO3T PSCAD DCF %s %s against EMTP: %.2e at %.2f s, through the transient %.2e at %.2f s%n", location,
                quantity, settled, settledAt, moving, movingAt);
        softly.assertThat(settled).as("%s, pu, from %.2f s, PSCAD against EMTP, %s", quantity, settledAt, location).isLessThan(tolerance);
    }

    /** PSCAD's instant for upstream's {@code seconds}. */
    private static double at(double seconds) {
        return SHIFT_SECONDS + seconds;
    }

    /** The fault at {@code node} from 0.3 s, K51P and K13P open 2.5 and 8 ms on, all {@code shift} later. */
    private static List<EmtEvent> events(String node, double shift) {
        return List.of(new DcFault("FDC", node, 0.0, shift + EVENT, shift + 10.0),
                new DcSwitchOperation("K51P", shift + 0.3025, BreakerAction.OPEN),
                new DcSwitchOperation("K13P", shift + 0.308, BreakerAction.OPEN));
    }

    private static Network bench() {
        Network network = EmtExtensionsXmlReader.readNetwork(ExampleNetworks.resource("/" + BENCH + ".xiidm"),
                ExampleNetworks.resource("/" + BENCH + "-extensions.xml"));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }
}
