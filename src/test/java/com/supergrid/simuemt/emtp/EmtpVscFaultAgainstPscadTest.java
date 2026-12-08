/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.TwoWindingsTransformer;
import com.powsybl.iidm.network.extensions.TwoWindingsTransformerFortescueAdder;
import com.powsybl.iidm.network.extensions.WindingConnectionType;
import com.powsybl.simuemt.extensions.circuit.NumericalAids;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.event.ConverterBlocking;
import com.powsybl.simuemt.extensions.event.ConverterDeblocking;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
import com.powsybl.simuemt.extensions.event.DcFault;
import com.powsybl.simuemt.extensions.event.DcSwitchOperation;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.FaultClearing;
import com.powsybl.simuemt.extensions.hvdc.DcChopperModel;
import com.powsybl.simuemt.extensions.hvdc.OvercurrentProtection;
import com.powsybl.simuemt.extensions.hvdc.VscProtectionModel;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadOutput;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.pscad.PscadSwitching;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import com.supergrid.simuemt.pscadpro.PscadProSettings;
import com.supergrid.simuemt.pscadpro.PscadProSimulation;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.DoubleFunction;
import java.util.function.DoubleUnaryOperator;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.within;

/**
 * The converters through a fault at B2, VSC2's bus - the one holding the DC voltage -, through 5 ohm for 100 ms, run in EMTP from its
 * steady state and in PSCAD Professional from rest, the fault 2 s later there, once its converters are let go and settled. Each
 * converter's measured P, Q, AC and DC voltages - the same lag on both sides, on the positive sequence once the control separates
 * them - held to PSCAD's window by window, from 50 ms before the fault to 400 ms after. Every window written to {@code
 * target/emtp/<case>-against-pscad.csv}.
 *
 * <p>Step 1's: {@code vsc-monopole-infinite-buses-2}, single-sequence controls, through a three-phase fault to earth, by 5 ms windows.
 * Step 2's: {@code vsc-monopole-infinite-buses}, its controls separating the sequences (DDSRF, its PLL on the positive sequence, a
 * current loop per sequence suppressing the negative one), through a fault of phase a to earth, by 10 ms windows - a period of the
 * twice-frequency ripple the unbalance leaves on the powers.
 *
 * <p>Run 2026-11-14, 40 s the two: VSC2's AC voltage down to 0.204 pu in both, its power from 0.29 to -1.09 pu and its reactive power
 * to -1.04 pu, its DC voltage up to 1.080 pu; settled, every channel within 2.3e-4 pu of PSCAD's (VSC2's Q), through the fault and the
 * recovery within 1.1e-2 pu (VSC2's Q), 7.4e-3 (VSC2's P), the DC voltages 4.8e-4. The unbalanced fault, 73 s the two cases: VSC2's
 * positive-sequence voltage down to 0.692 pu in both, past its ride-through's 0.9, its power from -0.63 to -0.96 pu; settled within
 * 1.0e-4 pu, through the fault within 2.4e-3 pu (VSC2's P), 1.5e-3 (VSC2's AC voltage), the DC voltages 2.2e-4.
 *
 * <p>Tagged {@code emtp} and {@code pscad}: run with {@code mvn test -Pemtp,pscad}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("emtp")
@Tag("pscad")
public class EmtpVscFaultAgainstPscadTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    private static final double EMTP_FAULT = 0.3;
    /** PSCAD runs from rest: its converters let go at 2 s, the fault 2 s on from EMTP's. */
    static final double PSCAD_SHIFT = 2.0;
    private static final double DURATION = 0.1;
    /** A grid-forming bench's PSCAD shift: from rest, its virtual machine settles in 4.5 s. */
    private static final double GRID_FORMING_SHIFT = 4.5;
    private static final double OHMS = 5.0;
    private static final List<Channel> MONOPOLE = converters("VSC1", "VSC2");
    /** Per channel, pu: before the fault and in the last 100 ms, then through the fault and the recovery. */
    private static final double SETTLED_TOLERANCE = 1.0e-3;
    private static final double TRANSIENT_TOLERANCE = 0.02;

    /** A channel compared: its EMTP scope, PSCAD's, the base both are divided by. */
    public record Channel(String label, String emtp, String pscad, double base) {
    }

    @Test
    void aFaultAtB2RunsInEmtpAsInPscadProfessional() throws IOException {
        compare("vsc-monopole-infinite-buses-2", start -> List.of(fault("ABC", start)), MONOPOLE, "vsc-fault", 5.0e-3, SETTLED_TOLERANCE,
                TRANSIENT_TOLERANCE, true);
    }

    /**
     * Upstream's example 2 with its converters' YNd11 transformers described on them ({@code -described-transformers}, {@code 3fde71ed}),
     * written from its intermediate network as the pipeline writes it - each converter made again behind its transformer, on its valve side
     * -, and those transformers given a saturable core ({@code -saturable-described-transformers}, {@code 37014e49}, at a converter
     * transformer's 15% leakage since {@code 6394fb99}): step 1's three-phase fault at B2, by 5 ms windows. PSCAD from rest, as step 1's,
     * the saturable bench from its load flow ({@code PscadProSimulation#runFromSteadyState}): from rest, the inrush leaves its cores a DC
     * flux that hardly decays. Even so, PSCAD's restart keeps what its template's 10 s left of that flux, and the fault leaves EMTP's cores
     * some too: the cores' even harmonics put a 50 Hz ripple of 1e-3 pu on the powers and voltages, which 5 ms windows would carry -
     * 1.9e-3 pu apart in the steady state -, so the saturable bench by windows of a period, 20 ms.
     *
     * <p>Run 2026-12-08, 107 s the two: the described bench settled within 6.0e-5 pu of PSCAD's (VSC2's power), through the fault and the
     * recovery within 1.1e-2 (VSC2's Q), 5.9e-3 (VSC2's AC voltage), the DC voltages 1.8e-4 - step 1's figures; the saturable bench
     * settled within 7.0e-4 (VSC2's AC voltage), through the fault 7.5e-3 (VSC2's Q), the DC voltages 1.7e-4.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"vsc-monopole-infinite-buses-2-described-transformers", "vsc-monopole-infinite-buses-2-saturable-described-transformers"})
    void aFaultAtB2BehindDescribedTransformersRunsInEmtpAsInPscadProfessional(String bench) throws IOException {
        boolean saturable = bench.contains("saturable");
        String name = saturable ? "vsc-saturable-described-fault" : "vsc-described-fault";
        Path directory = Files.createDirectories(Path.of("target", "emtp", name, "intermediate"));
        EmtNetworkPreprocessor.intermediateNetworkScope(LocalComputationManager.getDefault()).write(EmtpVoltageSourceConverterTest.bench(bench),
                directory, intermediate -> {
                compare(intermediate::network, start -> List.of(fault("ABC", start)), MONOPOLE, name, saturable ? 20.0e-3 : 5.0e-3, SETTLED_TOLERANCE,
                        TRANSIENT_TOLERANCE, true, saturable ? 0.0 : PSCAD_SHIFT, PscadSwitching.INTERPOLATED, TIME_STEP, Map.of(), saturable);
                return null;
            });
    }

    @Test
    void anUnbalancedFaultAtB2RunsInEmtpAsInPscadProfessionalThroughTheSequences() throws IOException {
        compare("vsc-monopole-infinite-buses", start -> List.of(fault("A", start)), MONOPOLE, "vsc-unbalanced-fault", 10.0e-3, SETTLED_TOLERANCE,
                TRANSIENT_TOLERANCE, true);
    }

    /**
     * The same on {@code vsc-monopole-infinite-buses-metallic-return}, station 2's ground taken away, its return DCLR, 5 ohm and 0.3 H, from
     * DC1G to DC2G: the reference {@code PscadProMetallicReturnTest} holds PSCAD Professional to after the clearing since upstream's {@code
     * 1f71cc38} - the DC side's power the whole EMF's into the current, which upstream's ATP means, taken before it, are not. Each converter
     * and DC2P, DC2G, by 10 ms windows.
     *
     * <p>Run 2026-12-04, 2.5 minutes with PROMOTioN's: settled within 3.4e-4 pu of PSCAD's (VSC1's power), through the fault and the
     * recovery within 2.3e-3 (VSC2's power), DC2G within 6.4e-5 - 32 V -, DC2P 2.0e-4.
     */
    @Test
    void anUnbalancedFaultAtB2RunsInEmtpAsInPscadProfessionalOnAMetallicReturn() throws IOException {
        List<Channel> channels = new ArrayList<>(MONOPOLE);
        for (String node : List.of("DC2P", "DC2G")) {
            channels.add(new Channel(node, EmtpVoltageSourceConverters.dcVoltageScope(node), "V_" + node, 500.0e3));
        }
        compare("vsc-monopole-infinite-buses-metallic-return", start -> List.of(fault("A", start)), channels, "vsc-metallic-return-fault", 10.0e-3,
                SETTLED_TOLERANCE, TRANSIENT_TOLERANCE, true);
    }

    /**
     * Step 3's: {@code vsc-three-terminal-dc-breaker}, its three stations on their DC voltage droops, DC2L - DCL2's end behind the hybrid
     * breaker DCB - faulted to earth through 10 ohm for good, DCB ordered open 3 ms on: its ZnO absorber taking the line's current down,
     * VSC3 left alone on the faulted line, VSC1 and VSC2 on their droops - swinging against each other between 0.3 and 0.8 pu, the DC
     * voltage between 0.83 and 1.16 pu, still 450 ms on in both: held to PSCAD's through to the end as through the fault, settled before
     * it alone. Each station's measurements and the DC nodes' voltages, by 5 ms windows.
     *
     * <p>Run 2026-11-14, 60 s the two: within 1.1e-2 pu of PSCAD's through the fault and the swing (VSC2's P, 1.03e-2), the DC nodes'
     * voltages within 5.3e-3 (DC2L, held near 0.085 pu by the fault, VSC3 at 1.09 pu of power into it on its current limit).
     */
    @Test
    void aDcFaultClearedByTheHybridBreakerRunsInEmtpAsInPscadProfessional() throws IOException {
        List<Channel> channels = new ArrayList<>(converters("VSC1", "VSC2", "VSC3"));
        for (String node : List.of("DC1P", "DC2P", "DC2L", "DC3P")) {
            channels.add(new Channel(node, EmtpVoltageSourceConverters.dcVoltageScope(node), "V_" + node, 500.0e3));
        }
        compare("vsc-three-terminal-dc-breaker", start -> List.of(new DcFault("FDC", "DC2L", 10.0, start, start + 10.0),
                DcSwitchOperation.opening("DCB", start + 3.0e-3)), channels, "vsc-dc-breaker", 5.0e-3, SETTLED_TOLERANCE, TRANSIENT_TOLERANCE, false);
    }

    /**
     * Step 4's first: the same, {@code vsc-three-terminal-dc-breaker-mmc}, its stations averaged MMCs - each equivalent capacitor behind two
     * thirds of an arm, its DC voltage measured at its DC terminal. VSC3, alone on the faulted line, its DC voltage down to its 0.1 pu
     * floor, its terminal DC3P ringing between 0.03 and 0.16 pu window to window behind its arms: held within 2.5e-2 pu there.
     *
     * <p>Run 2026-11-14, 44 s the two: every station within 8.1e-3 pu of PSCAD's (VSC2's P), VSC3's power within 7.9e-4; the DC nodes
     * within 6.7e-3 but DC3P, 2.1e-2, and VSC3's measured DC voltage, 1.9e-2 - the ringing's phase; settled within 1e-4.
     */
    @Test
    void aDcFaultClearedByTheHybridBreakerBetweenMmcsRunsInEmtpAsInPscadProfessional() throws IOException {
        List<Channel> channels = new ArrayList<>(converters("VSC1", "VSC2", "VSC3"));
        for (String node : List.of("DC1P", "DC2P", "DC2L", "DC3P")) {
            channels.add(new Channel(node, EmtpVoltageSourceConverters.dcVoltageScope(node), "V_" + node, 500.0e3));
        }
        compare("vsc-three-terminal-dc-breaker-mmc", start -> List.of(new DcFault("FDC", "DC2L", 10.0, start, start + 10.0),
                DcSwitchOperation.opening("DCB", start + 3.0e-3)), channels, "vsc-dc-breaker-mmc", 5.0e-3, SETTLED_TOLERANCE, 0.025, false);
    }

    /**
     * Step 4's second: {@code vsc-monopole-infinite-buses-3}, VSC2 grid-forming - a virtual synchronous machine (H 5 s, D 20), its swing
     * damped, its power reference less its DC voltage's droop, a steady-state current limit holding its angle to a PLL's - through the
     * three-phase fault at B2, its bus, by 5 ms windows. PSCAD's fault 4.5 s on from EMTP's: from rest, the virtual machine's slow swing
     * is not settled by 2.3 s (VSC2 4e-3 pu off); still recovering at the end in both, held through to it as through the fault.
     *
     * <p>Run 2026-12-07 (the current limit's direction upstream's {@code 6f9178d1} in both, EMTP's virtual admittance stepped as the
     * DLL's): settled before the fault within 2.3e-4 pu of PSCAD's; through it and the recovery within 1.26e-2 (VSC2's P), 4.4e-3 (VSC2's
     * Q), the DC voltages 5.7e-4.
     */
    @Test
    void aFaultAtAGridFormingConvertersBusRunsInEmtpAsInPscadProfessional() throws IOException {
        compare("vsc-monopole-infinite-buses-3", start -> List.of(fault("ABC", start)), MONOPOLE, "vsc-grid-forming-fault", 5.0e-3, SETTLED_TOLERANCE,
                TRANSIENT_TOLERANCE, false, GRID_FORMING_SHIFT);
    }

    /**
     * Step 4's third: {@code vsc-three-terminal-all-droop}, its three stations on their DC voltage droops behind their converter
     * transformers, VSC1 blocked: its EMFs cut at their currents' zeros, its valves left to a diode bridge idle above the AC side's crest;
     * VSC2 and VSC3 taking its share along their curves. By 5 ms windows.
     *
     * <p>Run 2026-11-15, 47 s the two: within 5.5e-3 pu of PSCAD's through the blocking (VSC1's power), VSC2's and VSC3's within 1.9e-3,
     * the DC voltages 4.2e-4; settled within 1.8e-4. VSC1 blocked draws what its bridge's snubbers and grading resistors do, 2e-4 pu and
     * -2.8e-3 of reactive power, in both.
     */
    @Test
    void aBlockedConverterRunsInEmtpAsInPscadProfessional() throws IOException {
        List<Channel> channels = new ArrayList<>(converters("VSC1", "VSC2", "VSC3"));
        for (String node : List.of("DC1P", "DC2P", "DC3P")) {
            channels.add(new Channel(node, EmtpVoltageSourceConverters.dcVoltageScope(node), "V_" + node, 500.0e3));
        }
        compare("vsc-three-terminal-all-droop", start -> List.of(new ConverterBlocking("VSC1", start)), channels, "vsc-blocking", 5.0e-3,
                SETTLED_TOLERANCE, TRANSIENT_TOLERANCE, false);
    }

    /**
     * The same, VSC1 deblocked 200 ms later: its EMFs made again onto its reactors, its valves' switches opened, its controls' integrals
     * restarted from 0 - its current references from 0, its power back on its droop.
     *
     * <p>Run 2026-11-15, 44 s the two: VSC1's power from 2e-4 pu back to 0.40 within 50 ms in both; within 5.8e-3 pu of PSCAD's through
     * the blocking and the deblocking (VSC1's power), the DC voltages 7e-4; settled within 1.8e-4.
     */
    @Test
    void aDeblockedConverterRunsInEmtpAsInPscadProfessional() throws IOException {
        List<Channel> channels = new ArrayList<>(converters("VSC1", "VSC2", "VSC3"));
        for (String node : List.of("DC1P", "DC2P", "DC3P")) {
            channels.add(new Channel(node, EmtpVoltageSourceConverters.dcVoltageScope(node), "V_" + node, 500.0e3));
        }
        compare("vsc-three-terminal-all-droop", start -> List.of(new ConverterBlocking("VSC1", start), new ConverterDeblocking("VSC1", start + 0.2)),
                channels, "vsc-deblocking", 5.0e-3, SETTLED_TOLERANCE, TRANSIENT_TOLERANCE, false);
    }

    /**
     * Upstream's {@code BackendComparisonTest#allThreeBackendsCarryABipoleOnAsAMonopoleOnceAPoleIsLost}: the bipole behind its converter
     * transformers, its negative pole's two converters blocked ({@code converter-blocking-vsc1n-vsc2n-0.3}) - the positive pole carried on
     * as a monopole returning through earth, the negative pole's converters idle diode bridges, the isolated negative pole discharging
     * through them. Its four converters' powers, VSC1P's DC voltage and DC1N's by 20 ms windows, upstream's. PSCAD's blocking 2 s on from
     * EMTP's, after its converters are let go.
     *
     * <p>Run 2026-11-17, 38 s the two: settled within 8.7e-4 pu of PSCAD's (DC1N); through the blocking VSC1N's power within 1.3e-3 pu,
     * the other converters' 2.1e-4, VSC1P's DC voltage 1.5e-5, DC1N 8.8e-4 - 440 V, upstream holding ATP, Xyce and Kestrel to 500 V.
     */
    @Test
    void aBipoleLosingItsNegativePoleRunsInEmtpAsInPscadProfessional() throws IOException {
        List<Channel> channels = new ArrayList<>();
        for (String id : List.of("VSC1P", "VSC1N", "VSC2P", "VSC2N")) {
            channels.add(new Channel(id + "_P", "control:" + id + "_P", id + "_P", 1.0));
        }
        channels.add(new Channel("VSC1P_VDC", "control:VSC1P_VDC", "VSC1P_VDC", 1.0));
        channels.add(new Channel("DC1N", EmtpVoltageSourceConverters.dcVoltageScope("DC1N"), "V_DC1N", 500.0e3));
        compare(() -> EmtpVoltageSourceConverterTest.bench("vsc-bipole-converter-transformers"), start -> List.of(new ConverterBlocking("VSC1N", start),
                new ConverterBlocking("VSC2N", start)), channels, "bipole-pole-loss", 0.02, SETTLED_TOLERANCE, TRANSIENT_TOLERANCE, true, PSCAD_SHIFT,
                PscadSwitching.INTERPOLATED);
    }

    /**
     * Upstream's {@code a98e0e9a}: a symmetric monopole's MMC, its equivalent capacitor's midpoint earthed, blocked behind diodes on both
     * sides in PSCAD - its return-side plate on a node of its own, behind a diode into the return, as ATP's, Xyce's, Kestrel's and EMTP's -,
     * which upstream only writes, past PSCAD Free's size. {@code vsc-symmetric-monopole-mmc}, VSC2 blocked: its stations by 5 ms windows,
     * against EMTP, PSCAD's blocking 2 s on.
     *
     * <p>Run 2026-11-18, 49 s the two: settled within 9.2e-5 pu of PSCAD's; through the blocking within 2.8e-3 (VSC2's power), the DC
     * voltages 4.9e-4.
     */
    @Test
    void aSymmetricMonopolesMmcBlockedBehindDiodesRunsInEmtpAsInPscadProfessional() throws IOException {
        compare("vsc-symmetric-monopole-mmc", start -> List.of(new ConverterBlocking("VSC2", start)), converters("VSC1", "VSC2"), "mmc-symmetric-blocked", 5.0e-3,
                SETTLED_TOLERANCE, TRANSIENT_TOLERANCE, false);
    }

    /**
     * Upstream's {@code dc-fault-protected} ({@link EmtpVoltageSourceConverterTest#protectedWithDcReactors}): example 4's stations with their
     * DC reactors, protected at 2 pu, through a solid fault on DC3P from the fault to the end, blocked in turn by their protections and
     * feeding the fault through their bridges - by 200 ms windows, as upstream holds PSCAD, ATP and Kestrel to one another on it: the
     * bridges' conduction a chatter no two solvers share window by 5 ms window. The running flags by the same windows.
     *
     * <p>Run 2026-11-15, 40 s the two: the running flags identical - each protection tripping on the same step, ATP's 0.85, 4.67 and 9.93
     * ms after the fault for VSC3, VSC2 and VSC1 ({@link EmtpVoltageSourceConverterTest#theStationsProtectionsBlockThemOnASolidDcFault});
     * every station within 1.5e-3 pu of PSCAD's, the DC voltages 3.6e-4. (Without the stations' 80 mH bridge inductance, left out at first,
     * the powers drawn into the fault stood 6% over PSCAD's.)
     */
    @Test
    void protectedConvertersTrippingOnADcFaultRunInEmtpAsInPscadProfessional() throws IOException {
        List<Channel> channels = new ArrayList<>(converters("VSC1", "VSC2", "VSC3"));
        for (String id : List.of("VSC1", "VSC2", "VSC3")) {
            channels.add(new Channel(id + "_RUN", "control:" + id + "_RUN", id + "_RUN", 1.0));
        }
        compare(EmtpVoltageSourceConverterTest::protectedWithDcReactors, start -> List.of(new DcFault("FDC", "DC3P", 0.0, start, start + 10.0)), channels,
                "vsc-protection", 0.2, SETTLED_TOLERANCE, 0.01, false, PSCAD_SHIFT, PscadSwitching.INTERPOLATED);
    }

    /**
     * The same on example 4's MMC stations ({@code mmc-protected}): each equivalent capacitor behind its diode once blocked.
     *
     * <p>Run 2026-11-15, 45 s the two: the running flags identical, every station within 1.8e-3 pu of PSCAD's (VSC3's power), the DC
     * voltages 2e-4.
     */
    @Test
    void protectedMmcsTrippingOnADcFaultRunInEmtpAsInPscadProfessional() throws IOException {
        List<Channel> channels = new ArrayList<>(converters("VSC1", "VSC2", "VSC3"));
        for (String id : List.of("VSC1", "VSC2", "VSC3")) {
            channels.add(new Channel(id + "_RUN", "control:" + id + "_RUN", id + "_RUN", 1.0));
        }
        compare(() -> {
            Network network = EmtpVoltageSourceConverterTest.bench("vsc-three-terminal-all-droop-mmc");
            network.getVoltageSourceConverters().forEach(c -> c.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.0, 0.0)));
            return network;
        }, start -> List.of(new DcFault("FDC", "DC3P", 0.0, start, start + 10.0)), channels, "mmc-protection", 0.2, SETTLED_TOLERANCE, 0.01, false,
                PSCAD_SHIFT, PscadSwitching.INTERPOLATED);
    }

    private static List<Channel> converters(String... ids) {
        List<Channel> channels = new ArrayList<>();
        for (String id : ids) {
            for (String quantity : List.of("_P", "_Q", "_VAC", "_VDC")) {
                channels.add(new Channel(id + quantity, "control:" + id + quantity, id + quantity, 1.0));
            }
        }
        return channels;
    }

    private static void compare(String bench, DoubleFunction<List<? extends EmtEvent>> events, List<Channel> channels, String name, double window,
                                double settledTolerance, double transientTolerance, boolean settlesAfter) throws IOException {
        compare(bench, events, channels, name, window, settledTolerance, transientTolerance, settlesAfter, PSCAD_SHIFT);
    }

    private static void compare(String bench, DoubleFunction<List<? extends EmtEvent>> events, List<Channel> channels, String name, double window,
                                double settledTolerance, double transientTolerance, boolean settlesAfter, double pscadShift) throws IOException {
        compare(() -> EmtpVoltageSourceConverterTest.bench(bench), events, channels, name, window, settledTolerance, transientTolerance, settlesAfter,
                pscadShift, PscadSwitching.INTERPOLATED);
    }

    /**
     * A grid-forming converter's protection: example 3 in full ({@link #protectedGridForming}), its grid-following VSC1 and its grid-forming
     * VSC2 both protected at 2 pu, through a solid fault on DC2P, VSC2's pole, from the fault to the end - each blocked by its protection,
     * VSC2's virtual machine with it, its integrals held. Each protection tripping within 0.1 ms of PSCAD's, on the same step for VSC2; by 200
     * ms windows, as the protected stations of example 4, the running flags by the same windows. PSCAD's fault 4.5 s on from EMTP's, as the
     * grid-forming bench's through an AC fault: from rest, PSCAD leaves VSC2 off the load flow along its virtual machine's slow swing - 2.2e-2
     * pu at the fault, as {@code PscadProExampleCoverageTest} finds it (0.026 at 7 s), its snapshot no better -, where EMTP, from its steady
     * state, holds it within 2.2e-3 - which the windows through the fault carry.
     *
     * <p>Run 2026-11-17, 51 s the two: VSC2 tripping 0.02 ms after the fault in both, VSC1 2.02 ms after it, PSCAD's 1.94; through the
     * fault and after, every station within 7.0e-3 pu of PSCAD's (VSC1's power), the DC voltages 1.4e-4, the running flags 4e-4.
     */
    @Test
    void aProtectedGridFormingConverterTrippingOnADcFaultRunsInEmtpAsInPscadProfessional() throws IOException {
        String name = "gfm-protection";
        List<Channel> channels = new ArrayList<>(MONOPOLE);
        for (String id : List.of("VSC1", "VSC2")) {
            channels.add(new Channel(id + "_RUN", "control:" + id + "_RUN", id + "_RUN", 1.0));
        }
        compare(EmtpVscFaultAgainstPscadTest::protectedGridForming, start -> List.of(new DcFault("FDC", "DC2P", 0.0, start, start + 10.0)), channels,
                name, 0.2, SETTLED_TOLERANCE, 0.01, false, GRID_FORMING_SHIFT, PscadSwitching.INTERPOLATED);
        EmtpOutput emtp = EmtpOutput.read(Path.of("target", "emtp", name, "vsc_monopole_3_pj"), "vsc_monopole_3");
        PscadOutput pscad = PscadOutput.read(Path.of("target", "pscad", name, "vsc_monopole_3.if18"), "vsc_monopole_3");
        SoftAssertions softly = new SoftAssertions();
        for (String id : List.of("VSC1", "VSC2")) {
            double emtpTrip = tripAfter(t -> emtp.mean("control:" + id + "_RUN", t - TIME_STEP / 2, t + TIME_STEP / 2), EMTP_FAULT);
            double pscadTrip = tripAfter(t -> pscad.mean(id + "_RUN", t - TIME_STEP / 2, t + TIME_STEP / 2), EMTP_FAULT + GRID_FORMING_SHIFT);
            System.out.printf(Locale.ROOT, "%s: %s trips %.2f ms after the fault, PSCAD's %.2f%n", name, id, emtpTrip * 1.0e3, pscadTrip * 1.0e3);
            softly.assertThat(emtpTrip - pscadTrip).as("%s's trip against PSCAD's, s", id).isCloseTo(0.0, within(1.0e-4));
        }
        softly.assertAll();
    }

    /** How long after {@code fault} a running flag, read by {@code flag} at each step, first falls under 0.5; NaN if it never does in 50 ms. */
    private static double tripAfter(DoubleUnaryOperator flag, double fault) {
        for (double t = fault - TIME_STEP; t < fault + 0.05; t += TIME_STEP) {
            if (flag.applyAsDouble(t) < 0.5) {
                return t - fault;
            }
        }
        return Double.NaN;
    }

    /**
     * Example 3 in full, {@code vsc-monopole-3} - its grid-following VSC1 and its grid-forming VSC2 behind their converter transformers -,
     * each transformer wound as example 4's, earthed star on its grid side and star on its converter's, and both stations protected at 2
     * pu. Blockable, a two-level converter's EMFs sit on its DC midpoint, half its DC voltage above earth on this monopole: earthed on both
     * sides - the transformers' default -, the transformers would carry it as a zero-sequence DC current, which trips the protections
     * within 10 ms without a fault, as on the infinite buses' bench, the reactors to the buses all there is.
     */
    static Network protectedGridForming() {
        Network network = ExampleNetworks.readVscBench("vsc-monopole-3", EmtExtensionsXmlReader::readNetwork);
        for (String id : List.of("T1", "T2")) {
            TwoWindingsTransformer transformer = network.getTwoWindingsTransformer(id);
            transformer.newExtension(TwoWindingsTransformerFortescueAdder.class).withRz(transformer.getR()).withXz(transformer.getX())
                    .withConnectionType1(WindingConnectionType.Y_GROUNDED).withConnectionType2(WindingConnectionType.Y).withFreeFluxes(true).add();
        }
        network.getVoltageSourceConverters().forEach(c -> c.addExtension(VscProtectionModel.class, new OvercurrentProtection(2.0, 0.0)));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /**
     * Upstream's Kundur two-area system with its DC grid ({@code KundurDcNetwork}): its four machines with their exciters, PSSs and
     * TGOV1s, its three VSC stations and its wind park, through a solid three-phase fault at bus 7 for 100 ms, as its PSCAD study's
     * {@code kundur-dc-fault-b7} - PSCAD's 2.5 s, from rest. Its stations by 5 ms windows: settled within 1e-3 pu of PSCAD's, through the
     * fault and the recovery 3e-2 - the network's first comparison at its own scale, four machines swinging, PSCAD's from rest.
     *
     * <p>Run 2026-11-17, 56 s the two: settled within 6.5e-4 pu of PSCAD's; through the fault CS9 within 8e-3 pu and CSW 1.1e-3, the DC
     * voltages 1.4e-3; CS7, on the faulted bus, 1.3e-2 on its powers and 2.4e-2 on its AC voltage in the 5 ms its fault clears in - at
     * its currents' zeros, each solver's -, then within 1e-2, swinging with the machines (+4e-3 to -4e-3 by the end).
     */
    @Test
    void kundursTwoAreasWithTheirDcGridRunInEmtpAsInPscadProfessional() throws IOException {
        compare(() -> {
            Network network = EmtExtensionsXmlReader.readNetwork(EmtpVscFaultAgainstPscadTest.class.getResourceAsStream("/kundur-dc.xiidm"),
                    EmtpVscFaultAgainstPscadTest.class.getResourceAsStream("/kundur-dc-extensions.xml"));
            EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
            return network;
        }, start -> List.of(new BusFault("F", "B7", "ABC", true, 1.0, start, start + 0.1, FaultClearing.AT_CURRENT_ZERO)), converters("CS7", "CS9", "CSW"),
                "kundur-dc-fault-b7", 5.0e-3, SETTLED_TOLERANCE, 0.03, false, 2.2, PscadSwitching.INTERPOLATED);
    }

    /**
     * Upstream's IEEE 39-bus system with its DC grid ({@code Ieee39DcNetwork}): its ten machines with their exciters, PSSs and governors,
     * its four VSC stations and its wind park, two capacitive loads among its loads (L9, L24), through a solid three-phase fault at bus
     * 16, CS16's, for 100 ms, as its PSCAD study's {@code ieee39-dc-fault-b16} - PSCAD's 2.5 s, from rest. Its stations by 5 ms windows:
     * settled within 1e-3 pu of PSCAD's, through the fault and the recovery 3e-2, as Kundur's.
     *
     * <p>Run 2026-11-17, 105 s the two: settled within 4.6e-4 pu of PSCAD's; through the fault every station within 7.1e-3 pu - CS16's
     * reactive power, on the faulted bus, 2.7e-2 -, the DC voltages 5.6e-4.
     */
    @Test
    void ieee39WithItsDcGridRunsInEmtpAsInPscadProfessional() throws IOException {
        compare(() -> {
            Network network = EmtExtensionsXmlReader.readNetwork(EmtpVscFaultAgainstPscadTest.class.getResourceAsStream("/ieee39-dc.xiidm"),
                    EmtpVscFaultAgainstPscadTest.class.getResourceAsStream("/ieee39-dc-extensions.xml"));
            EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
            return network;
        }, start -> List.of(new BusFault("F", "B16", "ABC", true, 1.0, start, start + 0.1, FaultClearing.AT_CURRENT_ZERO)), converters("CS4", "CS16", "CS26",
                "CSW"), "ieee39-dc-fault-b16", 5.0e-3, SETTLED_TOLERANCE, 0.03, false, 2.2, PscadSwitching.INTERPOLATED);
    }

    /**
     * Upstream's PROMOTioN five-terminal benchmark ({@code PromotionDcNetwork}): its MMC stations - A1's and B1's choppers across their
     * DC terminals - and its wind parks, through a solid three-phase fault at A1's grid for 100 ms, as its PSCAD study's {@code
     * promotion-dc-ac-fault-a1}: A1's power gone, the DC voltages braked by A1's and B1's choppers. PSCAD's 2.3 s, from rest. Its stations
     * by 5 ms windows: settled within 2e-3 pu of PSCAD's - its DC grid's cables ringing a little in both before the fault -, through the
     * fault and the recovery 3e-2, as the AC networks'.
     *
     * <p>Run 2026-12-04, on upstream's bench - CB1's droop with its power loop's proportional gain of 0.8 since {@code 1f71cc38}: settled
     * within 1.14e-3 pu of PSCAD's (CA1's power), through the fault every station within 3.7e-3 but A1's reactive power, 2.2e-2. The
     * 2026-12-02 run's 25 Hz ringing of CB1's power, +-1.1e-2, was a stale copy of the bench in {@code target/test-classes}, its gain 0.
     *
     * <p>Run 2026-11-17, 52 s the two: settled within 4.0e-3 pu of PSCAD's (CB1's power), the rest 9.2e-4; through the fault every
     * station within 6e-3 but A1's reactive power, on the faulted bus, 2.4e-2; the DC voltages braked alike, within 7.4e-4.
     */
    @Test
    void promotionsChoppersBrakeItsDcVoltageInEmtpAsInPscadProfessional() throws IOException {
        compare(() -> {
            Network network = EmtExtensionsXmlReader.readNetwork(EmtpVscFaultAgainstPscadTest.class.getResourceAsStream("/promotion-dc.xiidm"),
                    EmtpVscFaultAgainstPscadTest.class.getResourceAsStream("/promotion-dc-extensions.xml"));
            EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
            return network;
        }, start -> List.of(new BusFault("F", "BGA1", "ABC", true, 1.0, start, start + 0.1, FaultClearing.AT_CURRENT_ZERO)), converters("CA1", "CB1", "CC2",
                "CD1", "CD2"), "promotion-dc-ac-fault-a1", 5.0e-3, 2.0e-3, 0.03, false, PSCAD_SHIFT, PscadSwitching.INTERPOLATED);
    }

    /**
     * InterOPERA's three terminals ({@code interopera-3t}) through its specifications' three-phase fault at NW's positive pole's connection
     * point, BANWP, 150 ms through 0.902 ohm, each phase cleared at its current's zero, as upstream's {@code InterOperaScenarioTest}:
     * CNWP riding it through on reactive current, its PLL frozen below 0.5 pu, its dynamic braking system latched as the pole rises past
     * 525 kV. PSCAD's 2.2 s on, from rest. Every converter, the poles' DC nodes and CNWP's braking system's power, by 20 ms windows:
     * PSCAD's offshore grid-forming CNEP and CNEN carry a 50 Hz ripple on their measured powers from rest, +-1.2e-2 pu, barely damped
     * (1.17e-2 half a second on) - a DC offset trapped in the offshore network, EMTP's steady state none -, which 5 ms windows read as a
     * 1.2e-2 gap, their means alike. Settled within 1e-4 pu, through the fault and the recovery 6e-3.
     *
     * <p>Run 2026-12-04, 70 s the two: settled within 1.4e-5 pu of PSCAD's; through the fault and the recovery the converters and the
     * DC nodes within 8.7e-4 (CSWP's power), CNWP's AC voltage 8.4e-4; CNWP's braking system's power within 4.2e-3, its latch set
     * some 0.6 ms apart.
     */
    @Test
    void interoperasPositivePoleRidesThroughAFaultAtNwInEmtpAsInPscadProfessional() throws IOException {
        compare(() -> interOpera(true), start -> List.of(new BusFault("FNW", "BANWP", "ABC", true, 0.902, start, start + 0.15,
                FaultClearing.AT_CURRENT_ZERO)), interOperaChannels(true), "interopera-fault-banwp", 20.0e-3, 1.0e-4, 6.0e-3, true, 2.2,
                PscadSwitching.INTERPOLATED);
    }

    /**
     * InterOPERA's offshore positive pole tripped - CNEP and its two parks WNEP1 and WNEP2 blocked, as upstream's {@code
     * InterOperaScenarioTest}: the onshore droops take the pole down to their 450 kV floor. As {@link
     * #interoperasPositivePoleRidesThroughAFaultAtNwInEmtpAsInPscadProfessional}, by 20 ms windows, the 450 ms after the trip all held as
     * its transient, within 1e-2 pu; CNEP's AC voltage too, its dead island's, but over the window it collapses in, 10 to 30 ms after the
     * trip, a few milliseconds apart worth 0.12 pu of its mean.
     *
     * <p>The island dies with its parks' breakers (upstream's Wt4bLogic#BLOCKING_BREAKER_FORCING_PERIODS). At each pole's first current
     * zero alone, WNEP1's pole b let go 10 ms on, poles a and c were left with a DC current, +-260 A decaying over 0.5 s, that never
     * crossed zero: closed for good, they kept the parks' EMFs - a blocked WT4B's follows its terminal's voltage - on the island, and each
     * solver answered that loop its own way, 0.026 pu in EMTP and 0.169 in PSCAD from 30 to 50 ms (2026-12-05). Opened at the order
     * instead, the parks' kiloamperes chopped into their buses' RC put -1.3 MV on the 66 kV bus for a step. Forced half a period on into a
     * resistance, the poles still closed let go as their current dies, and the island with them.
     *
     * <p>Run 2026-12-05: settled within 1.4e-5 pu; the onshore converters and the DC nodes within 1.3e-3 (CSWP's power); CNEP's power
     * 6.0e-3 over the window it is blocked in, its reactive power 2.7e-3; CNEP's AC voltage 1.109 and 1.106 pu over the trip's window,
     * 0.693 and 0.817 over the collapse's, 0.029 and 0.039 from 30 to 50 ms - 9.9e-3 apart, the closest to its 1e-2 -, under 1e-4 from
     * 70 ms on.
     */
    @Test
    void interoperasOffshorePositivePoleTripsInEmtpAsInPscadProfessional() throws IOException {
        // CNEP's AC voltage held but over the window it collapses in, the one starting 10 ms after the trip.
        compare(() -> interOpera(true), start -> List.of(new ConverterBlocking("CNEP", start), new ConverterBlocking("WNEP1", start),
                new ConverterBlocking("WNEP2", start)), interOperaChannels(true), "interopera-trip-cnep", 20.0e-3, 1.0e-4, 1.0e-2, false, 2.2,
                PscadSwitching.INTERPOLATED, TIME_STEP, Map.of("CNEP_VAC", new double[] {0.005, 0.025}));
    }

    /**
     * InterOPERA's onshore CNWP tripped, its dynamic braking system burning the positive pole's surplus with the converter blocked - or,
     * the braking systems taken out as in D3.1's studies ({@code braking} false), CSWP's droop taking the pole's infeed alone. As {@link
     * #interoperasOffshorePositivePoleTripsInEmtpAsInPscadProfessional}, within 6e-3 pu braking, 2e-3 without.
     *
     * <p>Run 2026-12-04: settled within 1.4e-5 pu; braking, the converters and the DC nodes within 1.2e-3 (CSWP's power), CNWP's braking
     * system's power 5.1e-3, CSWP's none in both; without, within 7.6e-4 (CSWP's power).
     */
    @ParameterizedTest(name = "braking {0}")
    @ValueSource(booleans = {true, false})
    void interoperasOnshoreConverterTripsInEmtpAsInPscadProfessional(boolean braking) throws IOException {
        compare(() -> interOpera(braking), start -> List.of(new ConverterBlocking("CNWP", start)), interOperaChannels(braking),
                "interopera-trip-cnwp" + (braking ? "" : "-no-braking"), 20.0e-3, 1.0e-4, braking ? 6.0e-3 : 2.0e-3, false, 2.2,
                PscadSwitching.INTERPOLATED);
    }

    /**
     * InterOPERA's CNWP asked for 0.1 pu more at once ({@link ConverterPowerStep}): its droop curve shifted, the positive pole's two
     * onshore droops sharing the change along their laws - CNWP from -0.413 to -0.368 pu, CSWP to -0.458. As {@link
     * #interoperasOffshorePositivePoleTripsInEmtpAsInPscadProfessional}, within 1e-4 pu throughout.
     *
     * <p>Run 2026-12-04: within 1.4e-5 pu settled, 2.4e-5 through the step (CNWP's reactive power).
     */
    @Test
    void interoperasOnshoreDroopsShareAPowerStepInEmtpAsInPscadProfessional() throws IOException {
        compare(() -> interOpera(true), start -> List.of(new ConverterPowerStep("CNWP", start, 0.1)), interOperaChannels(true),
                "interopera-step-cnwp", 20.0e-3, 1.0e-4, 1.0e-4, false, 2.2, PscadSwitching.INTERPOLATED);
    }

    /** InterOPERA's three terminals, preprocessed, their onshore dynamic braking systems taken out unless {@code braking}. */
    private static Network interOpera(boolean braking) {
        Network network = EmtExtensionsXmlReader.readNetwork(ExampleNetworks.resource("/interopera-3t.xiidm"),
                ExampleNetworks.resource("/interopera-3t-extensions.xml"));
        if (!braking) {
            network.getVoltageSourceConverterStream().forEach(converter -> converter.removeExtension(DcChopperModel.class));
        }
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /** InterOPERA's six converters, its positive pole's three DC nodes, and the onshore positive poles' braking systems' powers if {@code
     * braking}. */
    private static List<Channel> interOperaChannels(boolean braking) {
        List<Channel> channels = new ArrayList<>(converters("CNWP", "CNWN", "CSWP", "CSWN", "CNEP", "CNEN"));
        for (String node : List.of("DNWP", "DSWP", "DNEP")) {
            channels.add(new Channel(node, EmtpVoltageSourceConverters.dcVoltageScope(node), "V_" + node, 500.0e3));
        }
        if (braking) {
            for (String id : List.of("CNWP", "CSWP")) {
                channels.add(new Channel(id + "_PCHOP", "control:" + id + "_PCHOP", id + "_PCHOP", 1.0));
            }
        }
        return channels;
    }

    public static void compare(Supplier<Network> bench, DoubleFunction<List<? extends EmtEvent>> events, List<Channel> channels, String name,
                                double window, double settledTolerance, double transientTolerance, boolean settlesAfter, double pscadShift,
                                PscadSwitching switching) throws IOException {
        compare(bench, events, channels, name, window, settledTolerance, transientTolerance, settlesAfter, pscadShift, switching, TIME_STEP);
    }

    /** The same, EMTP run at {@code emtpTimeStep} - PSCAD at 20 us still. */
    public static void compare(Supplier<Network> bench, DoubleFunction<List<? extends EmtEvent>> events, List<Channel> channels, String name,
                                double window, double settledTolerance, double transientTolerance, boolean settlesAfter, double pscadShift,
                                PscadSwitching switching, double emtpTimeStep) throws IOException {
        compare(bench, events, channels, name, window, settledTolerance, transientTolerance, settlesAfter, pscadShift, switching, emtpTimeStep, Map.of());
    }

    /** The same, each channel of {@code unheld} written but not held over the windows starting from its first to its second instant after
     * the fault, in seconds. */
    static void compare(Supplier<Network> bench, DoubleFunction<List<? extends EmtEvent>> events, List<Channel> channels, String name,
                        double window, double settledTolerance, double transientTolerance, boolean settlesAfter, double pscadShift,
                        PscadSwitching switching, double emtpTimeStep, Map<String, double[]> unheld) throws IOException {
        compare(bench, events, channels, name, window, settledTolerance, transientTolerance, settlesAfter, pscadShift, switching, emtpTimeStep,
                unheld, false);
    }

    /** The same, PSCAD restarted from the load flow ({@code PscadProSimulation#runFromSteadyState}) when {@code pscadFromSteadyState}
     * rather than run from rest. */
    static void compare(Supplier<Network> bench, DoubleFunction<List<? extends EmtEvent>> events, List<Channel> channels, String name,
                        double window, double settledTolerance, double transientTolerance, boolean settlesAfter, double pscadShift,
                        PscadSwitching switching, double emtpTimeStep, Map<String, double[]> unheld, boolean pscadFromSteadyState)
            throws IOException {
        EmtpOutput emtp = EmtpRunner.run(EmtpNetlistWriter.write(bench.get(), Path.of("target", "emtp", name),
                new EmtpSimulationSettings(emtpTimeStep, EMTP_FAULT + 0.45, FREQUENCY), events.apply(EMTP_FAULT)), EmtpSettings.defaults()).output();
        double pscadFault = EMTP_FAULT + pscadShift;
        PscadSimulationSettings pscadSettings = new PscadSimulationSettings(TIME_STEP, pscadFault + 0.45, FREQUENCY, PscadEdition.PROFESSIONAL,
                switching);
        Path pscadDirectory = Path.of("target", "pscad", name);
        PscadOutput pscad = (pscadFromSteadyState
                ? PscadProSimulation.runFromSteadyState(bench.get(), pscadDirectory, pscadSettings, events.apply(pscadFault), PscadProSettings.defaults())
                : PscadProSimulation.run(bench.get(), pscadDirectory, pscadSettings, events.apply(pscadFault), PscadProSettings.defaults())).output();

        double[] worstSettled = new double[channels.size()];
        double[] worstTransient = new double[channels.size()];
        double fault = NumericalAids.switchingInstant(EMTP_FAULT, TIME_STEP);
        try (Writer csv = Files.newBufferedWriter(Path.of("target", "emtp", name + "-against-pscad.csv"))) {
            csv.write("t," + String.join(",", channels.stream().flatMap(c -> java.util.stream.Stream.of(c.label() + "_EMTP", c.label() + "_PSCAD")).toList()) + "\n");
            for (double t = fault - 0.05; t + window <= EMTP_FAULT + 0.45 + 1.0e-9; t += window) {
                StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%.3f", t - fault));
                boolean settled = t + window <= fault || settlesAfter && t >= EMTP_FAULT + 0.35;
                for (int k = 0; k < channels.size(); k++) {
                    Channel channel = channels.get(k);
                    double e = emtp.mean(channel.emtp(), t, t + window) / channel.base();
                    double p = pscad.mean(channel.pscad(), t + pscadShift, t + window + pscadShift) / channel.base();
                    line.append(String.format(Locale.ROOT, ",%.5f,%.5f", e, p));
                    double[] worst = settled ? worstSettled : worstTransient;
                    double[] skipped = unheld.get(channel.label());
                    if (skipped == null || t - fault < skipped[0] || t - fault > skipped[1]) {
                        worst[k] = Math.max(worst[k], Math.abs(e - p));
                    }
                }
                csv.write(line + "\n");
            }
        }
        SoftAssertions softly = new SoftAssertions();
        for (int k = 0; k < channels.size(); k++) {
            String label = channels.get(k).label();
            System.out.printf(Locale.ROOT, "%s, %s: settled within %.2e pu, through the fault %.2e pu of PSCAD's%n", name, label, worstSettled[k],
                    worstTransient[k]);
            softly.assertThat(worstSettled[k]).as("%s, %s settled against PSCAD's, pu", name, label).isCloseTo(0.0, within(settledTolerance));
            softly.assertThat(worstTransient[k]).as("%s, %s through the fault against PSCAD's, pu", name, label)
                    .isCloseTo(0.0, within(transientTolerance));
        }
        softly.assertAll();
    }

    static BusFault fault(String phases, double start) {
        return new BusFault("F", "B2", phases, true, OHMS, start, start + DURATION, FaultClearing.AT_CURRENT_ZERO);
    }
}
