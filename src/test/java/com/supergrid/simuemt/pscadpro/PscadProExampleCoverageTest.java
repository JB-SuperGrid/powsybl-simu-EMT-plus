/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.pscadpro;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VoltageSourceConverter;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModels;
import com.powsybl.simuemt.extensions.hvdc.AveragedConverterModel;
import com.powsybl.simuemt.extensions.hvdc.AveragedVscInitialState;
import com.powsybl.simuemt.extensions.hvdc.DcVoltageDroopLaw;
import com.powsybl.simuemt.extensions.hvdc.VoltageSourceConverterModels;
import com.powsybl.simuemt.extensions.hvdc.control.GridFormingControl;
import com.powsybl.simuemt.extensions.hvdc.control.PowerFrequencyDroop;
import com.powsybl.simuemt.extensions.hvdc.control.VirtualSynchronousMachine;
import com.powsybl.simuemt.extensions.hvdc.control.VscControlModel;
import com.powsybl.simuemt.extensions.transformer.TransformerSaturation;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.pscad.PscadCircuit;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadOutput;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.testresources.DcLossBalance;
import com.powsybl.simuemt.testresources.DcPoles;
import com.powsybl.simuemt.testresources.ExampleCatalogue;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.within;

/**
 * Every example of upstream's catalogue ({@code ExampleCatalogue}, its {@code bd32eb0d}) that only PSCAD Professional of PSCAD's two
 * editions covers - past PSCAD Free's fifteen electrical nodes, every model supported, which upstream checks and no more, nothing
 * generated there for Professional - written for PSCAD Professional, built and run live from rest, and held to its load flow at the
 * end: every AC bus's magnitude, every converter's active and reactive power and DC voltage. Driven by the catalogue: an example upstream
 * tags Professional's alone is run here with nothing to add.
 *
 * <p>From rest over 3 s - machines and converters let go at 2 s, as a template's are -, the last 40 ms held: each AC bus within 2e-3
 * pu, each converter's powers within 5e-3 pu of its rating -, its DC voltage within 1e-3 pu. Each pole's loss-taking V_DC converter
 * (upstream's {@code DcPoles#lossTakers}) is held within 2e-4 pu of the power upstream's {@code DcLossBalance} gives from the circuit -
 * what the other converters actually deliver, through the DC network, plus every phase reactor's {@code R |i|^2} - rather than to the
 * load flow's, which knows no phase reactor (OpenLoadFlow's converter loss is on the DC current, see
 * {@code docs/converter-losses-in-load-flow.md}): 0.3% to 0.5% of its rating off the load flow's on the network studies (CIGRE B4's CBA1
 * 5.4e-3), 7.2e-5 at most off the circuit's balance on 2026-11-28, a rigid bipole's. A {@code DC_DROOP} converter's power off the load
 * flow's along its droop law at the DC voltage it ends on; a pole with no V_DC converter, its droop stations sharing those losses, its DC
 * voltages within 2e-3 pu (InterOPERA's three-terminal demonstrator, upstream's {@code cd2efbb1}: 1.4e-3, its droop stations 5.8e-3 off
 * the load flow's along their law). A grid-forming converter's
 * power off the load flow's along its swing law at the speed its virtual machine ends on, the network's frequency a little off 50 Hz,
 * as upstream's {@code XyceSolverIntegrationTest} holds them - over 7 s rather than 3. The scenarios' physics are
 * held tighter elsewhere: {@link PscadProBeyondFreeTest}, {@link PscadProConvertersTest}, {@link PscadProCigreDcs2Test}, {@link
 * PscadProSimulationTest}.
 *
 * <p>Run 2026-11-10, the twenty in 12 minutes: the AC benches' buses within 3.3e-5 pu; example 4's and its variants' within 1.7e-4, the
 * converters within 2e-3 pu and 1.7e-4 pu DC; the VSC monopole's within 8.8e-4, VSC2 grid-forming 0.026 pu off the load flow's at 7 s
 * on its swing law, the converters within 4.1e-3 of it; CIGRE DCS2 within 4e-5, 1.6e-3 and 1.9e-4.
 *
 * <p>Run 2026-11-14, the three VSC bipoles - their negative poles' converters on their stations' earthed neutrals, each converter's DC
 * voltage held across its two terminals -, once upstream writes the negative pole: on infinite buses, with a metallic return and with
 * converter transformers, buses within 3.7e-5 pu, converters' powers within 2.7e-3 pu, DC voltages within 9.5e-6 pu, in 99 s.
 *
 * <p>Each written from its intermediate network, as upstream's coverage tests are since its {@code 786dbe0e}: {@code
 * vsc-monopole-infinite-buses-2-described-transformers}' converters made again behind the transformers they describe, past PSCAD Free's
 * fifteen nodes with their valve buses: 20 electrical nodes, six three-phase ones and its two DC poles.
 *
 * <p>Run 2026-12-06: the described-transformer bench, buses within 4.2e-5 pu, converters' powers within 2e-6 pu, DC voltages within
 * 6.7e-6 pu; {@code vsc-monopole-3}, nothing to complete, as before.
 *
 * <p>A network with a saturable transformer core ({@code TransformerSaturation}) runs from its load flow ({@link
 * PscadProSimulation#runFromSteadyState}) rather than from rest: started from rest, the inrush leaves DC flux in the core that hardly
 * decays, its resistance tiny - {@code vsc-monopole-infinite-buses-2-saturable-described-transformers}' converter buses 0.7% and 1.0%
 * off at 3 s (2026-12-08). Its template lets the core settle for 10 s before its snapshot (upstream's {@code
 * PscadCircuitBuilder#SATURABLE_CORE_SNAPSHOT_SECONDS}). Run 2026-12-08: buses within 5.5e-4 pu, converters' powers within 1.9e-6 pu, DC
 * voltages within 6.8e-6 pu.
 *
 * <p>Run 2026-12-09, InterOPERA's five terminals, their cables distributed lines since upstream's {@code bergeronDcLineModel} - one
 * lumped pi a conductor, an undamped 110 Hz mode at AC/DC #4 had them 2.3e-2 pu off -: 120 electrical nodes, buses within 1.2e-3 pu,
 * converters' powers within 2.1e-4 pu, DC voltages within 6.2e-4 pu, in 5 minutes 25 s.
 *
 * <p>A black box runs at its binary's own sample time, and a binary that starts from rest, released later, from its load flow: PSCAD
 * refuses it a run from rest (upstream's {@code 9affc271}). Run 2026-12-16, EPRI's IBR model on upstream's low-voltage bench, at 10 us:
 * {@code vsc-monopole-lv-ibr}, {@code -epri} from its snapshot and {@code -epri-preinit} from rest, buses within 1.3e-5 pu, converters'
 * powers within 8.5e-6 pu, DC voltages within 8.6e-7 pu; {@code interopera-5t-dc-fault}, 276 electrical nodes, within 1.3e-3, 2e-4 and
 * 6.5e-4 pu, the four in 14 minutes 38 s.
 *
 * <p>Tagged {@code pscad}: run with {@code mvn test -Ppscad}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("pscad")
class PscadProExampleCoverageTest {

    private static final double RUN_END = 3.0;
    /** A grid-forming converter's virtual machine swings slower than the rest settles: 4 s more. */
    private static final double GRID_FORMING_RUN_END = 7.0;
    private static final double BUS_TOLERANCE = 2.0e-3;
    private static final double POWER_TOLERANCE = 5.0e-3;
    /** A loss-taking V_DC converter's active power against the circuit's balance: 7.2e-5 at most, a rigid bipole's (2026-11-28). */
    private static final double LOSS_TAKER_POWER_TOLERANCE = 2.0e-4;
    private static final double DC_VOLTAGE_TOLERANCE = 1.0e-3;
    /** A pole whose droop stations share its losses, no V_DC converter taking them: InterOPERA's 1.4e-3 (2026-12-03). */
    private static final double DROOP_SHARED_DC_VOLTAGE_TOLERANCE = 2.0e-3;
    /** PSCAD's solid DC ground, ohm: earth itself - near enough nothing for upstream's DcLossBalance, which takes a resistance. */
    private static final double SOLID_DC_GROUND_OHM = 1.0e-6;

    /** Upstream's catalogue's examples of PSCAD Professional's alone - {@code -Dpscad.examples=vsc-monopole-3,...} runs only those. */
    static List<ExampleCatalogue.Example> professionalOnly() {
        String only = System.getProperty("pscad.examples", "");
        List<String> names = only.isBlank() ? List.of() : List.of(only.split(","));
        return ExampleCatalogue.examples().stream().filter(ExampleCatalogue.Example::professionalOnly)
                .filter(example -> names.isEmpty() || names.contains(example.name())).toList();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("professionalOnly")
    void anExampleOfProfessionalsAloneRunsOnItsLoadFlow(ExampleCatalogue.Example example, @TempDir Path tempDir) throws IOException {
        // Written, run and checked within its intermediate network, as upstream's coverage tests write theirs: a converter whose
        // transformer it describes made again behind it, the network put back as its load flow left it once checked.
        EmtNetworkPreprocessor.intermediateNetworkScope(LocalComputationManager.getDefault()).write(ready(example), tempDir, intermediate -> {
            runsOnItsLoadFlow(example, intermediate.network(), tempDir);
            return null;
        });
    }

    /** {@code network}, {@code example}'s or its intermediate network, run from rest in {@code directory} - from its load flow with a
     * saturable core - and held to its load flow. */
    private static void runsOnItsLoadFlow(ExampleCatalogue.Example example, Network network, Path tempDir) {
        boolean gridForming = network.getVoltageSourceConverterStream().anyMatch(c -> c.getExtension(VscControlModel.class) instanceof GridFormingControl);
        double runEnd = gridForming ? GRID_FORMING_RUN_END : RUN_END;
        PscadSimulationSettings settings = new PscadSimulationSettings(timeStep(network), runEnd, 50.0, PscadEdition.PROFESSIONAL);
        PscadProSimulation.PscadProRun run = hasSaturableCore(network) || releasedLater(network)
                ? PscadProRuns.runFromSteadyState(network, tempDir, settings, List.of(), PscadProSettings.defaults())
                : PscadProRuns.run(network, tempDir, settings, List.of(), PscadProSettings.defaults());
        PscadCircuit circuit = run.project().circuit();
        PscadOutput out = run.output();
        double from = runEnd - 0.04;
        SoftAssertions softly = new SoftAssertions();
        double worstBus = 0.0;
        for (Bus bus : network.getBusBreakerView().getBuses()) {
            if (Double.isNaN(bus.getV()) || !circuit.busNodes().containsKey(bus.getId())) {
                continue;
            }
            String channel = circuit.voltageChannel(bus.getId(), 'A');
            double nominal = bus.getVoltageLevel().getNominalV();
            double error = out.fundamentalPhasor(channel, 50.0, from, runEnd).magnitude() / (nominal * 1.0e3 * Math.sqrt(2.0 / 3.0)) - bus.getV() / nominal;
            worstBus = Math.max(worstBus, Math.abs(error));
            softly.assertThat(error).as("%s: |%s| at the end against the load flow's, pu", example, bus.getId()).isCloseTo(0.0, within(BUS_TOLERANCE));
        }
        // A grid-forming converter's power off the load flow's along its swing law, at the speed and acceleration its virtual machine
        // ends on (upstream's XyceSolverIntegrationTest).
        Map<String, Double> offsets = new HashMap<>();
        for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            if (converter.getExtension(VscControlModel.class) instanceof GridFormingControl control) {
                offsets.put(converter.getId(), swingPowerMw(converter, control, out, from, runEnd));
            } else {
                droopPowerMw(converter, out, from, runEnd).ifPresent(offset -> offsets.put(converter.getId(), offset));
            }
        }
        // A pole with no V_DC converter: its droop stations take the losses the load flow does not know, its DC voltage down with them.
        Map<String, Integer> poles = DcPoles.of(network);
        java.util.Set<Integer> taken = new java.util.HashSet<>();
        DcPoles.lossTakers(network).forEach(id -> taken.add(poles.get(id)));
        // Each pole's loss-taking V_DC converter at the power the circuit gives (upstream's DcLossBalance): what the others actually
        // deliver, through the DC network, and every phase reactor's losses, which the load flow knows nothing of. PSCAD's solid DC
        // ground is earth itself (PscadCircuitBuilder#addDcSide), where the other backends write 1e-2 ohm.
        Map<String, DcLossBalance.Measurement> measured = new HashMap<>();
        for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            String id = converter.getId();
            measured.put(id, new DcLossBalance.Measurement(out.mean(id + "_P", from, runEnd) * rating(converter),
                    out.mean(id + "_Q", from, runEnd) * rating(converter), out.mean(id + "_VAC", from, runEnd)));
        }
        Map<String, Double> lossTakerPowers = DcLossBalance.lossTakerPowers(network, measured, 50.0, settings.timeStepSeconds(),
                SOLID_DC_GROUND_OHM);
        double worstPower = 0.0;
        double worstDc = 0.0;
        for (VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            String id = converter.getId();
            double rating = rating(converter);
            boolean lossTaker = lossTakerPowers.containsKey(id);
            double expectedP = lossTaker ? lossTakerPowers.get(id) : converter.getTerminal1().getP() + offsets.getOrDefault(id, 0.0);
            double p = out.mean(id + "_P", from, runEnd) - expectedP / rating;
            if (lossTaker) {
                System.out.printf(Locale.ROOT, "%s %s: P %.1e pu off the circuit's balance, %.1e off the load flow's%n", example, id, p,
                        out.mean(id + "_P", from, runEnd) - converter.getTerminal1().getP() / rating);
            }
            double q = out.mean(id + "_Q", from, runEnd) - converter.getTerminal1().getQ() / rating;
            // Its DC voltage across its two terminals: a bipole's negative pole has its DC terminal 1 on the earthed neutral.
            double vdc = out.mean(id + "_VDC", from, runEnd)
                    - (converter.getDcTerminal1().getDcNode().getV() - converter.getDcTerminal2().getDcNode().getV())
                    / converter.getDcTerminal1().getDcNode().getNominalV();
            worstPower = Math.max(worstPower, Math.max(Math.abs(p), Math.abs(q)));
            worstDc = Math.max(worstDc, Math.abs(vdc));
            softly.assertThat(p).as("%s: %s's power at the end against %s, pu", example, id, lossTaker ? "the circuit's balance" : "the load flow's")
                    .isCloseTo(0.0, within(lossTaker ? LOSS_TAKER_POWER_TOLERANCE : POWER_TOLERANCE));
            softly.assertThat(q).as("%s: %s's reactive power at the end against the load flow's, pu", example, id).isCloseTo(0.0, within(POWER_TOLERANCE));
            double dcTolerance = taken.contains(poles.get(id)) ? DC_VOLTAGE_TOLERANCE : DROOP_SHARED_DC_VOLTAGE_TOLERANCE;
            softly.assertThat(vdc).as("%s: %s's DC voltage at the end against the load flow's, pu", example, id).isCloseTo(0.0, within(dcTolerance));
        }
        // PSCAD's count, which its Free edition limits to 15: three per three-phase node, one per single-phase one.
        System.out.printf(Locale.ROOT, "%s: %d electrical nodes (%d three-phase); buses within %.1e pu, converters' powers within %.1e pu, DC voltages"
                + " within %.1e pu%n", example, circuit.electricalNodeCount(), circuit.nodes().size(), worstBus, worstPower, worstDc);
        softly.assertAll();
    }

    /** Whether a transformer of {@code network} has a saturable core. */
    /** 20 us, or a black box's own sample time - EPRI's {@code ibr2.dll}, 10 us -: a binary is called once a step, as upstream's PSCAD
     * coverage writes such a bench. */
    private static double timeStep(Network network) {
        return network.getVoltageSourceConverterStream().map(BlackBoxModels::of).filter(java.util.Objects::nonNull)
                .mapToDouble(model -> model.getSampleTime()).findFirst().orElse(20.0e-6);
    }

    /** Whether a converter of {@code network} runs a binary that starts from rest, released later and not pre-initialised (upstream's
     * {@code 3cf26e2d}): PSCAD refuses it a run from rest, which holds the converter on the load flow past its release (its {@code 9affc271}),
     * so it runs from a snapshot. */
    private static boolean releasedLater(Network network) {
        return network.getVoltageSourceConverterStream().map(BlackBoxModels::of).filter(java.util.Objects::nonNull)
                .anyMatch(model -> model.getReleaseTime() > 0.0 && !model.isPreInitialised());
    }

    private static boolean hasSaturableCore(Network network) {
        return network.getTwoWindingsTransformerStream().anyMatch(t -> t.getExtension(TransformerSaturation.class) != null)
                || network.getThreeWindingsTransformerStream().anyMatch(t -> t.getExtension(TransformerSaturation.class) != null);
    }

    /** {@code converter}'s power off the load flow's along its swing law, MW: its synchronization's damping on its speed's deviation, twice its
     * inertia on its acceleration, its transient damping and its DC voltage droop - the speed and its derivative over the last 40 ms. */
    private static double swingPowerMw(VoltageSourceConverter converter, GridFormingControl control, PscadOutput out, double from, double to) {
        String speedChannel = converter.getId() + "_VSMW";
        double speed = out.mean(speedChannel, from, to);
        double acceleration = (out.mean(speedChannel, to - 0.01, to) - out.mean(speedChannel, from, from + 0.01)) / (to - from - 0.01);
        double[] law = switch (control.getSynchronization()) {
            case VirtualSynchronousMachine vsm -> new double[] {vsm.dampingCoefficient(), vsm.inertiaConstant()};
            case PowerFrequencyDroop droop -> new double[] {1.0 / droop.droop(), droop.filterTimeConstant() / (2.0 * droop.droop())};
        };
        double damping = control.getTransientDamping().map(d -> d.gain() * d.timeConstant() * acceleration).orElse(0.0);
        AveragedVscInitialState initial = AveragedVscInitialState.of(converter, (AveragedConverterModel) VoltageSourceConverterModels.of(converter));
        double dcVoltage = out.mean(converter.getId() + "_VDC", from, to);
        double dcDroop = control.getDcVoltageDroop().map(d -> -d.gain() * (dcVoltage - initial.dcVoltage() / initial.dcNominalVoltage())).orElse(0.0);
        return (law[0] * (speed - 1.0) + 2.0 * law[1] * acceleration + damping + dcDroop) * initial.baseApparentPower();
    }

    /** A {@code DC_DROOP} converter's power off the load flow's along its droop law, MW ({@link DcVoltageDroopLaw}, as the controls read
     * it): its reduction at the DC voltage it ends on, the losses the load flow does not know pulling the voltage down. None without a law. */
    private static java.util.Optional<Double> droopPowerMw(VoltageSourceConverter converter, PscadOutput out, double from, double to) {
        AveragedVscInitialState initial = AveragedVscInitialState.of(converter, (AveragedConverterModel) VoltageSourceConverterModels.of(converter));
        return DcVoltageDroopLaw.of(converter, initial).map(law -> {
            double dcVoltage = out.mean(converter.getId() + "_VDC", from, to);
            double reduction = law.segments().stream().mapToDouble(s -> s.gain() * (s.clamp(dcVoltage) - s.clamp(law.dcVoltage0()))).sum();
            return -reduction * initial.baseApparentPower();
        });
    }

    private static double rating(VoltageSourceConverter converter) {
        return ((AveragedConverterModel) VoltageSourceConverterModels.of(converter)).getRatedApparentPower();
    }

    /** The example on its load flow, as upstream's coverage test readies it: a bench of files, or a network with a DC side, through the
     * pipeline's preprocessing. */
    private static Network ready(ExampleCatalogue.Example example) {
        Network network = example.create(EmtExtensionsXmlReader::readNetwork);
        if (example.fromFiles() || network.getDcNodeCount() > 0) {
            EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
            return network;
        }
        return ExampleNetworks.withLoadFlow(network);
    }
}
