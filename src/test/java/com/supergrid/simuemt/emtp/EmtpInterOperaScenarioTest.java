/**
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.AcDcConverter;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VoltageSourceConverter;
import com.powsybl.simuemt.extensions.event.ConverterBlocking;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.hvdc.AveragedConverterModel;
import com.powsybl.simuemt.extensions.hvdc.AveragedVscInitialState;
import com.powsybl.simuemt.extensions.hvdc.DcChopperModel;
import com.powsybl.simuemt.extensions.hvdc.DcVoltageDroopLaw;
import com.powsybl.simuemt.extensions.hvdc.VoltageSourceConverterModel;
import com.powsybl.simuemt.extensions.hvdc.VscProtectionModel;
import com.powsybl.simuemt.preprocessing.EmtEventsXml;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.within;

/**
 * InterOPERA's three terminals ({@code interopera-3t}) in EMTP through the scenarios upstream's {@code InterOperaScenarioTest} runs in
 * ATP, Xyce and Kestrel - its deliverable D3.1's quasi-stationary scenarios brought to the 3T, a power step on a droop, and its
 * specifications' three-phase fault at an onshore connection point (upstream's {@code 5b8d1661} to {@code 06988e41}): every converter
 * neither blocked nor grid-forming on its droop's law over the last 100 ms, every blocked one drawing nothing, and the figures upstream
 * measured in the three, to the same tolerances. The onshore converters' PLLs frozen below 0.5 pu and their dynamic braking systems
 * latched between 1.05 and 1.03 pu, as the bench has them. From EMTP's steady state, at 20 us, 1.5 s, the event at 0.3 s.
 *
 * <p>Run 2026-12-04, 1 minute 50 s the five: CNEP's pole down to 424.45 kV at its lowest, the onshore droops at 0.89997 pu; CNWP
 * tripped, its braking system burning 335.73 MJ, CSWP's none, CSWP at 1.03939 pu, the poles' nodes 528.89 kV at their highest -
 * without braking systems 1.09462 pu and 558.09 kV -; through the fault CNWP's AC voltage 0.1837 pu and its reactive power -0.1621
 * pu, the poles' nodes 526.86 kV at their highest, CNWP's braking system burning 22.42 MJ, its AC voltage 1.0773 pu at its highest
 * after the clearing; every droop on its law within 1e-5 pu - upstream's figures in ATP, Xyce and Kestrel within 0.26 kV, 0.1 MJ
 * and 7e-4 pu.
 *
 * <p>Tagged {@code emtp}: run with {@code mvn test -Pemtp}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("emtp")
class EmtpInterOperaScenarioTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    private static final double RUN_END = 1.5;
    private static final double EVENT = 0.3;
    /** The poles' DC nodes, each station's and the hub's. */
    private static final List<String> DC_NODES = List.of("DNWP", "DNWN", "DSWP", "DSWN", "DNEP", "DNEN", "DCP", "DCN");
    /** On its droop's law over the last 100 ms, pu of its rating. */
    private static final double LAW_TOLERANCE = 1.0e-4;
    /** A blocked converter's power from 100 ms after its blocking, pu. */
    private static final double BLOCKED_TOLERANCE = 1.0e-3;

    /** The bench with cable #2's positive pole's fault separation devices, upstream's {@code fc09ed8e}. */
    private static final String DC_FAULT = "interopera-3t-dc-fault";
    private static final double DC_FAULT_RUN_END = 2.5;
    /** Every protected converter running again from then on, its DC voltage back (upstream's 0.4 s). */
    private static final double DC_FAULT_RESTARTED = 0.4;
    /** Cable #2's faulted section's nodes, isolated by K13P and K51P. */
    private static final List<String> FAULTED_SECTION = List.of("D13P", "D2MP", "D51P");

    /** A scenario's run: its network, EMTP's scopes and how long it ran, s. */
    private record Run(Network network, EmtpOutput output, double runEnd) {

        double mean(String converter, String quantity, double from, double to) {
            return output.mean("control:" + converter + "_" + quantity, from, to);
        }

        /** The lowest or highest of the poles' DC nodes' 1 ms means after the event, kV. */
        double extreme(boolean highest) {
            double extreme = highest ? -Double.MAX_VALUE : Double.MAX_VALUE;
            for (String node : DC_NODES) {
                for (double start = EVENT; start < runEnd - 1.0e-9; start += 1.0e-3) {
                    double kv = Math.abs(output.mean(EmtpVoltageSourceConverters.dcVoltageScope(node), start, start + 1.0e-3)) / 1.0e3;
                    extreme = highest ? Math.max(extreme, kv) : Math.min(extreme, kv);
                }
            }
            return extreme;
        }

        /** The energy {@code converter}'s dynamic braking system burns over the run, MJ. */
        double brakingEnergy(String converter) {
            double rating = ((AveragedConverterModel) network.getVoltageSourceConverter(converter).getExtension(VoltageSourceConverterModel.class))
                    .getRatedApparentPower();
            return mean(converter, "PCHOP", 0.0, runEnd) * runEnd * rating;
        }
    }

    /** The offshore positive pole tripped - CNEP and its two parks: the onshore droops take the pole down to their 450 kV floor, 25 kV
     * under it first (upstream's 424.2 to 424.5 kV in the three). */
    @Test
    void theOnshoreDroopsTakeThePositivePoleToTheirFloorWhenItsOffshoreInfeedTrips() {
        Run run = run("converter-blocking-cnep-wnep1-wnep2-0.3", true);
        SoftAssertions softly = new SoftAssertions();
        for (String converter : List.of("CNWP", "CSWP")) {
            softly.assertThat(run.mean(converter, "VDC", RUN_END - 0.1, RUN_END)).as("%s's DC voltage at the end, pu", converter).isCloseTo(0.9, within(1.0e-3));
        }
        double lowest = run.extreme(false);
        System.out.printf(Locale.ROOT, "IO3T EMTP lowest pole node %.2f kV%n", lowest);
        softly.assertThat(lowest).as("the poles' lowest DC node after the trip, kV").isCloseTo(424.3, within(2.0));
        softly.assertAll();
    }

    /** Onshore CNWP tripped: its own braking system, working on with the converter blocked, burns the positive pole's surplus - upstream's
     * 335.8 MJ, CSWP's none, CSWP at 1.0394 pu at the end, the poles' nodes 528.9 kV at their highest. */
    @Test
    void theTrippedConvertersBrakingSystemBurnsThePositivePolesSurplus() {
        Run run = run("converter-blocking-cnwp-0.3", true);
        double highest = run.extreme(true);
        System.out.printf(Locale.ROOT, "IO3T EMTP DBS highest pole node %.2f kV, CSWP %.5f pu at the end, CNWP braking %.2f MJ, CSWP braking %.2f MJ%n",
                highest, run.mean("CSWP", "VDC", RUN_END - 0.1, RUN_END), run.brakingEnergy("CNWP"), run.brakingEnergy("CSWP"));
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(run.brakingEnergy("CNWP")).as("CNWP's braking energy, MJ").isCloseTo(335.8, within(3.0));
        softly.assertThat(run.brakingEnergy("CSWP")).as("CSWP's braking energy, MJ").isCloseTo(0.0, within(0.01));
        softly.assertThat(run.mean("CSWP", "VDC", RUN_END - 0.1, RUN_END)).as("CSWP's DC voltage at the end, pu").isCloseTo(1.0394, within(1.0e-3));
        softly.assertThat(highest).as("the poles' highest DC node after the trip, kV").isCloseTo(528.9, within(2.0));
        softly.assertAll();
    }

    /** Onshore CNWP tripped, the braking systems taken out as in D3.1's studies: CSWP's droop takes the pole's infeed alone - upstream's
     * 1.0946 pu at the end, the poles' nodes 558.1 kV at their highest. */
    @Test
    void theOtherOnshoreDroopTakesThePositivePolesInfeedWhenAnOnshoreConverterTrips() {
        Run run = run("converter-blocking-cnwp-0.3", false);
        double highest = run.extreme(true);
        System.out.printf(Locale.ROOT, "IO3T EMTP highest pole node %.2f kV, CSWP %.5f pu at the end%n", highest, run.mean("CSWP", "VDC", RUN_END - 0.1, RUN_END));
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(run.mean("CSWP", "VDC", RUN_END - 0.1, RUN_END)).as("CSWP's DC voltage at the end, pu").isCloseTo(1.0946, within(1.0e-3));
        softly.assertThat(highest).as("the poles' highest DC node after the trip, kV").isCloseTo(558.1, within(2.0));
        softly.assertAll();
    }

    /** CNWP's droop curve shifted by 0.1 pu: the positive pole's two onshore droops share the change along their laws. */
    @Test
    void theOnshoreDroopsShareAPowerStepAlongTheirLaws() {
        run("converter-power-step-cnwp-0.3-plus-0.1", true);
    }

    /**
     * The specifications' three-phase fault at NW's positive pole's connection point, 150 ms through 0.902 ohm: CNWP rides it through on
     * reactive current, its PLL frozen, its braking system latched as the pole rises past 525 kV - upstream's 0.184 pu and -0.162 pu
     * through the fault, 526.6 kV at the poles' highest, 22.5 MJ burnt, 1.078 pu after the clearing, everything back by 0.7 s.
     */
    @Test
    void thePositivePoleRidesThroughAThreePhaseFaultAtNwsConnectionPoint() {
        Run run = run("fault-banwp-abc-0.902ohm-0.3-0.45", true);
        double vac = run.mean("CNWP", "VAC", 0.33, 0.45);
        double q = run.mean("CNWP", "Q", 0.33, 0.45);
        double highest = run.extreme(true);
        double clearedPeak = 0.0;
        for (double start = 0.45; start < 0.55 - 1.0e-9; start += 1.0e-3) {
            clearedPeak = Math.max(clearedPeak, run.mean("CNWP", "VAC", start, start + 1.0e-3));
        }
        System.out.printf(Locale.ROOT, "IO3T EMTP fault: CNWP AC voltage %.4f pu, reactive power %.4f pu through the fault; highest pole node %.2f kV;"
                + " CNWP braking %.2f MJ; CNWP AC voltage %.4f pu at its highest after the clearing%n", vac, q, highest, run.brakingEnergy("CNWP"), clearedPeak);
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(vac).as("CNWP's AC voltage through the fault, pu").isLessThan(0.25);
        softly.assertThat(q).as("CNWP's reactive power through the fault, pu - delivered").isLessThan(-0.15);
        softly.assertThat(highest).as("the poles' highest DC node, kV").isCloseTo(526.6, within(2.0));
        softly.assertThat(run.brakingEnergy("CNWP")).as("CNWP's braking energy, MJ").isCloseTo(22.5, within(0.5));
        softly.assertThat(clearedPeak).as("CNWP's AC voltage at its highest after the clearing, pu").isLessThan(1.1);
        for (String quantity : List.of("P", "Q", "VAC", "VDC")) {
            softly.assertThat(run.mean("CNWP", quantity, 0.7, 0.8)).as("CNWP's %s from 0.7 s, back to before the fault, pu", quantity)
                    .isCloseTo(run.mean("CNWP", quantity, 0.2, 0.3), within(3.0e-3));
        }
        softly.assertAll();
    }

    /**
     * A solid pole-to-ground fault on cable #2's positive pole - at its NW end, its midpoint or its hub end -, isolated by its fault
     * separation devices K51P and K13P at 2.5 and 8 ms (upstream's {@code fc09ed8e}, {@code interopera-3t-dc-fault}): the protected
     * converters block and come back, the offshore grid-forming ones resynchronised on their islands and their parks' power through them
     * again, the faulted section left at 0 kV, CNWP - cable #2 its pole's only link to the hub - at its droop's floor; upstream's checks
     * in ATP, Xyce and Kestrel. Run 2.5 s.
     *
     * <p>Run 2026-12-06, 5 minutes the three: CNWP blocked 10.2 to 11.7 ms and left at 0.90000 pu drawing nothing, CNEP and CNEN 10 ms
     * and back within 1.3e-3 pu of their power, CSWP 10 ms on the hub-end fault; the faulted section within 10 V of 0 from 0.4 s; the
     * poles' nodes 642.0, 603.9 and 622.1 kV at their highest (upstream's 604 to 621 kV); every droop on its law within 1e-5 pu.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"d13p", "d2mp", "d51p"})
    void cableTwosFaultSeparationDevicesIsolateAPoleToGroundFault(String location) {
        Run run = run(DC_FAULT, "dc-fault-" + location + "-solid-0.3-fsd-k51p-0.3025-k13p-0.308", true, DC_FAULT_RUN_END);
        SoftAssertions softly = new SoftAssertions();
        for (VoltageSourceConverter converter : run.network().getVoltageSourceConverters()) {
            String id = converter.getId();
            if (converter.getExtension(VscProtectionModel.class) == null) {
                continue;
            }
            double before = run.mean(id, "P", 0.2, EVENT);
            double after = run.mean(id, "P", DC_FAULT_RUN_END - 0.1, DC_FAULT_RUN_END);
            double running = run.mean(id, "RUN", DC_FAULT_RESTARTED, DC_FAULT_RUN_END);
            System.out.printf(Locale.ROOT, "IO3T EMTP DCF %s %s: blocked %.2f ms, P %.4f pu before, %.4f at the end%n", location, id,
                    (1.0 - run.mean(id, "RUN", EVENT, DC_FAULT_RUN_END)) * (DC_FAULT_RUN_END - EVENT) * 1.0e3, before, after);
            softly.assertThat(running).as("%s running from %.2f s", id, DC_FAULT_RESTARTED).isCloseTo(1.0, within(1.0e-6));
            if (id.startsWith("CNE")) {
                softly.assertThat(after).as("%s's power at the end, back to before, pu", id).isCloseTo(before, within(0.02));
            }
        }
        for (String node : FAULTED_SECTION) {
            double kv = run.output().mean(EmtpVoltageSourceConverters.dcVoltageScope(node), DC_FAULT_RESTARTED, DC_FAULT_RUN_END) / 1.0e3;
            System.out.printf(Locale.ROOT, "IO3T EMTP DCF %s %s from %.2f s: %.3f kV%n", location, node, DC_FAULT_RESTARTED, kv);
            softly.assertThat(kv).as("%s from %.2f s, kV", node, DC_FAULT_RESTARTED).isCloseTo(0.0, within(1.0));
        }
        double cnwp = run.mean("CNWP", "VDC", DC_FAULT_RUN_END - 0.1, DC_FAULT_RUN_END);
        System.out.printf(Locale.ROOT, "IO3T EMTP DCF %s highest pole node %.2f kV, lowest %.2f kV, CNWP %.5f pu at the end%n", location,
                run.extreme(true), run.extreme(false), cnwp);
        softly.assertThat(cnwp).as("CNWP's DC voltage at the end, pu").isCloseTo(0.9, within(1.0e-3));
        softly.assertAll();
    }

    /** Runs {@code scenario} in EMTP on the three terminals - its onshore braking systems taken out unless {@code braking} - and checks
     * what every scenario shares. */
    private static Run run(String scenario, boolean braking) {
        return run("interopera-3t", scenario, braking, RUN_END);
    }

    /** Runs {@code scenario} in EMTP on {@code benchName} over {@code runEnd} s and checks what every scenario shares. */
    private static Run run(String benchName, String scenario, boolean braking, double runEnd) {
        List<EmtEvent> events = EmtEventsXml.read(ExampleNetworks.resource("/events/" + scenario + ".xml"));
        Network network = bench(benchName, braking);
        String name = scenario + (braking ? "" : "-no-braking");
        EmtpOutput output = EmtpRunner.run(EmtpNetlistWriter.write(network, Path.of("target", "emtp", "interopera-" + name),
                new EmtpSimulationSettings(TIME_STEP, runEnd, FREQUENCY), events), EmtpSettings.defaults()).output();
        Run run = new Run(network, output, runEnd);
        Set<String> blocked = events.stream().filter(ConverterBlocking.class::isInstance).map(e -> ((ConverterBlocking) e).converterId())
                .collect(Collectors.toSet());
        Map<String, Double> steps = events.stream().filter(ConverterPowerStep.class::isInstance).map(ConverterPowerStep.class::cast)
                .collect(Collectors.toMap(ConverterPowerStep::converterId, ConverterPowerStep::deltaPu));
        SoftAssertions softly = new SoftAssertions();
        for (double start = 0.0; start < runEnd - 1.0e-9; start += 0.1) {
            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "IO3T EMTP %s %.1f:", name, start));
            for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
                line.append(String.format(Locale.ROOT, " %s %.4f", converter.getId(), run.mean(converter.getId(), "P", start, start + 0.1)));
            }
            for (String node : DC_NODES) {
                line.append(String.format(Locale.ROOT, " %s %.2f", node, output.mean(EmtpVoltageSourceConverters.dcVoltageScope(node), start, start + 0.1) / 1.0e3));
            }
            System.out.println(line);
        }
        for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            String id = converter.getId();
            if (blocked.contains(id)) {
                double drawn = run.mean(id, "P", EVENT + 0.1, runEnd);
                System.out.printf(Locale.ROOT, "IO3T EMTP %s %s blocked: P %.2e pu%n", name, id, drawn);
                softly.assertThat(drawn).as("%s once blocked, pu", id).isCloseTo(0.0, within(BLOCKED_TOLERANCE));
                continue;
            }
            if (converter.getControlMode() != AcDcConverter.ControlMode.DC_DROOP) {
                continue;
            }
            AveragedConverterModel model = (AveragedConverterModel) converter.getExtension(VoltageSourceConverterModel.class);
            double p = run.mean(id, "P", runEnd - 0.1, runEnd);
            double vdc = run.mean(id, "VDC", runEnd - 0.1, runEnd);
            double expected = converter.getTerminal1().getP() / model.getRatedApparentPower() + steps.getOrDefault(id, 0.0)
                    - DcVoltageDroopLaw.of(converter, AveragedVscInitialState.of(converter, model)).orElseThrow().powerReduction(vdc);
            System.out.printf(Locale.ROOT, "IO3T EMTP %s %s law: P %.5f pu, expected %.5f at %.5f pu%n", name, id, p, expected, vdc);
            softly.assertThat(p).as("%s's power at the end, on its droop's law, pu", id).isCloseTo(expected, within(LAW_TOLERANCE));
        }
        softly.assertAll();
        return run;
    }

    private static Network bench(String name, boolean braking) {
        Network network = EmtExtensionsXmlReader.readNetwork(ExampleNetworks.resource("/" + name + ".xiidm"),
                ExampleNetworks.resource("/" + name + "-extensions.xml"));
        if (!braking) {
            network.getVoltageSourceConverterStream().forEach(converter -> converter.removeExtension(DcChopperModel.class));
        }
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }
}
