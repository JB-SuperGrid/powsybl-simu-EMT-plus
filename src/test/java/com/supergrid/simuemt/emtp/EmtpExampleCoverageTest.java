/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.commons.PowsyblException;
import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModels;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxRate;
import com.powsybl.simuemt.extensions.circuit.ElectricalNodes;
import com.powsybl.simuemt.extensions.circuit.VectorGroupOffsets;
import com.powsybl.simuemt.extensions.line.BergeronLineModel;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.testresources.ExampleCatalogue;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * Upstream's catalogue of examples ({@code ExampleCatalogue}) against the EMTP writer: each example written, or refused with what it
 * holds that the writer does not write yet, said by name - nothing left out silently. The examples it writes are pinned, so that what
 * the writer gains or loses shows; and - tagged {@code emtp} - each is run live, every bus on the load flow.
 *
 * <p>2026-11-15, upstream's {@code 6346a20c}: 71 of its 132 examples written - since the shunts, the grounds, the open ends, the SVC, the battery, the WT4B - CIGRE DCS2 with it -, the switches
 * the infinite buses on a load, the Bergeron lines and the ZnO arresters; 2026-11-16, {@code 6f83d62b}: 73 of 134, its two rigid
 * bipoles; 78 with the induction motors, 91 with the governors, 95 with OEL1B and V/Hz, 102 with every excitation limiter, 106 with the DECs and PSS2A, 110 with the coupled lines,
 * 111 with machine saturation, 113 with the constant-power loads - all but the 21 no backend writes, IIDM networks with no EMT model;
 * 2026-11-22, {@code bf288b4a}: 117 of 141, its black boxes' white benches and the black-box excitation, run from its win32 DLL - its
 * black-box machine and converter control refused by name; 118 with the converter control, 119 with the machine - its machine beside
 * typed regulators left to Kestrel and PSCAD; 120 with that machine under typed regulators - all but the 21 no backend writes;
 * 2026-11-25, {@code 4295f31d}: 123 of 144, its black-box turbine-governor, stabilizer, and excitation with its stabilizer - all but
 * the 21 no backend writes; 2026-11-26, {@code 401c921c}: 137 of 166, its excitation with the turbine-governor inside it and its white
 * bench, and its network-scale studies - all but the 29 no backend writes (8 of them the studies' builders, bare IIDM). Its
 * refusals are those 29 only, whose components have no EMT model: converters neither an averaged two-level VSC nor an averaged MMC,
 * generators neither an infinite bus nor a synchronous machine.
 *
 * <p>Each written from its intermediate network, as upstream's coverage tests are since its {@code 786dbe0e} and as PSCAD Professional's
 * here: {@code vsc-monopole-infinite-buses-2-described-transformers}' converters made again behind the transformers they describe, which
 * the writer refuses on the input network as upstream's backends do.
 * Run 2026-12-07: that bench's buses within 4.2e-5 pu and 8.2e-3 degree of its load flow, PSCAD Professional's 4.2e-5; the 150
 * others as before. 153 of 184 with upstream's saturable transformer ({@code 9c80dbe9}), its core EMTP's non-linear inductance; 154
 * of 185 with its saturable three-winding transformer ({@code 35b7a1a9}), on each unit's star point; 155 of 186 with its saturable
 * described transformers ({@code 37014e49}), given a converter transformer's 15% leakage since upstream's {@code 6394fb99}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
class EmtpExampleCoverageTest {

    private static final double FREQUENCY = 50.0;
    private static final EmtpSimulationSettings SETTINGS = new EmtpSimulationSettings(20.0e-6, 0.2, FREQUENCY);

    /** The examples the writer writes whole, 2026-11-14: 26 at first, the shunts', the ground's and the open ends' since. */
    private static final List<String> WRITTEN = List.of(
            "createCoupledLineBench(false)",
            "createCoupledLineBench(true)",
            "createCoupledLineShuntBench(false, true)",
            "createCoupledLineShuntBench(true, true)",
            "createThreeBusNetworkWithTransformerAndEmtExtensions",
            "createThreeBusNetworkWithTransformerMagnetizingBranchAndTap",
            "createSaturableTransformerBehindOpenSwitch",
            "createSaturableThreeWindingTransformerBehindOpenLeg",
            "createTwoBusNetworkWithAc1A",
            "createTwoBusNetworkWithAc6A",
            "createTwoBusNetworkWithAc8B",
            "createTwoBusNetworkWithClassicalMachineModel",
            "createTwoBusNetworkWithDc1A",
            "createTwoBusNetworkWithDec1AVoltageLimiter",
            "createTwoBusNetworkWithDec2A",
            "createTwoBusNetworkWithDec3A",
            "createTwoBusNetworkWithEmtExtensions",
            "createTwoBusNetworkWithBlackBoxAvr",
            // Upstream's 4ced245d: simple_avr_40us.dll, run at 20 us through upstream's rate wrapper.
            "createTwoBusNetworkWithBlackBoxAvrAt40Us",
            // Upstream's d6df9893: sub_machine_rest.dll, its field voltage found by the pre-initialisation wrapper.
            "createTwoBusNetworkWithPreInitialisedBlackBoxMachine",
            "createTwoBusNetworkWithBlackBoxAvrAndPss",
            "createTwoBusNetworkWithAvrAndTgov1",
            "createTwoBusNetworkWithAvrPss1aAndTgov1",
            "createTwoBusNetworkWithBlackBoxAvrAndGovernor",
            "createTwoBusNetworkWithBlackBoxAvrPssAndGovernor",
            "createTwoBusNetworkWithBlackBoxGovernor",
            "createTwoBusNetworkWithBlackBoxPss",
            "createTwoBusNetworkWithBlackBoxMachine",
            "createTwoBusNetworkWithBlackBoxMachineAndTypedRegulators",
            "createTwoBusNetworkWithHeldSubtransientMachine",
            "createTwoBusNetworkWithRegulatedSubtransientMachine",
            "createTwoBusNetworkWithGovernedCondenser",
            "createTwoBusNetworkWithSaturatedMachine",
            "createTwoBusNetworkWithConstantPowerLoad",
            "createTwoBusNetworkWithDisconnectedInjections",
            "createTwoBusNetworkWithIdealInfiniteBusGenerator",
            "createTwoBusNetworkWithDelayedGovCt2",
            "createTwoBusNetworkWithFanMotor",
            "createTwoBusNetworkWithGast",
            "createTwoBusNetworkWithGoverDtrI8",
            "createTwoBusNetworkWithGovCt2",
            "createTwoBusNetworkWithGovHydro4",
            "createTwoBusNetworkWithGovSteam1",
            "createTwoBusNetworkWithGovSteamEu",
            "createTwoBusNetworkWithGoverNordic",
            "createTwoBusNetworkWithGoverProportional",
            "createTwoBusNetworkWithHygov",
            "createTwoBusNetworkWithIeeeG1",
            "createTwoBusNetworkWithIeeeG2",
            "createTwoBusNetworkWithOel1BSumming",
            "createTwoBusNetworkWithOel1BTakeover",
            "createTwoBusNetworkWithPss2A",
            "createTwoBusNetworkWithPfVarController(POWER_FACTOR)",
            "createTwoBusNetworkWithPfVarController(REACTIVE_POWER)",
            "createTwoBusNetworkWithPfVarControllerAndScl1C",
            "createTwoBusNetworkWithScl1C(false)",
            "createTwoBusNetworkWithScl1C(true)",
            "createTwoBusNetworkWithTGov3",
            "createTwoBusNetworkWithUel2C(false)",
            "createTwoBusNetworkWithUel2C(true)",
            "createTwoBusNetworkWithVoltsPerHertzLimiter(false)",
            "createTwoBusNetworkWithVoltsPerHertzLimiter(true)",
            "createTwoBusNetworkWithInductionMotor",
            "createTwoBusNetworkWithInfiniteBusAndDampedMotor",
            "createTwoBusNetworkWithInfiniteBusAndFanMotor",
            "createTwoBusNetworkWithInfiniteBusAndInductionMotor",
            "createTwoBusNetworkWithInfiniteBusGenerator",
            "createTwoBusNetworkWithInfiniteBusLoad",
            "createTwoBusNetworkWithBergeronLine",
            "createTwoBusNetworkWithModalBergeronLine",
            "createModalBergeronLineBench(false)",
            "createModalBergeronLineBench(true)",
            "createTwoBusNetworkWithZnOArrester",
            "createTwoBusNetworkWithClampingZnOArrester",
            "createThreeBusNetworkWithTransformerAndZnOArresters",
            "createTwoBusNetworkWithArresterAtTheFarEndOfALineOutOfService",
            "createTwoBusNetworkWithParallelLines",
            "createTwoBusNetworkWithSt1A",
            "createTwoBusNetworkWithSt4B",
            "createTwoBusNetworkWithSt5B",
            "createTwoBusNetworkWithSt6B",
            "createTwoBusNetworkWithSt6BFieldCurrentLimit",
            "createTwoBusNetworkWithTgov1",
            "createTwoBusNetworkWithSvc1",
            "createTwoBusNetworkWithReecC",
            "createTwoBusNetworkWithRealSwitch",
            "createTwoBusNetworkWithOpenSwitchBetweenTwoFeeders",
            "createTwoBusNetworkWithDeadFeederBehindOpenSwitch",
            "vsc-monopole-island",
            "vsc-monopole-island-converter-blackbox",
            "vsc-monopole-island-full-blackbox",
            "createWindTurbineNetwork",
            // Upstream's a61e84e5: a WECC PV park, REEC_B and REPC_A, behind its group transformer.
            "createWindAndPvNetwork",
            "createWindAndPvNetworkWithGroupTransformer",
            // Upstream's WT4B inverter as a black box, its pre-initialisation wrapper around its DLL, its EMFs behind its coupling.
            "createWindTurbineNetworkWithBlackBoxInverter",
            // Upstream's PV park as a black box, its plant measurement point fed since upstream's plant-other-dll-backends.
            "createWindAndPvNetworkWithBlackBoxPvPark",
            // Upstream's d6d6038a: EMTHub's IEEE 118-bus system, at 60 Hz - written, not run live here (see written()).
            "ieee118",
            // Upstream's WECC type 3 turbine, Dynawo's example, its mechanics and REPC_A.
            "createWindType3Network",
            // Upstream's SVSMO3, WECC's STATCOM, on the WT4B's injector.
            "createTwoBusNetworkWithSvsmo3",
            "createFourBusNetworkWithThreeWindingsTransformerMagnetizingBranchAndTap",
            "createFourBusNetworkWithPhaseShiftingLegAndWindings",
            "createFourBusNetworkWithPurePhaseShiftingLeg",
            "createFourBusNetworkWithThreeWindingsTransformerAndEmtExtensions",
            "createThreeBusNetworkWithPhaseShiftingTransformer",
            "createThreeBusNetworkWithPurePhaseShiftingTransformer",
            "createThreeBusNetworkWithPurePhaseShiftingYnd11Transformer",
            "createTwoBusNetworkWithLineDisconnectedAtBothEnds",
            "createTwoBusNetworkWithShuntCapacitor",
            "createTwoBusNetworkWithShuntReactor",
            "createTwoBusNetworkWithGround",
            "createTwoBusNetworkWithOpenEndedLine",
            "createThreeBusNetworkWithTransformerOpenAtItsSecondary",
            "createThreeBusNetworkWithThreeWindingsTransformerOpenAtLegThree",
            "vsc-bipole-converter-transformers",
            "vsc-bipole-converter-transformers-metallic-return",
            "vsc-bipole-converter-transformers-rigid",
            "vsc-bipole-infinite-buses",
            "vsc-bipole-infinite-buses-metallic-return",
            "vsc-bipole-infinite-buses-rigid",
            "vsc-symmetric-monopole-converter-transformers",
            "vsc-symmetric-monopole-infinite-buses",
            "vsc-symmetric-monopole-mmc",
            "cigre-dcs2",
            "cigre-dcs2-all-blackbox",
            "cigre-dcs2-converter-blackbox",
            "cigre-dcs2-full-blackbox",
            // The network-scale studies, upstream's since 401c921c
            "cigre-b4",
            "ieee14-dc",
            "ieee39-dc",
            "ieee39-gfl",
            "ieee39-gfl65",
            "ieee39-gfm",
            "ieee39-gfm65",
            "ieee39-mix65",
            "ieee39-sync",
            "ieee68-dc",
            "interopera-3t",
            "interopera-3t-dc-fault",
            "interopera-5t",
            "interopera-5t-dc-fault",
            "kundur-dc",
            "promotion-dc",
            "vsc-three-terminal",
            "vsc-three-terminal-all-droop",
            "vsc-three-terminal-all-droop-mmc",
            "vsc-three-terminal-dc-breaker",
            "vsc-three-terminal-dc-breaker-mmc",
            "vsc-three-terminal-meshed-mmc",
            "vsc-three-terminal-vdc-droop",
            "vsc-monopole",
            "vsc-monopole-2",
            "vsc-monopole-3",
            "vsc-monopole-infinite-buses",
            "vsc-monopole-infinite-buses-2",
            "vsc-monopole-infinite-buses-2-gfl",
            "vsc-monopole-infinite-buses-2-blackbox",
            "vsc-monopole-infinite-buses-2-all-blackbox",
            "vsc-monopole-infinite-buses-2-described-transformers",
            "vsc-monopole-infinite-buses-2-saturable-described-transformers",
            "vsc-monopole-infinite-buses-3",
            "vsc-monopole-infinite-buses-3-blackbox",
            "vsc-monopole-infinite-buses-3-converter-blackbox",
            "vsc-monopole-infinite-buses-3-full-blackbox",
            "vsc-monopole-infinite-buses-3-gfm",
            "vsc-monopole-infinite-buses-ground-resistance",
            "vsc-monopole-infinite-buses-metallic-return",
            "vsc-monopole-lv-ibr",
            // EPRI's IBR model, a vendor's binary wired to its own interface (upstream's 3cf26e2d), written at its own 10 us: released at
            // 0.5 s, VSC1 carrying nothing till then; and brought onto the load flow before the run by the pre-initialisation wrapper.
            "vsc-monopole-lv-ibr-epri",
            "vsc-monopole-lv-ibr-epri-preinit",
            // Upstream's a0050968: gfm_converter_rest.dll brought onto the load flow by the pre-initialisation wrapper.
            "vsc-monopole-infinite-buses-3-converter-blackbox-preinit",
            // Upstream's 7b43ab1a: gfm_converter_published.dll, its EMFs in kV and its DC current in kA, reversed, brought back per unit.
            "vsc-monopole-infinite-buses-3-converter-blackbox-published",
            "two-bus");

    /** The network-scale studies, upstream's since {@code 401c921c}. */
    private static final List<String> STUDIES = List.of("cigre-b4", "ieee14-dc", "ieee39-dc", "ieee39-gfl", "ieee39-gfl65", "ieee39-gfm", "ieee39-gfm65",
            "ieee39-mix65", "ieee39-sync", "ieee68-dc", "interopera-3t", "interopera-3t-dc-fault", "interopera-5t",
            "interopera-5t-dc-fault", "kundur-dc", "promotion-dc");

    /** Every example written, or refused naming what it holds that is not written yet; the written ones pinned. */
    @Test
    void writesEachExampleOrRefusesItByName(@TempDir Path tempDir) {
        Map<String, Integer> reasons = new TreeMap<>();
        SoftAssertions softly = new SoftAssertions();
        List<String> written = new java.util.ArrayList<>();
        for (ExampleCatalogue.Example example : ExampleCatalogue.examples()) {
            Path directory = tempDir.resolve(example.name().replaceAll("[^A-Za-z0-9]+", "-"));
            withIntermediateNetwork(ready(example), directory, network -> {
                List<String> refused = EmtpNetlistWriter.unsupported(network);
                if (refused.isEmpty()) {
                    written.add(example.name());
                    softly.assertThat(EmtpNetlistWriter.write(network, directory, settings(network))).as("%s written", example.name()).exists();
                } else {
                    softly.assertThatThrownBy(() -> EmtpNetlistWriter.write(network, directory, settings(network))).as("%s refused", example.name())
                            .isInstanceOf(PowsyblException.class).hasMessageContaining(refused.get(0));
                    refused.forEach(reason -> reasons.merge(reason.replaceAll("'[^']*'", "'*'"), 1, Integer::sum));
                }
            });
        }
        reasons.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue())
                .forEach(e -> System.out.printf(Locale.ROOT, "%3d x %s%n", e.getValue(), e.getKey()));
        System.out.printf(Locale.ROOT, "%d of %d examples written%n", written.size(), ExampleCatalogue.examples().size());
        softly.assertThat(written).as("the examples written").containsExactlyInAnyOrderElementsOf(WRITTEN);
        softly.assertAll();
        assertThatThrownBy(() -> EmtpNetlistWriter.write(ready(example("createTwoBusNetwork")), tempDir.resolve("bare"),
                SETTINGS)).hasMessageContaining("is neither an infinite bus nor a synchronous machine");
        assertThatThrownBy(() -> EmtpNetlistWriter.write(ready(example("vsc-monopole-infinite-buses-2-described-transformers")),
                tempDir.resolve("described"), SETTINGS)).as("the input network, its converters describing their transformers")
                .hasMessageContaining("the intermediate network completes the converters and plants [VSC1, VSC2]")
                .hasMessageContaining("write it from its intermediate network (load flow 2)");
    }

    /** {@code action} on {@code network}'s intermediate network, as the pipeline writes its exports - the network itself when nothing
     * completes it -, {@code network} put back as its load flow left it. */
    private static void withIntermediateNetwork(Network network, Path directory, Consumer<Network> action) {
        try {
            Files.createDirectories(directory);
            EmtNetworkPreprocessor.intermediateNetworkScope(LocalComputationManager.getDefault()).write(network, directory, intermediate -> {
                action.accept(intermediate.network());
                return null;
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The examples written, run live on their load flow - but a coupled line's bench with a conductor open, which the balanced load flow
     * knows nothing of: {@code EmtpCoupledLineTest} holds those to their closed form. */
    static List<String> written() {
        return WRITTEN.stream().filter(name -> !(name.startsWith("createCoupledLine") && name.contains("(true"))).filter(name -> !IEEE_118.equals(name))
                .toList();
    }

    /** Upstream's IEEE 118-bus study ({@code d6d6038a}): at 60 Hz, which this class's runs at 50 Hz are not - run in {@link
     * EmtpIeee118Test}, and in PSCAD Professional, as upstream asks, in {@code PscadProIeee118Test}. */
    private static final String IEEE_118 = "ieee118";

    /** The one example held looser: its magnetizing admittance 1.6 times rated (G 3.3e-4 S, B -1e-3 S), which the writer hangs mid-T as
     * ATP's deck does and the load flow does not - 1.0e-2 pu and 0.087 degree off it (2026-11-14), where upstream holds ATP to running
     * cleanly alone; {@link EmtpTransformerTest}'s magnetized transformer, its current a real one's, within 1e-4. */
    private static final String MAGNETIZED_AND_TAPPED = "createThreeBusNetworkWithTransformerMagnetizingBranchAndTap";
    /** Upstream's described transformers given a saturable core ({@code 37014e49}) and a 15% leakage ({@code 6394fb99}). */
    private static final String SATURABLE_DESCRIBED = "vsc-monopole-infinite-buses-2-saturable-described-transformers";

    /** The one example off its load flow by construction: its {@code Ground} earths B2 solidly, phase by phase, as ATP's deck does, where
     * the load flow knows nothing of it - B2 held at earth instead, within 1% of its voltage. */
    private static final String GROUNDED = "createTwoBusNetworkWithGround";
    /** An arrester undersized on purpose, clamping B2 below its load flow: held to its curve by {@link EmtpZnOArresterTest} instead. */
    private static final String CLAMPING = "createTwoBusNetworkWithClampingZnOArrester";

    /**
     * Each example written, run live: every bus within 1e-4 pu and 0.01 degree of the load flow, displaced by its vector group, in EMTP's
     * steady state and its last period - but {@link #MAGNETIZED_AND_TAPPED}, and {@link #GROUNDED}, its bus earthed. Kept in {@code
     * target/emtp/example-*}.
     *
     * <p>Run 2026-11-14, the 32 in some 30 s: every bus within 4.5e-5 pu and 2.3e-3 degree - TGOV1's machine's angle the farthest, its
     * governor's droop on the speed's settling -, but the magnetized and tapped transformer's, 1.0e-2 pu and 0.087 degree; the grounded
     * B2 at 2.5e-4 of its voltage; the open ends' within 8.3e-6 pu.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("written")
    @Tag("emtp")
    void anExampleWrittenRunsOnItsLoadFlow(String name) {
        withIntermediateNetwork(ready(example(name)), directory(name), network -> runsOnItsLoadFlow(name, network));
    }

    /** {@code network}, example {@code name}'s or its intermediate network, run and held to its load flow. */
    private static void runsOnItsLoadFlow(String name, Network network) {
        EmtpRunner.Run run = EmtpRunner.run(EmtpNetlists.write(network, directory(name),
                settings(network)), EmtpSettings.defaults());
        VectorGroupOffsets offsets = VectorGroupOffsets.of(network);
        ElectricalNodes nodes = ElectricalNodes.of(network);
        boolean bergeron = network.getLineStream().anyMatch(l -> l.getExtension(BergeronLineModel.class) != null);
        EmtpOutput output = run.output();
        EmtpSteadyState steadyState = run.steadyState();
        double[] last = {SETTINGS.stopTimeSeconds() - 1.0 / FREQUENCY, SETTINGS.stopTimeSeconds()};
        SoftAssertions softly = new SoftAssertions();
        double worstPu = 0.0;
        double worstDegrees = 0.0;
        // The saturated machine's field started on the exponential curve, EMTP reading it piecewise-linearly: 1.0e-4 off through its
        // proportional regulator.
        // The OEL1B examples' limit (2.1) under the load flow's field current (2.67): their limiter picks up by design, its smooth steps
        // drawing the machine 1.5e-4 pu off within 0.2 s, as in the other backends.
        // The network-scale studies' converters, from their load flow, still settling at 0.2 s - their stations' buses up to 3.5e-4 pu and
        // 0.082 degree off it (run 2026-11-26) -: their studies hold them through their events.
        boolean study = STUDIES.contains(name);
        // A DC grid with no V_DC converter, its droop stations sharing the losses the load flow does not know - its DC voltages down, the
        // stations along their droops -: InterOPERA's buses settled 1.2e-3 pu and 0.14 degree off it, EMTP's steady state 7.1e-4, PSCAD
        // Professional alike (2026-12-03). InterOPERA 5T's buses 1.2e-3 pu and 0.11 degree off (2026-12-09), its cables distributed
        // lines (EmtpInterOperaFiveTerminalTest).
        boolean droopShared = network.getVoltageSourceConverterCount() > 0 && network.getVoltageSourceConverterStream()
                .noneMatch(c -> c.getControlMode() == com.powsybl.iidm.network.AcDcConverter.ControlMode.V_DC);
        // The described transformers' saturable cores on EMTDC's curve, which load flow 2 takes as their linear magnetizing branch: under
        // a flux of 1 pu crest the curve's fundamental is 0.68 of the linear current, each core drawing some 0.3% of its rating less -
        // the buses 3.9e-4 pu off and within 0.041 degree, the last period's included, behind their 15% leakage (run 2026-12-08; 3.5e-4
        // pu at the 2.1% leakage before upstream's 6394fb99), as upstream's PSCAD restart of a saturable core settles 2.1e-4 off its
        // phasor steady state ("the curve's lesser current", its e198de6c).
        boolean saturableDescribed = SATURABLE_DESCRIBED.equals(name);
        double pu = MAGNETIZED_AND_TAPPED.equals(name) ? 1.5e-2 : name.startsWith("createTwoBusNetworkWithOel1B") ? 3.0e-4
                : "createTwoBusNetworkWithSaturatedMachine".equals(name) ? 2.0e-4 : droopShared ? 1.5e-3 : study || saturableDescribed ? 5.0e-4
                : 1.0e-4;
        // The machine brought onto the load flow by upstream's pre-initialisation wrapper (d6df9893), its power settled 3.7e-5 pu off the
        // load flow's, as in every backend: no governor, it swings off it slowly - its buses 0.016 degree off at 0.2 s (2026-12-17), 0.023
        // off the machine initialised by its own data at 0.78 s (EmtpBlackBoxTest).
        boolean preInitialisedMachine = "createTwoBusNetworkWithPreInitialisedBlackBoxMachine".equals(name);
        double degrees = MAGNETIZED_AND_TAPPED.equals(name) ? 0.1 : droopShared ? 0.2 : study ? 0.1 : saturableDescribed || preInitialisedMachine ? 0.02
                : 0.01;
        for (Bus bus : network.getBusBreakerView().getBuses()) {
            if (Double.isNaN(bus.getV())) {
                continue;
            }
            double crest = bus.getV() * 1.0e3 * Math.sqrt(2.0 / 3.0);
            double angle = bus.getAngle() + offsets.degrees(bus);
            // A bus a closed switch joins to another is that one's node.
            String nodeBus = nodes.representativeId(bus.getId());
            EmtpSteadyState.Phasor phasor = steadyState.voltage(EmtpNetlistWriter.node(nodeBus, 'a')).orElseThrow();
            var fundamental = output.fundamentalPhasor(EmtpNetlistWriter.voltageScope(nodeBus, 'A'), FREQUENCY, last[0], last[1]);
            if (CLAMPING.equals(name)) {
                continue;
            }
            if (GROUNDED.equals(name)) {
                if ("B2".equals(bus.getId())) {
                    System.out.printf(Locale.ROOT, "%s: B2 at %.2e of its voltage, %.2e the last period%n", name, phasor.magnitude() / crest,
                            fundamental.magnitude() / crest);
                    softly.assertThat(phasor.magnitude() / crest).as("%s, B2 earthed, steady state", name).isLessThan(0.01);
                    softly.assertThat(fundamental.magnitude() / crest).as("%s, B2 earthed, last period", name).isLessThan(0.01);
                }
                continue;
            }
            if (bergeron) {
                // A Bergeron line is not the load flow's pi - its surge impedance and travel time are its own data (on upstream's benches
                // 320 ohm and 0.33 ms: 33 ohm and 3.2e-4 S against the pi's 40 ohm and none) -: its run held to EMTP's own steady state.
                crest = phasor.magnitude();
                angle = phasor.angleDegrees();
            }
            double[] errors = {phasor.magnitude() / crest - 1.0, Math.IEEEremainder(phasor.angleDegrees() - angle, 360.0),
                fundamental.magnitude() / crest - 1.0, Math.IEEEremainder(-Math.toDegrees(fundamental.angleRadians()) - angle, 360.0)};
            worstPu = Math.max(worstPu, Math.max(Math.abs(errors[0]), Math.abs(errors[2])));
            worstDegrees = Math.max(worstDegrees, Math.max(Math.abs(errors[1]), Math.abs(errors[3])));
            softly.assertThat(errors[0]).as("%s, %s's steady state, pu", name, bus.getId()).isCloseTo(0.0, within(pu));
            softly.assertThat(errors[1]).as("%s, %s's steady state, degrees", name, bus.getId()).isCloseTo(0.0, within(degrees));
            // On the machine's bench, the machine starts on the pi's load flow, not on its Bergeron line's: 2.6e-3 pu and 0.097 degree off
            // EMTP's steady state the last period (run 2026-11-15); the benches on an ideal source within the usual.
            double lastPu = bergeron ? 5.0e-3 : pu;
            softly.assertThat(errors[2]).as("%s, %s's last period, pu", name, bus.getId()).isCloseTo(0.0, within(lastPu));
            // A VSC example's DC voltage station carries the converters' reactor losses (2.6e-3 pu of a 250 MVA converter's, 0.65 MW), which
            // the load flow leaves out: its converter bus 0.02 to 0.03 degree off behind a converter transformer, and vsc-monopole's and
            // vsc-monopole-2's machines, free of any governor, slowing down - their angles 0.04 degree off at 0.2 s, 0.18 at 0.8 s (runs
            // 2026-11-14). Their steady state within 0.01. CIGRE DCS2's VSC stations alike: 0.031 degree at its offshore buses (2026-11-15).
            double lastDegrees = bergeron || droopShared ? 0.2 : name.startsWith("vsc-") || name.startsWith("cigre-dcs2") ? 0.05 : degrees;
            softly.assertThat(errors[3]).as("%s, %s's last period, degrees", name, bus.getId()).isCloseTo(0.0, within(lastDegrees));
        }
        System.out.printf(Locale.ROOT, "%s: buses within %.1e pu and %.1e degree%n", name, worstPu, worstDegrees);
        softly.assertAll();
    }

    /** {@link #SETTINGS}, at its black boxes' own sample time if a binary of {@code network} cannot run at its step - EPRI's {@code
     * ibr2.dll}, sampled faster, at 10 us -, as upstream's Kestrel and PSCAD coverage write such a bench; one sampled every whole number of
     * its steps runs at it, through upstream's rate wrapper. */
    static EmtpSimulationSettings settings(Network network) {
        return java.util.stream.Stream.concat(network.getVoltageSourceConverterStream().map(BlackBoxModels::of),
                        network.getGeneratorStream().map(BlackBoxModels::of))
                .filter(java.util.Objects::nonNull).filter(model -> BlackBoxRate.ratio(model, SETTINGS.timeStepSeconds()) == 0)
                .map(model -> model.getSampleTime()).findFirst().map(sample -> new EmtpSimulationSettings(sample, SETTINGS.stopTimeSeconds(), FREQUENCY))
                .orElse(SETTINGS);
    }

    /** Where example {@code name} is written and run live. */
    private static Path directory(String name) {
        return Path.of("target", "emtp", "example-" + name.replaceAll("[^A-Za-z0-9]+", "-"));
    }

    private static ExampleCatalogue.Example example(String name) {
        return ExampleCatalogue.examples().stream().filter(e -> e.name().equals(name)).findFirst().orElseThrow();
    }

    /** The example on its load flow, as upstream's coverage tests ready it: a bench of files, or a network with a DC side, through the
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
