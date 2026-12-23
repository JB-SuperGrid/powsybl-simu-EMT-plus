/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.commons.PowsyblException;
import com.powsybl.iidm.network.Battery;
import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.Generator;
import com.powsybl.iidm.network.Ground;
import com.powsybl.iidm.network.Identifiable;
import com.powsybl.iidm.network.Line;
import com.powsybl.iidm.network.Load;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.ShuntCompensator;
import com.powsybl.iidm.network.StaticVarCompensator;
import com.powsybl.iidm.network.Switch;
import com.powsybl.iidm.network.ThreeWindingsTransformer;
import com.powsybl.iidm.network.TwoSides;
import com.powsybl.iidm.network.TwoWindingsTransformer;
import com.powsybl.iidm.network.VoltageLevel;
import com.powsybl.iidm.network.extensions.LineFortescue;
import com.powsybl.iidm.network.extensions.ThreeWindingsTransformerFortescue;
import com.powsybl.iidm.network.extensions.ThreeWindingsTransformerPhaseAngleClock;
import com.powsybl.iidm.network.extensions.TwoWindingsTransformerFortescue;
import com.powsybl.iidm.network.extensions.TwoWindingsTransformerPhaseAngleClock;
import com.powsybl.iidm.network.extensions.WindingConnectionType;
import com.powsybl.simuemt.extensions.EmtIntermediateNetwork;
import com.powsybl.simuemt.extensions.EmtSupportedModels;
import com.powsybl.simuemt.extensions.GeneratorModel;
import com.powsybl.simuemt.extensions.LoadModel;
import com.powsybl.simuemt.extensions.arrester.ArresterPlacement;
import com.powsybl.simuemt.extensions.arrester.SurgeArresters;
import com.powsybl.simuemt.extensions.arrester.ZnOArresterModel;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModel;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModels;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxQuantity;
import com.powsybl.simuemt.extensions.circuit.CoupledLineParameters;
import com.powsybl.simuemt.extensions.circuit.ElectricalNodes;
import com.powsybl.simuemt.extensions.circuit.LineEndShunt;
import com.powsybl.simuemt.extensions.circuit.LoadBranches;
import com.powsybl.simuemt.extensions.circuit.ModalLineParameters;
import com.powsybl.simuemt.extensions.circuit.NumericalAids;
import com.powsybl.simuemt.extensions.circuit.PhaseShiftCoefficients;
import com.powsybl.simuemt.extensions.circuit.TapCorrectedImpedance;
import com.powsybl.simuemt.extensions.circuit.ThreeWindingsTransformerWindings;
import com.powsybl.simuemt.extensions.circuit.TransformerWindings;
import com.powsybl.simuemt.extensions.circuit.VectorGroupOffsets;
import com.powsybl.simuemt.extensions.circuit.ZeroSequenceFluxPath;
import com.powsybl.simuemt.extensions.event.BranchOperation;
import com.powsybl.simuemt.extensions.event.BreakerAction;
import com.powsybl.simuemt.extensions.event.BusFault;
import com.powsybl.simuemt.extensions.event.ConverterBlocking;
import com.powsybl.simuemt.extensions.event.ConverterDeblocking;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
import com.powsybl.simuemt.extensions.event.DcFault;
import com.powsybl.simuemt.extensions.event.DcSwitchOperation;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.extensions.event.ExcitationBoost;
import com.powsybl.simuemt.extensions.event.FastValving;
import com.powsybl.simuemt.extensions.event.FaultClearing;
import com.powsybl.simuemt.extensions.event.LegOperation;
import com.powsybl.simuemt.extensions.event.PowerReferenceStep;
import com.powsybl.simuemt.extensions.event.SwitchOperation;
import com.powsybl.simuemt.extensions.event.VoltageReferenceStep;
import com.powsybl.simuemt.extensions.excitation.Dc1AModel;
import com.powsybl.simuemt.extensions.excitation.ExcitationSystemModel;
import com.powsybl.simuemt.extensions.excitation.SimplifiedAvrModel;
import com.powsybl.simuemt.extensions.excitation.limiter.Dec2AModel;
import com.powsybl.simuemt.extensions.governor.TGov3Model;
import com.powsybl.simuemt.extensions.hvdc.VscCommonModePath;
import com.powsybl.simuemt.extensions.infinitebus.InfiniteBusEmf;
import com.powsybl.simuemt.extensions.infinitebus.InfiniteBusGeneratorModel;
import com.powsybl.simuemt.extensions.infinitebus.InfiniteBusLoadModel;
import com.powsybl.simuemt.extensions.infinitebus.InfiniteBusModel;
import com.powsybl.simuemt.extensions.line.BergeronLineModel;
import com.powsybl.simuemt.extensions.transformer.TransformerSaturation;
import com.powsybl.simuemt.extensions.wind.WeccInverter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * An IIDM network, its load flow solved, as an EMTP netlist ({@code <network>.net}) for {@link EmtpRunner}: the circuit upstream's
 * backends write - ATP's deck of the same network element for element, the same numerical aids included ({@link NumericalAids}) -
 * in EMTP's devices, three single-phase ones per three-phase element, the nodes of phase a, b and c of bus {@code B1} named {@code
 * B1a}, {@code B1b}, {@code B1c}.
 *
 * <ul>
 *     <li>a line: its series resistance and inductance ({@code _RLC}), {@code 16L/Dt} across the inductance; and at each end, half its
 *     shunt susceptance as a capacitance to earth, {@code Dt/16C} in series with it;</li>
 *     <li>a two-winding transformer, star-earthed on both sides as ATP's three single-phase units: per phase an ideal unit
 *     ({@code _Tr0}, its ratio {@code V2/V1}), half the leakage - IIDM's r/x, a ratio tap changer's step folded in ({@link
 *     TapCorrectedImpedance}) - on each winding, the side-1 half referred to it by {@code (V1/V2)^2}; and, the excitation admittance
 *     referred the other way, a core-loss resistance and a magnetizing inductance from the node between winding 1's leakage and the
 *     ideal unit to earth, where ATP hangs them - a saturable core there, as across a connected winding 1, EMTP's non-linear inductance instead ({@link
 *     EmtpTransformerSaturations}). No {@code 16L/Dt} across a leakage, which ATP keeps inside its component. With
 *     winding connections ({@code TwoWindingsTransformerFortescue} and its clock number), each unit's windings across the terminals
 *     {@link TransformerWindings} gives - a star winding from its phase to the star point, a delta one across two phases -, each its
 *     own rated voltage and its share of the leakage, three times its star-equivalent one in a delta, the admittance across winding 1
 *     a third in a delta; a star point earth when solidly earthed, else a node of its own with its grounding impedance, or 0.003 uF
 *     to earth isolated, and 0.003 uF from each phase of a delta side, as ATP has them;</li>
 *     <li>a load, constant impedance: per phase, from {@link LoadBranches} at the load flow's voltage, its resistance then its
 *     inductance to earth through a node of its own, {@code 16L/Dt} across the inductance - capacitive, its capacitance in series with
 *     its resistance, that at {@code Dt/16C} at the least, as ATP's;</li>
 *     <li>an infinite-bus generator: per phase a cosine source ({@code _Vsine}, active in the steady state) at the EMF that puts
 *     its bus on the load flow ({@link InfiniteBusEmf}), behind the network's short-circuit resistance - its milliohm at least - and
 *     inductance, {@code 16L/Dt} across it;</li>
 *     <li>a synchronous machine, EMTP's own ({@code _SM}), the circuit its data describe under the exact definitions, its field
 *     and its mechanical power held, its field voltage by a constant ({@code _c_cst}) or its simplified voltage regulator and stabilizer, its mechanical power by its
 *     TGOV1 governor ({@link EmtpSynchronousMachines});</li>
 *     <li>every bus phase: its 1 Gohm earth reference, whose voltage scope ({@code ?v}, scope {@code vb:REF_<node>}) is the node's
 *     voltage.</li>
 * </ul>
 * And each {@link BusFault} the run goes through, branch by branch ({@link BusFault#branches}): an ideal switch ({@code _Sw0}) from the
 * bus phase to a node of its own, closing and opening at {@link NumericalAids#switchingInstant}, then the branch's closed resistance
 * ({@link BusFault#onResistanceOhm}) to earth or to the other phase - as ATP writes it. Cleared at its current's first zero after the
 * order, the switch's current margin 0, or at the order, a margin no current reaches - ATP's own.
 *
 * <p>A shunt compensator, per phase to earth: its conductance's resistance, its susceptance a reactor's inductance or a bank's
 * capacitance with {@code Dt/16C} in series, as ATP's; a ground, a 0.01 ohm earthing per phase, as ATP's. A branch's or a transformer's
 * end disconnected in the network is a node of its own, earthed through 1 Gohm as a bus is, as upstream's backends give an open end.
 * A switch closed in the load flow joins its buses into one node, an open one nothing ({@link ElectricalNodes}); one the run operates
 * ({@link SwitchOperation}) is a breaker between its buses' nodes, its closed resistance in series, as upstream's backends write it.
 * A three-winding transformer's leg the run operates ({@link LegOperation}) is a breaker between its bus and a node of its own, as a
 * switch's.
 *
 * <p>EMTP starts the run from its own steady-state solution, every source active from {@code -1} s. An element disconnected at every end
 * is out of service and not written. Anything else the network holds - another kind of generator or load, a line's shunt conductance,
 * zero-sequence data on a lumped line, a generator on a bus the load flow left dead - or the run goes through is refused, said so,
 * until written.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
public final class EmtpNetlistWriter {

    private static final String[] PHASES = {"a", "b", "c"};
    /** What EMTP takes as "active in the steady state" for a source's start, and as never for its stop. */
    private static final String STEADY_STATE_START = "-1";
    private static final String NEVER = "1E15";
    /** A switch's current margin no current reaches: it opens at the order, whatever its current - ATP's {@code ANY_CURRENT_AMPERES}. */
    private static final double ANY_CURRENT_AMPERES = 1.0e9;

    private EmtpNetlistWriter() {
    }

    /** The scope of node {@code node}'s voltage, as {@link EmtpOutput} names it: its earth reference's branch voltage. */
    public static String voltageScope(String busId, char phase) {
        return "vb:REF_" + node(busId, phase);
    }

    /** {@code network}'s netlist, written into {@code directory}; refused for a network this does not write yet. */
    public static Path write(Network network, Path directory, EmtpSimulationSettings settings) {
        return write(network, directory, settings, List.of());
    }

    /** {@code network}'s netlist through {@code events}, written into {@code directory}; refused for a network or an event this does
     * not write yet, and for a network whose converters the intermediate network completes, not written from it - as upstream's
     * writers refuse it ({@link EmtIntermediateNetwork#checkWrittenFromIntermediateNetwork}): every backend starts from load flow 2. */
    public static Path write(Network network, Path directory, EmtpSimulationSettings settings, List<? extends EmtEvent> events) {
        EmtIntermediateNetwork.checkWrittenFromIntermediateNetwork(network, "EMTP");
        List<String> refused = new ArrayList<>(unsupported(network));
        for (EmtEvent event : events) {
            if (event instanceof DcFault || event instanceof DcSwitchOperation) {
                continue;
            }
            if (event instanceof ConverterBlocking blocking && network.getGenerator(blocking.converterId()) != null
                    && EmtpWindTurbines.isWindTurbine(network.getGenerator(blocking.converterId()))) {
                if (events.stream().filter(e -> e instanceof ConverterBlocking b && b.converterId().equals(blocking.converterId())).count() > 1) {
                    refused.add("wind turbine '" + blocking.converterId() + "' is blocked more than once");
                }
                continue;
            } else if (event instanceof ConverterBlocking blocking) {
                refused.addAll(EmtpVoltageSourceConverters.unsupportedBlockingReasons(network, blocking, events));
                continue;
            }
            if (event instanceof BranchOperation operation) {
                refused.addAll(unsupportedBranchOperationReasons(network, operation, events));
                continue;
            }
            if (event instanceof LegOperation operation) {
                refused.addAll(unsupportedLegOperationReasons(network, operation, events));
                continue;
            }
            if (event instanceof SwitchOperation operation) {
                if (network.getSwitch(operation.switchId()) == null) {
                    refused.add("switch '" + operation.switchId() + "' is operated, which the network has not");
                }
                continue;
            }
            if (event instanceof ConverterDeblocking deblocking) {
                if (events.stream().noneMatch(e -> e instanceof ConverterBlocking b && b.converterId().equals(deblocking.converterId()))) {
                    refused.add("converter '" + deblocking.converterId() + "' is deblocked, not blocked by an event before");
                } else if (network.getGenerator(deblocking.converterId()) != null) {
                    refused.add("wind turbine '" + deblocking.converterId() + "' is deblocked: a WT4B's restart is not simulated");
                }
                continue;
            }
            if (event instanceof ConverterPowerStep converterStep) {
                refused.addAll(EmtpVoltageSourceConverters.unsupportedPowerStepReasons(network, converterStep, events));
                continue;
            }
            if (event instanceof PowerReferenceStep step) {
                Generator stepped = network.getGenerator(step.generatorId());
                boolean readsDeviation = stepped != null && EmtpBlackBoxes.readsDeviation(stepped, BlackBoxQuantity.ACTIVE_POWER_REFERENCE_DEVIATION_PU);
                boolean taken = stepped != null && (EmtpWindTurbines.isWindTurbine(stepped) ? EmtpWindTurbines.takesPowerReferenceStep(stepped)
                        : EmtpSynchronousMachines.isMachine(stepped) && (EmtpSynchronousMachines.governor(stepped) != null
                        || BlackBoxModels.coversGovernor(stepped) && readsDeviation)
                        || BlackBoxModels.coversInverter(stepped) && readsDeviation);
                if (!taken) {
                    refused.add("generator '" + step.generatorId() + "''s power reference is stepped, but it is no machine under a governor written,"
                            + " a black-box governor or inverter reading its deviation, a WECC plant control or a type 3 turbine's torque control");
                } else if (events.stream().filter(e -> e instanceof PowerReferenceStep p && p.generatorId().equals(step.generatorId())).count() > 1) {
                    refused.add("generator '" + step.generatorId() + "''s power reference is stepped more than once");
                }
                continue;
            }
            if (event instanceof ExcitationBoost boost) {
                Generator boosted = network.getGenerator(boost.generatorId());
                if (boosted == null || !EmtpSynchronousMachines.isMachine(boosted) || !(EmtpStabilizers.dec(boosted) instanceof Dec2AModel)) {
                    refused.add("generator '" + boost.generatorId() + "''s excitation is boosted, but it is no machine under a DEC2A");
                }
                continue;
            }
            if (event instanceof VoltageReferenceStep voltageStep) {
                Generator stepped = network.getGenerator(voltageStep.generatorId());
                boolean blackBoxStepped = stepped != null && BlackBoxModels.coversExcitation(stepped)
                        && EmtpBlackBoxes.readsDeviation(stepped, BlackBoxQuantity.VOLTAGE_REFERENCE_DEVIATION_PU);
                ExcitationSystemModel excitation = stepped == null ? null : stepped.getExtension(ExcitationSystemModel.class);
                boolean typedStepped = (excitation instanceof Dc1AModel || excitation instanceof SimplifiedAvrModel) && excitation.isEnabled();
                if (stepped == null || !EmtpSynchronousMachines.isMachine(stepped) || !blackBoxStepped && !typedStepped) {
                    refused.add("generator '" + voltageStep.generatorId() + "''s voltage reference is stepped, but it is no machine under a DC1A, a"
                            + " simplified AVR or a black-box excitation reading its deviation");
                } else if (events.stream().filter(e -> e instanceof VoltageReferenceStep v && v.generatorId().equals(voltageStep.generatorId())).count() > 1) {
                    refused.add("generator '" + voltageStep.generatorId() + "''s voltage reference is stepped more than once");
                }
                continue;
            }
            if (event instanceof FastValving valving) {
                Generator valved = network.getGenerator(valving.generatorId());
                if (valved == null || !EmtpSynchronousMachines.isMachine(valved) || !(EmtpSynchronousMachines.governor(valved) instanceof TGov3Model)) {
                    refused.add("generator '" + valving.generatorId() + "' is fast valved, but it is no machine under a TGOV3");
                } else if (events.stream().filter(e -> e instanceof FastValving f && f.generatorId().equals(valving.generatorId())).count() > 1) {
                    refused.add("generator '" + valving.generatorId() + "' is fast valved more than once");
                }
                continue;
            }
            if (!(event instanceof BusFault fault)) {
                refused.add("event " + event.getClass().getSimpleName() + " is of a kind not written yet");
            } else if (network.getBusBreakerView().getBus(fault.busId()) == null) {
                refused.add("fault '" + fault.id() + "' is on bus '" + fault.busId() + "', which the network has not");
            }
        }
        refused.addAll(EmtpVoltageSourceConverters.unsupportedDcEventReasons(network, events));
        refused.addAll(EmtpBlackBoxes.timeStepReasons(network, settings.timeStepSeconds()));
        if (!refused.isEmpty()) {
            throw new PowsyblException("SimuEmt Plus: EMTP cannot write network '" + network.getId() + "' yet: " + String.join("; ", refused));
        }
        OPERATED_ENDS.set(Stream.concat(
                events.stream().filter(BranchOperation.class::isInstance).map(e -> operatedEndKey(((BranchOperation) e).branchId(), ((BranchOperation) e).side().getNum())),
                events.stream().filter(LegOperation.class::isInstance).map(e -> operatedEndKey(((LegOperation) e).transformerId(), ((LegOperation) e).side().getNum())))
                .collect(java.util.stream.Collectors.toSet()));
        ElectricalNodes nodes = ElectricalNodes.of(network, events);
        // A blockable converter centred on its DC midpoint, its AC side earthed: refused, as upstream's backends do.
        VscCommonModePath.refuse(network, nodes);
        NODES.set(nodes);
        REPRESENTATIVES.set(network.getBusBreakerView().getBusStream().collect(java.util.stream.Collectors.toMap(Identifiable::getId,
                b -> nodes.representative(b).getId())));
        try {
            return EmtpBlackBoxes.writing(directory.resolve(name(network) + ".net"), settings.timeStepSeconds(), () -> write(network, directory, settings, events, new Devices()));
        } finally {
            OPERATED_ENDS.remove();
            NODES.remove();
            REPRESENTATIVES.remove();
        }
    }

    private static Path write(Network network, Path directory, EmtpSimulationSettings settings, List<? extends EmtEvent> events, Devices devices) {
        // An element disconnected at every end is out of service: not written (one disconnected at some ends only is refused).
        for (Line line : network.getLines()) {
            if (inService(line)) {
                writeLine(devices, line, settings);
            }
        }
        for (TwoWindingsTransformer transformer : network.getTwoWindingsTransformers()) {
            if (inService(transformer)) {
                writeTransformer(devices, transformer, settings);
            }
        }
        for (ThreeWindingsTransformer transformer : network.getThreeWindingsTransformers()) {
            if (inService(transformer)) {
                writeThreeWindingsTransformer(devices, transformer, settings);
            }
        }
        for (Load load : network.getLoads()) {
            if (inService(load) && load.getExtension(LoadModel.class) instanceof InfiniteBusLoadModel model) {
                writeInfiniteBus(devices, load, model, settings);
            } else if (inService(load) && EmtpInductionMotors.isMotor(load)) {
                for (EmtpSynchronousMachines.Device device : EmtpInductionMotors.motor(load, id(load), phaseNodes(load.getTerminal().getBusBreakerView().getBus().getId()),
                        settings.nominalFrequencyHz())) {
                    devices.addBlock(device.part(), device.lines());
                }
            } else if (inService(load) && EmtpConstantPowerLoads.isConstantPower(load)) {
                for (EmtpSynchronousMachines.Device device : EmtpConstantPowerLoads.load(load, id(load), load.getTerminal().getBusBreakerView().getBus().getId(),
                        settings)) {
                    devices.addBlock(device.part(), device.lines());
                }
            } else if (inService(load)) {
                writeLoad(devices, load, settings);
            }
        }
        for (ShuntCompensator shunt : network.getShuntCompensators()) {
            if (inService(shunt)) {
                writeShunt(devices, shunt, settings);
            }
        }
        for (Ground ground : network.getGrounds()) {
            if (inService(ground)) {
                for (String phase : PHASES) {
                    devices.add("_RLC", id(ground) + "_" + phase, List.of(node(ground.getTerminal().getBusBreakerView().getBus().getId(), phase.charAt(0))),
                            rl(GROUND_CONNECTION_OHM, 0.0));
                }
            }
        }
        for (Generator generator : network.getGeneratorStream().filter(EmtpNetlistWriter::inService).toList()) {
            if (EmtpWindTurbines.isWindTurbine(generator)) {
                Bus bus = generator.getTerminal().getBusBreakerView().getBus();
                double blocking = events.stream().filter(e -> e instanceof ConverterBlocking b && b.converterId().equals(generator.getId()))
                        .mapToDouble(e -> ((ConverterBlocking) e).timeSeconds()).findFirst().orElse(Double.NaN);
                String[] plantNodes = WeccInverter.of(generator).hasPlantControl()
                        ? phaseNodes(WeccInverter.plantTerminal(generator).getBusBreakerView().getBus().getId()) : null;
                PowerReferenceStep step = events.stream().filter(e -> e instanceof PowerReferenceStep p && p.generatorId().equals(generator.getId()))
                        .map(PowerReferenceStep.class::cast).findFirst().orElse(null);
                for (EmtpSynchronousMachines.Device device : EmtpWindTurbines.turbine(generator, phaseNodes(bus.getId()), plantNodes, blocking, step,
                        settings)) {
                    devices.addBlock(device.part(), device.lines());
                }
            } else if (EmtpSynchronousMachines.isMachine(generator)) {
                Bus bus = generator.getTerminal().getBusBreakerView().getBus();
                devices.addBlock("_SM", EmtpSynchronousMachines.lines(generator, id(generator), phaseNodes(bus.getId()),
                        VectorGroupOffsets.of(network).degrees(bus), settings));
                PowerReferenceStep step = events.stream().filter(e -> e instanceof PowerReferenceStep p && p.generatorId().equals(generator.getId()))
                        .map(PowerReferenceStep.class::cast).findFirst().orElse(null);
                FastValving fastValving = events.stream().filter(e -> e instanceof FastValving f && f.generatorId().equals(generator.getId()))
                        .map(FastValving.class::cast).findFirst().orElse(null);
                VoltageReferenceStep voltageStep = events.stream().filter(e -> e instanceof VoltageReferenceStep v && v.generatorId().equals(generator.getId()))
                        .map(VoltageReferenceStep.class::cast).findFirst().orElse(null);
                ExcitationBoost boost = events.stream().filter(e -> e instanceof ExcitationBoost b && b.generatorId().equals(generator.getId()))
                        .map(ExcitationBoost.class::cast).findFirst().orElse(null);
                for (EmtpSynchronousMachines.Device control : EmtpSynchronousMachines.controls(generator, id(generator), step, fastValving, voltageStep,
                        boost, settings.nominalFrequencyHz(), settings.timeStepSeconds())) {
                    devices.addBlock(control.part(), control.lines());
                }
            } else if (BlackBoxModels.coversMachine(generator) || BlackBoxModels.coversInverter(generator)) {
                Bus bus = generator.getTerminal().getBusBreakerView().getBus();
                // A black-box PV park's plant measurement point: its group transformer's grid side.
                String[] plantNodes = BlackBoxModels.readsPlant(BlackBoxModels.of(generator))
                        ? phaseNodes(BlackBoxModels.groupTransformer(generator).getTerminal1().getBusBreakerView().getBus().getId()) : null;
                PowerReferenceStep step = events.stream().filter(e -> e instanceof PowerReferenceStep p && p.generatorId().equals(generator.getId()))
                        .map(PowerReferenceStep.class::cast).findFirst().orElse(null);
                for (EmtpSynchronousMachines.Device device : EmtpBlackBoxes.machine(generator, phaseNodes(bus.getId()), plantNodes,
                        VectorGroupOffsets.of(network).degrees(bus), step, settings)) {
                    devices.addBlock(device.part(), device.lines());
                }
            } else {
                writeInfiniteBus(devices, generator, settings);
            }
        }
        for (StaticVarCompensator svc : network.getStaticVarCompensators()) {
            if (inService(svc)) {
                Bus bus = svc.getTerminal().getBusBreakerView().getBus();
                for (EmtpSynchronousMachines.Device device : EmtpStaticVarCompensators.svc(svc, phaseNodes(bus.getId()), VectorGroupOffsets.of(network).degrees(bus),
                        settings)) {
                    devices.addBlock(device.part(), device.lines());
                }
            }
        }
        for (Battery battery : network.getBatteries()) {
            if (inService(battery)) {
                Bus bus = battery.getTerminal().getBusBreakerView().getBus();
                for (EmtpSynchronousMachines.Device device : EmtpBatteries.battery(battery, phaseNodes(bus.getId()), VectorGroupOffsets.of(network).degrees(bus),
                        settings)) {
                    devices.addBlock(device.part(), device.lines());
                }
            }
        }
        // The DC side and its voltage source converters.
        for (EmtpSynchronousMachines.Device device : EmtpVoltageSourceConverters.dcSide(network, settings, events)) {
            devices.addBlock(device.part(), device.lines());
        }
        for (com.powsybl.iidm.network.VoltageSourceConverter converter : network.getVoltageSourceConverters()) {
            Bus bus = converter.getTerminal1().getBusBreakerView().getBus();
            double blocking = events.stream().filter(e -> e instanceof ConverterBlocking b && b.converterId().equals(converter.getId()))
                    .mapToDouble(e -> ((ConverterBlocking) e).timeSeconds()).findFirst().orElse(Double.NaN);
            double deblocking = events.stream().filter(e -> e instanceof ConverterDeblocking d && d.converterId().equals(converter.getId()))
                    .mapToDouble(e -> ((ConverterDeblocking) e).timeSeconds()).findFirst().orElse(Double.NaN);
            BlackBoxModel<com.powsybl.iidm.network.VoltageSourceConverter> blackBox = BlackBoxModels.of(converter);
            if (Double.isNaN(blocking) && blackBox != null && blackBox.getReleaseTime() > 0.0 && !blackBox.isPreInitialised()) {
                // A binary that starts from rest, released later: held blocked from the run's first step until its release, as upstream's
                // VscBlocking has it (3cf26e2d) - pre-initialised, released before the run in its wrapper's circuit.
                blocking = Double.MIN_VALUE;
                deblocking = blackBox.getReleaseTime();
            }
            ConverterPowerStep powerStep = events.stream().filter(e -> e instanceof ConverterPowerStep s && s.converterId().equals(converter.getId()))
                    .map(ConverterPowerStep.class::cast).findFirst().orElse(null);
            for (EmtpSynchronousMachines.Device device : EmtpVoltageSourceConverters.converter(converter, phaseNodes(bus.getId()),
                    VectorGroupOffsets.of(network).degrees(bus), settings, blocking, deblocking, powerStep)) {
                devices.addBlock(device.part(), device.lines());
            }
        }
        // Each surge arrester, per phase from its equipment's bus - an open end's own node - to earth; none on an equipment out of service,
        // which is not written.
        for (ArresterPlacement placement : SurgeArresters.placements(network).stream().filter(p -> inService(p.equipment())).toList()) {
            String at = placement.busId() != null ? placement.busId() : openEnd(placement.equipment(), placement.side().getNum());
            for (String phase : PHASES) {
                EmtpSynchronousMachines.Device column = EmtpVoltageSourceConverters.zno(sanitize(placement.equipmentId()) + "_ZNO" + placement.side().getNum() + phase,
                        List.of(node(at, phase.charAt(0))), placement.arrester());
                devices.addBlock(column.part(), column.lines());
            }
        }
        int faultBranch = 0;
        for (EmtEvent event : events) {
            if (event instanceof BusFault fault) {
                for (BusFault.Branch branch : fault.branches()) {
                    writeFaultBranch(devices, fault, branch, ++faultBranch, settings);
                }
            }
        }
        // One node per group of buses closed switches join - its representative's -, as every backend writes them.
        List<String> referenced = new ArrayList<>(NODES.get().representatives().stream().map(Identifiable::getId).toList());
        referenced.addAll(openEnds(network));
        branchBreakers(devices, network, events, settings, referenced);
        legBreakers(devices, network, events, settings, referenced);
        switchBreakers(devices, settings);
        for (String busId : referenced) {
            for (String phase : PHASES) {
                String node = node(busId, phase.charAt(0));
                devices.comment(NumericalAids.COMMENT_MARKER + ": 1 Gohm earth reference of bus " + busId + " - its voltage scope the bus's");
                devices.add("_RLC", "REF_" + node, List.of(node), number(NumericalAids.BUS_EARTH_REFERENCE_OHM) + ",0,0,0,0,?v,");
            }
        }
        List<String> lines = new ArrayList<>();
        lines.add("! Generated by SimuEmt Plus for network '" + network.getId() + "'");
        lines.add("! " + NumericalAids.FILE_LEGEND);
        lines.add("Dt=" + number(settings.timeStepSeconds()) + ";");
        lines.add("tmax=" + number(settings.stopTimeSeconds()) + ";");
        lines.addAll(devices.lines());
        // EMTP reads the first 100 characters of a line and drops the rest without a word - a device's pins cut short, its inputs
        // miscounted ("Input count mismatch for auxiliary functions", a converter's nine-input function under VSC1P's names, 108
        // characters; 2026-11-14): refused here, said so.
        lines.stream().filter(l -> !l.startsWith("!") && l.length() > MAX_LINE).findFirst().ifPresent(l -> {
            throw new PowsyblException("SimuEmt Plus: a netlist line of " + l.length() + " characters, past EMTP's " + MAX_LINE + ": " + l);
        });
        Path netlist = directory.resolve(name(network) + ".net");
        try {
            Files.createDirectories(directory);
            Files.write(netlist, lines, StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            throw new UncheckedIOException("SimuEmt Plus: could not write " + netlist, e);
        }
        return netlist;
    }

    /** The longest line EMTP reads whole. */
    static final int MAX_LINE = 100;

    private static void writeLine(Devices lines, Line line, EmtpSimulationSettings settings) {
        if (line.getExtension(BergeronLineModel.class) != null) {
            writeBergeronLine(lines, line);
            return;
        }
        if (line.getExtension(LineFortescue.class) != null) {
            writeCoupledLine(lines, line, settings);
            return;
        }
        double inductance = line.getX() / omega(settings);
        for (String phase : PHASES) {
            String from = node(endId(line, line.getTerminal1(), 1), phase.charAt(0));
            String to = node(endId(line, line.getTerminal2(), 2), phase.charAt(0));
            lines.add("_RLC", id(line) + "_" + phase, List.of(from, to), rl(line.getR(), inductance));
            damping(lines, id(line) + "_D" + phase, from, to, inductance, settings, "the series inductance");
            charging(lines, id(line) + "_C1" + phase, from, line.getB1(), settings);
            charging(lines, id(line) + "_C2" + phase, to, line.getB2(), settings);
        }
    }

    /**
     * A lumped line with zero-sequence data ({@link LineFortescue}) as EMTP's coupled R-L ({@code _PI}, its generic three-phase version,
     * no capacitance): the self and mutual resistances and inductances of a transposed line ({@link CoupledLineParameters}), as ATP's
     * sequence-value cards; {@code 16L/Dt} across each phase's self inductance. A conductor the line is not running on ({@link
     * CoupledLineParameters#openPhases}) left in the group, dead-ended on nodes of its own, 1 Gohm to earth. Its shunt at each end {@link
     * LineEndShunt}'s, from each connected phase to earth and, with zero-sequence shunt data, between each pair of phases, behind {@code
     * Dt/16C} as a line's charging.
     */
    private static void writeCoupledLine(Devices lines, Line line, EmtpSimulationSettings settings) {
        CoupledLineParameters coupled = CoupledLineParameters.of(line);
        boolean[] open = CoupledLineParameters.openPhases(line);
        String id = id(line);
        String[] from = new String[3];
        String[] to = new String[3];
        for (int k = 0; k < 3; k++) {
            char phase = PHASES[k].charAt(0);
            if (open[k]) {
                from[k] = id + "_OK" + PHASES[k];
                to[k] = id + "_OM" + PHASES[k];
                lines.add("_RLC", id + "_OKR" + PHASES[k], List.of(from[k]), number(NumericalAids.BUS_EARTH_REFERENCE_OHM) + ",0,0,0,0,");
                lines.add("_RLC", id + "_OMR" + PHASES[k], List.of(to[k]), number(NumericalAids.BUS_EARTH_REFERENCE_OHM) + ",0,0,0,0,");
            } else {
                from[k] = node(endId(line, line.getTerminal1(), 1), phase);
                to[k] = node(endId(line, line.getTerminal2(), 2), phase);
            }
        }
        double selfL = coupled.xSelf() / omega(settings);
        double mutualL = coupled.xMutual() / omega(settings);
        List<String> data = new ArrayList<>();
        data.add("_PI;" + id + ";6;6;" + String.join(",", from) + "," + String.join(",", to) + ",");
        // Three phases, generic; R in ohms, L in henries, C, the initial current and voltages' units; no capacitance nor conductance.
        data.add("-3,1,1,1,1,1,1,2,");
        for (double[] values : new double[][] {{coupled.rSelf(), coupled.rMutual()}, {selfL, mutualL}}) {
            for (int row = 0; row < 3; row++) {
                List<String> cells = new ArrayList<>();
                for (int column = 0; column < 3; column++) {
                    cells.add(number(row == column ? values[0] : values[1]));
                }
                data.add(String.join(" ", cells));
            }
        }
        // Its initial conditions, a row per phase - current, voltages at k and m -, left to EMTP's steady state.
        for (int k = 0; k < 3; k++) {
            data.add("0 0 0");
        }
        lines.addBlock("_PI", data);
        LineEndShunt[] shunts = {LineEndShunt.of(line, TwoSides.ONE), LineEndShunt.of(line, TwoSides.TWO)};
        String[][] ends = {from, to};
        for (int k = 0; k < 3; k++) {
            if (open[k]) {
                continue;
            }
            damping(lines, id + "_D" + PHASES[k], from[k], to[k], selfL, settings, "the series self inductance");
            for (int side = 0; side < 2; side++) {
                shunt(lines, id + "_S" + (side + 1) + PHASES[k], ends[side][k], null, shunts[side].groundConductance(), shunts[side].groundSusceptance(), settings);
            }
        }
        for (int side = 0; side < 2; side++) {
            if (!shunts[side].hasPhaseToPhase()) {
                continue;
            }
            for (int k = 0; k < 3; k++) {
                int other = (k + 1) % 3;
                if (open[k] && open[other]) {
                    continue;
                }
                String node = ends[side][open[k] ? other : k];
                String otherNode = open[k] || open[other] ? null : ends[side][other];
                shunt(lines, id + "_P" + (side + 1) + PHASES[k], node, otherNode, shunts[side].phaseToPhaseConductance(), shunts[side].phaseToPhaseSusceptance(),
                        settings);
            }
        }
    }

    /** A shunt {@code G + jB} from {@code node} to {@code other} - earth for {@code null} -: its conductance, and its capacitance behind
     * {@code Dt/16C}, as a line's charging. */
    private static void shunt(Devices lines, String name, String node, String other, double conductanceS, double susceptanceS, EmtpSimulationSettings settings) {
        List<String> nodes = other == null ? List.of(node) : List.of(node, other);
        if (conductanceS != 0.0) {
            lines.add("_RLC", name + "G", nodes, number(1.0 / conductanceS) + ",0,0,0,0,");
        }
        if (susceptanceS != 0.0) {
            double capacitance = susceptanceS / omega(settings);
            lines.comment(NumericalAids.COMMENT_MARKER + ": the R, Dt/16C in series with the line charging");
            lines.add("_RLC", name + "C", nodes, number(NumericalAids.shuntCapacitanceDampingOhm(capacitance, settings.timeStepSeconds())) + ",0,"
                    + number(capacitance) + ",0,0,");
        }
    }

    /**
     * A distributed-parameter line ({@link BergeronLineModel}) as EMTP's constant-parameter line, {@code _TLM}: its three modes in
     * {@link ModalLineParameters#CLARKE}'s order - the ground mode, then the two aerial ones - each its total resistance, its surge
     * impedance and its travel time on a length of 1 (EMTP's input type 3: length, R', Zc, tau), EMTP splitting each resistance R/4 -
     * R/2 - R/4 around two lossless halves as ATP does; {@link ModalLineParameters#CLARKE} its transformation, given rather than EMTP's
     * built-in. Without a ground mode of its own, its ground mode the aerial one: three independent phases. No charging of its own - a
     * travelling wave's capacitance is {@code tau / Zc}.
     */
    private static void writeBergeronLine(Devices lines, Line line) {
        BergeronLineModel model = line.getExtension(BergeronLineModel.class);
        ModalLineParameters modal = ModalLineParameters.of(line);
        if (modal == null) {
            modal = new ModalLineParameters(model.getSurgeImpedance(), model.getTravelTime(), line.getR(), model.getSurgeImpedance(), model.getTravelTime(),
                    line.getR());
        }
        List<String> nodes = new ArrayList<>();
        com.powsybl.iidm.network.Terminal[] terminals = {line.getTerminal1(), line.getTerminal2()};
        for (int side = 1; side <= 2; side++) {
            for (String phase : PHASES) {
                nodes.add(node(endId(line, terminals[side - 1], side), phase.charAt(0)));
            }
        }
        List<String> data = new ArrayList<>();
        data.add("_TLM;" + id(line) + ";6;6;" + String.join(",", nodes) + ",");
        // Three phases, not distortionless, its transformation given, input type 3, units EMTP's first.
        data.add("3,0,0,3,1,1,1,1,");
        for (int mode = 0; mode < ModalLineParameters.MODE_COUNT; mode++) {
            data.add("1 " + number(modal.resistance(mode)) + " " + number(modal.surgeImpedance(mode)) + " " + number(modal.travelTime(mode)));
        }
        for (double[] row : ModalLineParameters.CLARKE) {
            data.add(number(row[0]) + " " + number(row[1]) + " " + number(row[2]));
        }
        data.addAll(List.of("0", "0", "0"));
        lines.addBlock("_TLM", data);
    }

    private static void writeTransformer(Devices lines, TwoWindingsTransformer transformer, EmtpSimulationSettings settings) {
        TransformerWindings windings = TransformerWindings.of(transformer);
        if (windings != null) {
            writeWindingConnectedTransformer(lines, transformer, windings, settings);
            return;
        }
        if (transformer.getOptionalPhaseTapChanger().isPresent()) {
            writePhaseShiftingTransformer(lines, transformer, settings);
            return;
        }
        TapCorrectedImpedance corrected = TapCorrectedImpedance.of(transformer);
        double ratedU1 = transformer.getRatedU1();
        double ratedU2 = corrected.ratedU();
        double toSide1 = ratedU1 * ratedU1 / (ratedU2 * ratedU2);
        double l1 = 0.5 * corrected.x() * toSide1 / omega(settings);
        double l2 = 0.5 * corrected.x() / omega(settings);
        // The excitation admittance, given at side 2, referred to winding 1 - the other way from the leakage.
        double g1 = corrected.g() / toSide1;
        double b1 = Math.abs(corrected.b()) / toSide1;
        String bus1 = endId(transformer, transformer.getTerminal1(), 1);
        String bus2 = endId(transformer, transformer.getTerminal2(), 2);
        for (String phase : PHASES) {
            String winding1 = "T" + id(transformer) + "_1" + phase;
            String winding2 = "T" + id(transformer) + "_2" + phase;
            lines.add("_RLC", id(transformer) + "_W1" + phase, List.of(node(bus1, phase.charAt(0)), winding1), rl(0.5 * corrected.r() * toSide1, l1));
            // Its two windings each to earth: the earth pins left blank, as EMTPWorks writes them.
            lines.add("_Tr0", id(transformer) + "_" + phase, List.of(winding1, "", winding2, ""), number(ratedU2 / ratedU1) + ",,,");
            lines.add("_RLC", id(transformer) + "_W2" + phase, List.of(winding2, node(bus2, phase.charAt(0))), rl(0.5 * corrected.r(), l2));
            if (g1 != 0.0) {
                lines.add("_RLC", id(transformer) + "_RM" + phase, List.of(winding1), rl(1.0 / g1, 0.0));
            }
            if (transformer.getExtension(TransformerSaturation.class) != null) {
                // Its saturable core in place of the linear inductance, its earth pin left blank (EmtpTransformerSaturations).
                lines.add("_Lnonl", id(transformer) + "_LM" + phase, List.of(winding1, ""),
                        EmtpTransformerSaturations.data(transformer, b1, ratedU1 / Math.sqrt(3.0), omega(settings)).toArray(String[]::new));
            } else if (b1 != 0.0) {
                lines.add("_RLC", id(transformer) + "_LM" + phase, List.of(winding1), rl(0.0, 1.0 / (omega(settings) * b1)));
            }
        }
    }

    /** A transformer with winding connections, as ATP wires its three single-phase units - see the class's javadoc. */
    private static void writeWindingConnectedTransformer(Devices lines, TwoWindingsTransformer transformer, TransformerWindings windings,
                                                         EmtpSimulationSettings settings) {
        TapCorrectedImpedance corrected = TapCorrectedImpedance.of(transformer);
        double ratedU1 = transformer.getRatedU1();
        double ratedU2 = corrected.ratedU();
        double toSide1 = ratedU1 * ratedU1 / (ratedU2 * ratedU2);
        double factor1 = TransformerWindings.windingImpedanceFactor(windings.connection1());
        double factor2 = TransformerWindings.windingImpedanceFactor(windings.connection2());
        double winding1Kv = TransformerWindings.windingVoltage(windings.connection1(), ratedU1);
        double winding2Kv = TransformerWindings.windingVoltage(windings.connection2(), ratedU2);
        // The excitation admittance, star-equivalent at side 2, referred to winding 1: a third of it across a delta winding.
        double g1 = corrected.g() / toSide1 / factor1;
        double b1 = Math.abs(corrected.b()) / toSide1 / factor1;
        String id = id(transformer);
        String[] side1 = phaseNodes(endId(transformer, transformer.getTerminal1(), 1));
        double alpha = transformer.getOptionalPhaseTapChanger().map(changer -> changer.getCurrentStep().getAlpha()).orElse(0.0);
        if (alpha != 0.0) {
            // A phase tap changer's angle, cascaded ahead of the bank on side 1: the bank's displacement is wiring, the tap's an angle
            // no wiring produces; its rho is already in side 2's rated voltage.
            side1 = coupling(lines, "PS" + id(transformer), side1, 1.0, alpha);
        }
        String[] side2 = phaseNodes(endId(transformer, transformer.getTerminal2(), 2));
        String neutral1 = neutral(windings.connection1(), windings.groundingR1(), windings.groundingX1(), "N" + id + "_1");
        String neutral2 = neutral(windings.connection2(), windings.groundingR2(), windings.groundingX2(), "N" + id + "_2");
        ZeroSequenceFluxPath fluxPath = ZeroSequenceFluxPath.of(transformer.getExtension(TwoWindingsTransformerFortescue.class));
        for (int unit = 0; unit < 3; unit++) {
            String phase = PHASES[unit];
            int[] terminals1 = windings.side1Terminals(unit);
            int[] terminals2 = windings.side2Terminals(unit);
            String winding1 = "T" + id + "_1" + phase;
            String winding2 = "T" + id + "_2" + phase;
            String end1 = terminal(side1, terminals1[1], neutral1);
            lines.add("_RLC", id + "_W1" + phase, List.of(terminal(side1, terminals1[0], neutral1), winding1),
                    rl(factor1 * 0.5 * corrected.r() * toSide1, factor1 * 0.5 * corrected.x() * toSide1 / omega(settings)));
            if (fluxPath == null) {
                lines.add("_Tr0", id + "_" + phase, List.of(winding1, end1, winding2, terminal(side2, terminals2[1], neutral2)),
                        number(winding2Kv / winding1Kv) + ",,,");
            } else {
                // A three-limb core: a third winding on each unit, the tank path's closed delta at side 2's line voltage.
                String tank = "T" + id + "_Z" + phase;
                lines.add("_Tr0", id + "_" + phase, List.of(winding1, end1, winding2, terminal(side2, terminals2[1], neutral2), tank,
                        tankCorner(id, unit + 1)), number(winding1Kv) + ",2,1,0,0,0,0", number(winding2Kv), number(ratedU2));
                lines.add("_RLC", id + "_WZ" + phase, List.of(tankCorner(id, unit), tank),
                        rl(3.0 * fluxPath.r(), 3.0 * fluxPath.x() / omega(settings)));
            }
            lines.add("_RLC", id + "_W2" + phase, List.of(winding2, terminal(side2, terminals2[0], neutral2)),
                    rl(factor2 * 0.5 * corrected.r(), factor2 * 0.5 * corrected.x() / omega(settings)));
            List<String> across1 = end1.isEmpty() ? List.of(winding1) : List.of(winding1, end1);
            if (g1 != 0.0) {
                lines.add("_RLC", id + "_RM" + phase, across1, rl(1.0 / g1, 0.0));
            }
            if (transformer.getExtension(TransformerSaturation.class) != null) {
                // Its saturable core across winding 1 in place of the linear inductance (EmtpTransformerSaturations), a star winding's
                // earth pin left blank.
                lines.add("_Lnonl", id + "_LM" + phase, List.of(winding1, end1),
                        EmtpTransformerSaturations.data(transformer, b1, winding1Kv, omega(settings)).toArray(String[]::new));
            } else if (b1 != 0.0) {
                lines.add("_RLC", id + "_LM" + phase, across1, rl(0.0, 1.0 / (omega(settings) * b1)));
            }
        }
        earthReference(lines, id + "_1", windings.connection1(), windings.groundingR1(), windings.groundingX1(), neutral1, side1, settings);
        earthReference(lines, id + "_2", windings.connection2(), windings.groundingR2(), windings.groundingX2(), neutral2, side2, settings);
        if (fluxPath != null) {
            tankEarthReferences(lines, id);
        }
    }

    /** Corner {@code corner} (modulo 3) of the tank path's fictitious delta: the node its unit's winding starts from, the previous one's
     * ends on. */
    private static String tankCorner(String id, int corner) {
        return "TANK" + id + "_" + (corner % 3);
    }

    /** The tank path's delta closes on itself and touches nothing else: 0.003 uF from each corner to earth, as ATP. */
    private static void tankEarthReferences(Devices lines, String id) {
        for (int corner = 0; corner < 3; corner++) {
            lines.comment(NumericalAids.COMMENT_MARKER + ": 0.003 uF earth reference of the core's fictitious delta");
            lines.add("_RLC", id + "_CZ" + corner, List.of(tankCorner(id, corner)), "0,0," + number(NumericalAids.FLOATING_WINDING_EARTH_REFERENCE_F) + ",0,0,");
        }
    }

    /**
     * A three-winding transformer as ATP writes it: per phase one three-winding unit, here winding 1's leakage, an ideal unit of one
     * primary and two secondaries ({@code _Tr0}, six pins, each winding at its own rated voltage), and windings 2's and 3's leakages.
     * Each winding its leg's r/x, a ratio tap changer's step folded in, referred from the star bus's voltage to the leg's ({@link
     * TapCorrectedImpedance#referredFromStarBus}); the three legs' excitation admittances summed, referred to winding 1, across it.
     * Without winding connections each leg is star-earthed at its own rated voltage; with them ({@code ThreeWindingsTransformerFortescue}
     * and its clock numbers), wired as {@link ThreeWindingsTransformerWindings} gives, as a two-winding transformer is.
     */
    private static void writeThreeWindingsTransformer(Devices lines, ThreeWindingsTransformer transformer, EmtpSimulationSettings settings) {
        ThreeWindingsTransformerWindings windings = ThreeWindingsTransformerWindings.of(transformer);
        if (windings == null && transformer.getLegStream().anyMatch(leg -> leg.getOptionalPhaseTapChanger().isPresent())) {
            writePhaseShiftingCapableTransformer(lines, transformer, settings);
            return;
        }
        ZeroSequenceFluxPath fluxPath = ZeroSequenceFluxPath.of(transformer.getExtension(ThreeWindingsTransformerFortescue.class));
        List<ThreeWindingsTransformer.Leg> legs = List.of(transformer.getLeg1(), transformer.getLeg2(), transformer.getLeg3());
        TapCorrectedImpedance[] values = new TapCorrectedImpedance[3];
        String[][] legNodes = new String[3][];
        String[] neutrals = new String[3];
        WindingConnectionType[] connections = new WindingConnectionType[3];
        String id = id(transformer);
        for (int k = 0; k < 3; k++) {
            values[k] = TapCorrectedImpedance.ofLeg(legs.get(k)).referredFromStarBus(transformer.getRatedU0());
            legNodes[k] = phaseNodes(endId(transformer, legs.get(k).getTerminal(), k + 1));
            double alpha = legs.get(k).getOptionalPhaseTapChanger().map(changer -> changer.getCurrentStep().getAlpha()).orElse(0.0);
            if (alpha != 0.0) {
                // The leg's tap angle, cascaded between its bus and its windings. The leg lags the star by the tap's angle
                // (PhaseShiftCoefficients#legAlphaDegrees), but this block runs the other way, from the leg's bus back to the winding:
                // minus that, as ATP writes it - with legAlphaDegrees itself, the leg's bus came out 2 alpha off the load flow.
                legNodes[k] = coupling(lines, "PS" + id + "_" + (k + 1), legNodes[k], 1.0, -PhaseShiftCoefficients.legAlphaDegrees(alpha));
            }
            connections[k] = windings == null ? WindingConnectionType.Y_GROUNDED : windings.connection(k + 1);
            neutrals[k] = windings == null ? "" : neutral(connections[k], windings.groundingR(k + 1), windings.groundingX(k + 1), "N" + id + "_" + (k + 1));
        }
        // The legs' excitation admittances at winding 1, a third of it across a delta winding.
        double g1 = 0.0;
        double b1 = 0.0;
        for (TapCorrectedImpedance leg : values) {
            double toWinding1 = leg.ratedU() / values[0].ratedU() * (leg.ratedU() / values[0].ratedU());
            g1 += leg.g() * toWinding1;
            b1 += Math.abs(leg.b()) * toWinding1;
        }
        g1 /= TransformerWindings.windingImpedanceFactor(connections[0]);
        b1 /= TransformerWindings.windingImpedanceFactor(connections[0]);
        double[] windingKv = new double[3];
        for (int k = 0; k < 3; k++) {
            // Without connections, each winding at its leg's rated voltage, as ATP's VRAT fields: only the ratios count.
            windingKv[k] = windings == null ? values[k].ratedU() : TransformerWindings.windingVoltage(connections[k], values[k].ratedU());
        }
        for (int unit = 0; unit < 3; unit++) {
            String phase = PHASES[unit];
            String[] from = new String[3];
            String[] to = new String[3];
            for (int k = 0; k < 3; k++) {
                int[] terminals = windings == null ? new int[] {unit, TransformerWindings.NEUTRAL} : windings.terminals(k + 1, unit);
                from[k] = terminal(legNodes[k], terminals[0], neutrals[k]);
                to[k] = terminal(legNodes[k], terminals[1], neutrals[k]);
            }
            String primary = "T" + id + "_1" + phase;
            String winding2 = "T" + id + "_2" + phase;
            String winding3 = "T" + id + "_3" + phase;
            String[] inner = {primary, winding2, winding3};
            for (int k = 0; k < 3; k++) {
                double factor = TransformerWindings.windingImpedanceFactor(connections[k]);
                lines.add("_RLC", id + "_W" + (k + 1) + phase, List.of(from[k], inner[k]),
                        rl(factor * values[k].r(), factor * values[k].x() / omega(settings)));
            }
            if (fluxPath == null) {
                lines.add("_Tr0", id + "_" + phase, List.of(primary, to[0], winding2, to[1], winding3, to[2]),
                        number(windingKv[0]) + ",2,1,0,0,0,0", number(windingKv[1]), number(windingKv[2]));
            } else {
                // A three-limb core: a fourth winding on each unit, the tank path's closed delta at the star bus's voltage - the base
                // IIDM gives every leg's impedance on, this one's included.
                String tank = "T" + id + "_Z" + phase;
                lines.add("_Tr0", id + "_" + phase, List.of(primary, to[0], winding2, to[1], winding3, to[2], tank, tankCorner(id, unit + 1)),
                        number(windingKv[0]) + ",3,1,0,0,0,0", number(windingKv[1]), number(windingKv[2]), number(transformer.getRatedU0()));
                lines.add("_RLC", id + "_WZ" + phase, List.of(tankCorner(id, unit), tank),
                        rl(3.0 * fluxPath.r(), 3.0 * fluxPath.x() / omega(settings)));
            }
            List<String> across1 = to[0].isEmpty() ? List.of(primary) : List.of(primary, to[0]);
            if (g1 != 0.0) {
                lines.add("_RLC", id + "_RM" + phase, across1, rl(1.0 / g1, 0.0));
            }
            if (transformer.getExtension(TransformerSaturation.class) != null) {
                // Its saturable core across winding 1 behind its leakage, the star point referred to winding 1, in place of the linear
                // inductance (EmtpTransformerSaturations), a star winding's earth pin left blank; on the voltage winding 1 sees - without
                // connections its leg's star voltage, the unit written at line voltages since only their ratios count.
                double coreKv = windings == null ? values[0].ratedU() / Math.sqrt(3.0) : windingKv[0];
                lines.add("_Lnonl", id + "_LM" + phase, List.of(primary, to[0]),
                        EmtpTransformerSaturations.data(transformer, coreKv, omega(settings)).toArray(String[]::new));
            } else if (b1 != 0.0) {
                lines.add("_RLC", id + "_LM" + phase, across1, rl(0.0, 1.0 / (omega(settings) * b1)));
            }
        }
        if (windings != null) {
            for (int k = 0; k < 3; k++) {
                earthReference(lines, id + "_" + (k + 1), connections[k], windings.groundingR(k + 1), windings.groundingX(k + 1), neutrals[k],
                        legNodes[k], settings);
            }
        }
        if (fluxPath != null) {
            tankEarthReferences(lines, id);
        }
    }

    /**
     * A two-winding transformer with a phase tap changer and no winding connections, as ATP writes it: a T around an ideal phase-shifting
     * coupling ({@link #coupling}) - half the leakage on each side, each half referred to its own side, {@code 16L/Dt} across it; the
     * excitation admittance from the T's middle, the coupling's input, to earth, referred to side 1; the coupling at the windings' ratio
     * (a ratio tap's and the phase tap's rho folded in, {@link TapCorrectedImpedance}) and the step's angle.
     */
    private static void writePhaseShiftingTransformer(Devices lines, TwoWindingsTransformer transformer, EmtpSimulationSettings settings) {
        TapCorrectedImpedance corrected = TapCorrectedImpedance.of(transformer);
        double ratedU1 = transformer.getRatedU1();
        double ratedU2 = corrected.ratedU();
        double toSide1 = ratedU1 * ratedU1 / (ratedU2 * ratedU2);
        double l1 = 0.5 * corrected.x() * toSide1 / omega(settings);
        double l2 = 0.5 * corrected.x() / omega(settings);
        double g1 = corrected.g() / toSide1;
        double b1 = Math.abs(corrected.b()) / toSide1;
        String id = id(transformer);
        String[] side1 = phaseNodes(endId(transformer, transformer.getTerminal1(), 1));
        String[] side2 = phaseNodes(endId(transformer, transformer.getTerminal2(), 2));
        String[] middle = new String[3];
        for (int p = 0; p < 3; p++) {
            middle[p] = "T" + id + "_1" + PHASES[p];
            lines.add("_RLC", id + "_W1" + PHASES[p], List.of(side1[p], middle[p]), rl(0.5 * corrected.r() * toSide1, l1));
            damping(lines, id + "_D1" + PHASES[p], side1[p], middle[p], l1, settings, "half the leakage");
            if (g1 != 0.0) {
                lines.add("_RLC", id + "_RM" + PHASES[p], List.of(middle[p]), rl(1.0 / g1, 0.0));
            }
            if (b1 != 0.0) {
                lines.add("_RLC", id + "_LM" + PHASES[p], List.of(middle[p]), rl(0.0, 1.0 / (omega(settings) * b1)));
            }
        }
        String[] ideal = coupling(lines, "PS" + id, middle, ratedU2 / ratedU1, transformer.getPhaseTapChanger().getCurrentStep().getAlpha());
        for (int p = 0; p < 3; p++) {
            lines.add("_RLC", id + "_W2" + PHASES[p], List.of(ideal[p], side2[p]), rl(0.5 * corrected.r(), l2));
            damping(lines, id + "_D2" + PHASES[p], ideal[p], side2[p], l2, settings, "half the leakage");
        }
    }

    /**
     * A three-winding transformer with a phase-shifting leg and no winding connections, as ATP writes it: the star point an explicit node
     * per phase, each leg on it - a ratio-only leg an ideal unit at {@code U_leg / U0} then its leakage, a phase-shifting leg a coupling
     * ({@link #coupling}) at that ratio and its angle ({@link PhaseShiftCoefficients#legAlphaDegrees}) then its leakage, {@code 16L/Dt}
     * across that one; each leg's excitation admittance on the star node, referred to {@code U0}.
     */
    private static void writePhaseShiftingCapableTransformer(Devices lines, ThreeWindingsTransformer transformer, EmtpSimulationSettings settings) {
        String id = id(transformer);
        double ratedU0 = transformer.getRatedU0();
        String[] star = {"S" + id + "a", "S" + id + "b", "S" + id + "c"};
        List<ThreeWindingsTransformer.Leg> legs = List.of(transformer.getLeg1(), transformer.getLeg2(), transformer.getLeg3());
        for (int k = 0; k < 3; k++) {
            ThreeWindingsTransformer.Leg leg = legs.get(k);
            TapCorrectedImpedance values = TapCorrectedImpedance.ofLeg(leg).referredFromStarBus(ratedU0);
            String[] bus = phaseNodes(endId(transformer, leg.getTerminal(), k + 1));
            double ratio = values.ratedU() / ratedU0;
            double inductance = values.x() / omega(settings);
            String legId = id + "_" + (k + 1);
            if (leg.getOptionalPhaseTapChanger().isPresent()) {
                String[] ideal = coupling(lines, "PS" + legId, star, ratio,
                        PhaseShiftCoefficients.legAlphaDegrees(leg.getPhaseTapChanger().getCurrentStep().getAlpha()));
                for (int p = 0; p < 3; p++) {
                    lines.add("_RLC", legId + "_W" + PHASES[p], List.of(ideal[p], bus[p]), rl(values.r(), inductance));
                    damping(lines, legId + "_D" + PHASES[p], ideal[p], bus[p], inductance, settings, "the leg's leakage");
                }
            } else {
                for (int p = 0; p < 3; p++) {
                    String winding = "T" + legId + PHASES[p];
                    lines.add("_Tr0", legId + "_" + PHASES[p], List.of(star[p], "", winding, ""), number(ratio) + ",,,");
                    lines.add("_RLC", legId + "_W" + PHASES[p], List.of(winding, bus[p]), rl(values.r(), inductance));
                }
            }
            double g0 = values.g() * ratio * ratio;
            double b0 = Math.abs(values.b()) * ratio * ratio;
            for (int p = 0; p < 3; p++) {
                if (g0 != 0.0) {
                    lines.add("_RLC", legId + "_RM" + PHASES[p], List.of(star[p]), rl(1.0 / g0, 0.0));
                }
                if (b0 != 0.0) {
                    lines.add("_RLC", legId + "_LM" + PHASES[p], List.of(star[p]), rl(0.0, 1.0 / (omega(settings) * b0)));
                }
            }
        }
    }

    /**
     * An ideal three-phase coupling at ratio {@code rho} and angle {@code alphaDegrees}, from {@code inputs} to the three nodes it returns -
     * ATP's {@code AtpPhaseShiftingCoupling} in EMTP's ideal units: for each output phase, a chain from earth of one ideal unit per input
     * phase ({@code _Tr0}), its primary from that input to earth, its secondary adding {@code rho} times the circulant coefficient {@link
     * PhaseShiftCoefficients} gives of that input's voltage to the chain, its terminals swapped for a negative one - ampere-turns
     * conserved by the units themselves. A zero coefficient adds nothing, and no unit.
     */
    private static String[] coupling(Devices lines, String name, String[] inputs, double rho, double alphaDegrees) {
        double[] k = PhaseShiftCoefficients.compute(alphaDegrees);
        String[] outputs = new String[3];
        for (int out = 0; out < 3; out++) {
            String chain = "";
            for (int in = 0; in < 3; in++) {
                double ratio = rho * PhaseShiftCoefficients.coefficientAt(k, out, in);
                if (ratio == 0.0) {
                    continue;
                }
                String next = name + "_" + PHASES[out] + (in + 1);
                List<String> secondary = ratio > 0.0 ? List.of(next, chain) : List.of(chain, next);
                lines.add("_Tr0", name + "_" + PHASES[out] + PHASES[in], List.of(inputs[in], "", secondary.get(0), secondary.get(1)),
                        number(Math.abs(ratio)) + ",,,");
                chain = next;
            }
            outputs[out] = chain;
        }
        return outputs;
    }

    /** A side's star point: earth ({@code ""}) when solidly earthed, the node {@code name} otherwise; none for a delta. */
    private static String neutral(WindingConnectionType connection, double groundingR, double groundingX, String name) {
        if (connection == WindingConnectionType.DELTA) {
            return null;
        }
        return connection == WindingConnectionType.Y_GROUNDED && groundingR == 0.0 && groundingX == 0.0 ? "" : name;
    }

    /** A winding's terminal: its side's node of phase {@code terminal}, or the star point. */
    private static String terminal(String[] phaseNodes, int terminal, String neutral) {
        return terminal == TransformerWindings.NEUTRAL ? neutral : phaseNodes[terminal];
    }

    /** What ties a side to earth: its star point's grounding impedance and 0.003 uF across it, 0.003 uF from an isolated star point, 0.003
     * uF from each phase of a delta side - ATP's. */
    private static void earthReference(Devices lines, String name, WindingConnectionType connection, double groundingR, double groundingX,
                                       String neutral, String[] phaseNodes, EmtpSimulationSettings settings) {
        String capacitor = "0,0," + number(NumericalAids.FLOATING_WINDING_EARTH_REFERENCE_F) + ",0,0,";
        if (connection == WindingConnectionType.DELTA) {
            for (int p = 0; p < phaseNodes.length; p++) {
                lines.comment(NumericalAids.COMMENT_MARKER + ": 0.003 uF earth reference of a delta side's phase");
                lines.add("_RLC", name + "_CD" + PHASES[p], List.of(phaseNodes[p]), capacitor);
            }
        } else if (connection == WindingConnectionType.Y) {
            lines.comment(NumericalAids.COMMENT_MARKER + ": 0.003 uF earth reference of an isolated star point");
            lines.add("_RLC", name + "_CN", List.of(neutral), capacitor);
        } else if (!neutral.isEmpty()) {
            lines.add("_RLC", name + "_ZN", List.of(neutral), rl(groundingR, groundingX / omega(settings)));
            // Across its grounding impedance, the isolated star point's earth reference too, as upstream's backends have it.
            lines.comment(NumericalAids.COMMENT_MARKER + ": 0.003 uF earth reference across an impedance-earthed star point");
            lines.add("_RLC", name + "_CN", List.of(neutral), capacitor);
        }
    }

    private static String[] phaseNodes(String busId) {
        return new String[] {node(busId, 'a'), node(busId, 'b'), node(busId, 'c')};
    }

    /** A line end's charging, {@code susceptanceS} to earth from {@code node}: its capacitance, {@code Dt/16C} in series with it - one
     * branch, as ATP's card; none without susceptance. */
    private static void charging(Devices lines, String name, String node, double susceptanceS, EmtpSimulationSettings settings) {
        if (susceptanceS == 0.0) {
            return;
        }
        double capacitance = susceptanceS / omega(settings);
        lines.comment(NumericalAids.COMMENT_MARKER + ": the R, Dt/16C in series with the line charging");
        lines.add("_RLC", name, List.of(node), number(NumericalAids.shuntCapacitanceDampingOhm(capacitance, settings.timeStepSeconds())) + ",0,"
                + number(capacitance) + ",0,0,");
    }

    /**
     * Branch {@code index} of a fault, numbered across the run's faults: its switch from its first phase on the fault's bus to node
     * {@code FLT<index>}, then its closed resistance to earth or to its other phase.
     */
    private static void writeFaultBranch(Devices lines, BusFault fault, BusFault.Branch branch, int index, EmtpSimulationSettings settings) {
        String inner = "FLT" + index;
        String label = sanitize(fault.id()) + "_" + branch.label();
        double margin = fault.clearing() == FaultClearing.AT_ORDER ? ANY_CURRENT_AMPERES : 0.0;
        lines.add("_Sw0", label, List.of(node(fault.busId(), branch.from()), inner),
                number(NumericalAids.switchingInstant(fault.closeTimeSeconds(), settings.timeStepSeconds())) + ","
                        + number(NumericalAids.switchingInstant(fault.openTimeSeconds(), settings.timeStepSeconds())) + "," + number(margin)
                        + ",0,0,,1,.1,.001,5,?i,");
        lines.add("_RLC", label + "_R", branch.toEarth() ? List.of(inner) : List.of(inner, node(fault.busId(), branch.to())),
                rl(fault.onResistanceOhm(), 0.0));
    }

    private static void writeLoad(Devices lines, Load load, EmtpSimulationSettings settings) {
        String busId = load.getTerminal().getBusBreakerView().getBus().getId();
        for (LoadBranches.Branch branch : LoadBranches.of(load)) {
            String phase = String.valueOf(Character.toLowerCase(branch.from()));
            double v2 = branch.referenceVoltageVolts() * branch.referenceVoltageVolts();
            double s2 = (branch.pMw() * branch.pMw() + branch.qMvar() * branch.qMvar()) * 1.0e12;
            double resistance = v2 * branch.pMw() * 1.0e6 / s2;
            double inductance = v2 * branch.qMvar() * 1.0e6 / s2 / omega(settings);
            if (inductance < 0.0) {
                // Capacitive: a capacitance of the same reactance in series, never the negative inductance, whose branch diverges -
                // its resistance raised to NumericalAids#capacitiveLoadSeriesResistanceOhm's at the least, as ATP's.
                double capacitance = -1.0 / (omega(settings) * omega(settings) * inductance);
                lines.comment(NumericalAids.COMMENT_MARKER + ": the load resistance at Dt/16C at the least, in series with its capacitance");
                lines.add("_RLC", id(load) + "_C" + phase, List.of(node(busId, branch.from())), number(NumericalAids.capacitiveLoadSeriesResistanceOhm(
                        resistance, capacitance, settings.timeStepSeconds())) + ",0," + number(capacitance) + ",0,0,");
                continue;
            }
            String inner = "Z" + id(load) + phase;
            lines.add("_RLC", id(load) + "_R" + phase, List.of(node(busId, branch.from()), inner), rl(resistance, 0.0));
            lines.add("_RLC", id(load) + "_L" + phase, List.of(inner), rl(0.0, inductance));
            damping(lines, id(load) + "_D" + phase, inner, null, inductance, settings, "the load inductance");
        }
    }

    private static void writeInfiniteBus(Devices lines, Generator generator, EmtpSimulationSettings settings) {
        writeInfiniteBus(lines, generator, (InfiniteBusGeneratorModel) generator.getExtension(GeneratorModel.class), settings);
    }

    /** An infinite bus anchored on {@code generator} - a generator or a load ({@link InfiniteBusLoadModel}), which changes nothing but
     * where it sits: its EMF behind its Thevenin impedance. */
    private static void writeInfiniteBus(Devices lines, com.powsybl.iidm.network.Injection<?> generator, InfiniteBusModel model, EmtpSimulationSettings settings) {
        Bus bus = generator.getTerminal().getBusBreakerView().getBus();
        double nominalKv = bus.getVoltageLevel().getNominalV();
        InfiniteBusEmf emf = InfiniteBusEmf.fromLoadFlow(generator, model, settings.nominalFrequencyHz(), settings.timeStepSeconds());
        // The vector-group displacement between the load flow's reference and the bus, as for any source (VectorGroupOffsets).
        double offset = VectorGroupOffsets.of(generator.getNetwork()).degrees(bus);
        double resistance = NumericalAids.sourceSeriesResistanceOhm(InfiniteBusEmf.theveninResistanceOhm(model, nominalKv));
        double inductance = InfiniteBusEmf.theveninReactanceOhm(model, nominalKv) / omega(settings);
        for (int p = 0; p < PHASES.length; p++) {
            String phase = PHASES[p];
            String source = "E" + id(generator) + phase;
            double angle = Math.IEEEremainder(emf.angleDegrees() + offset - 120.0 * p, 360.0);
            lines.add("_Vsine", id(generator) + "_" + phase, List.of(source),
                    number(emf.crestPerPhaseVolts()) + "," + number(settings.nominalFrequencyHz()) + "," + number(angle) + "," + STEADY_STATE_START + "," + NEVER + ",");
            String to = node(bus.getId(), phase.charAt(0));
            lines.add("_RLC", id(generator) + "_Z" + phase, List.of(source, to), rl(resistance, inductance));
            damping(lines, id(generator) + "_D" + phase, source, to, inductance, settings, "the series inductance");
        }
    }

    /** {@code 16L/Dt} across {@code inductanceH} from {@code from} to {@code to} - earth if {@code null}; none without inductance. */
    private static void damping(Devices lines, String name, String from, String to, double inductanceH, EmtpSimulationSettings settings,
                                String across) {
        if (inductanceH == 0.0) {
            return;
        }
        lines.comment(NumericalAids.COMMENT_MARKER + ": 16L/Dt across " + across);
        lines.add("_RLC", name, to == null ? List.of(from) : List.of(from, to),
                rl(NumericalAids.seriesInductanceDampingOhm(inductanceH, settings.timeStepSeconds()), 0.0));
    }

    /**
     * The devices, one block per part: EMTP reads a netlist part by part - a part met again after another is misread (an infinite
     * bus's second phase written after its first phase's impedance came out at 0 V, its first phase's bus on its EMF, near which EMTP
     * saw "a floating network condition") - so they are written grouped, the parts in alphabetical order as EMTPWorks sorts them.
     * A comment goes with the device that follows it.
     */
    private static final class Devices {

        private final Map<String, List<String>> blocks = new TreeMap<>();
        private final List<String> pendingComments = new ArrayList<>();

        void comment(String text) {
            pendingComments.add("! " + text);
        }

        /** A device: its header line - part, name, its pins twice, its nodes - and its data line. */
        void add(String part, String name, List<String> nodes, String... data) {
            List<String> block = blocks.computeIfAbsent(part, k -> new ArrayList<>());
            block.addAll(pendingComments);
            pendingComments.clear();
            block.add(part + ";" + name + ";" + nodes.size() + ";" + nodes.size() + ";" + String.join(",", nodes) + ",");
            block.addAll(List.of(data));
        }

        /** A device written whole - its header lines and its data - as a part of several pins per phase has it. */
        void addBlock(String part, List<String> device) {
            List<String> block = blocks.computeIfAbsent(part, k -> new ArrayList<>());
            block.addAll(pendingComments);
            pendingComments.clear();
            block.addAll(device);
        }

        List<String> lines() {
            return blocks.values().stream().flatMap(List::stream).toList();
        }
    }

    /** An {@code _RLC}'s data: R and L, no capacitance, no initial condition. */
    private static String rl(double resistanceOhm, double inductanceH) {
        return number(resistanceOhm) + "," + number(inductanceH) + ",0,0,0,";
    }

    /** What this writer cannot write yet, said for each element. */
    static List<String> unsupported(Network network) {
        List<String> reasons = new ArrayList<>();
        for (Line line : network.getLines()) {
            if ((line.getG1() != 0.0 || line.getG2() != 0.0) && line.getExtension(LineFortescue.class) == null) {
                reasons.add("line '" + line.getId() + "' has a shunt conductance");
            }
        }
        // What a line or a transformer carries beyond its circuit, its winding connections, a Bergeron model and a ZnO arrester - a
        // lumped line's zero-sequence data - is not written yet: refused rather than left out.
        Stream.of(network.getLineStream(), network.getTwoWindingsTransformerStream(), network.getThreeWindingsTransformerStream())
                .flatMap(s -> s.map(c -> (Identifiable<?>) c))
                .forEach(c -> c.getExtensions().stream()
                        .filter(e -> !(e instanceof BergeronLineModel || e instanceof ZnOArresterModel<?> || e instanceof TransformerSaturation<?>
                                || e instanceof LineFortescue
                                || e instanceof TwoWindingsTransformerFortescue || e instanceof ThreeWindingsTransformerFortescue
                                || e instanceof TwoWindingsTransformerPhaseAngleClock || e instanceof ThreeWindingsTransformerPhaseAngleClock))
                        .forEach(e -> reasons.add("'" + c.getId() + "' has a " + e.getClass().getSimpleName().replace("Impl", "")
                                + ", which is not written yet")));
        // A transformer's saturable core, upstream's since its 3f8bfe36: written on a bank of single-phase units, two- or three-winding,
        // without a three-limb core or a phase tap changer (EmtpTransformerSaturations), refused by name elsewhere - and on anything but
        // a transformer, which has no core.
        EmtSupportedModels.saturationReasons(network, "EMTP", EmtpTransformerSaturations::written)
                .forEach(reason -> reasons.add(reason.strip().substring(2)));
        network.getTwoWindingsTransformerStream().filter(t -> t.getExtension(TransformerSaturation.class) != null && EmtpTransformerSaturations.written(t))
                .forEach(t -> TransformerSaturation.unsupportedReasons(t).forEach(reason -> reasons.add("transformer '" + t.getId() + "': " + reason)));
        network.getThreeWindingsTransformerStream().filter(t -> t.getExtension(TransformerSaturation.class) != null && EmtpTransformerSaturations.written(t))
                .forEach(t -> TransformerSaturation.unsupportedReasons(t).forEach(reason -> reasons.add("transformer '" + t.getId() + "': " + reason)));
        for (Line line : network.getLines()) {
            if (line.getExtension(LineFortescue.class) != null && line.getExtension(BergeronLineModel.class) == null) {
                CoupledLineParameters.unsupportedReasons(line).forEach(reason -> reasons.add("line '" + line.getId() + "': " + reason));
            }
            if (line.getExtension(BergeronLineModel.class) != null) {
                ModalLineParameters.unsupportedReasons(line).forEach(reason -> reasons.add("line '" + line.getId() + "': " + reason));
            }
        }
        for (Load load : network.getLoads()) {
            if (load.getExtension(LoadModel.class) instanceof InfiniteBusLoadModel || EmtpInductionMotors.isMotor(load)) {
                continue;
            }
            if (EmtpConstantPowerLoads.isConstantPower(load)) {
                if (inService(load)) {
                    EmtpConstantPowerLoads.unsupportedReasons(load).forEach(reason -> reasons.add("load '" + load.getId() + "': " + reason));
                }
            } else if (load.getExtension(LoadModel.class) != null) {
                reasons.add("load '" + load.getId() + "' has a load model, " + load.getExtension(LoadModel.class).getClass().getSimpleName());
            } else if (LoadBranches.isDelta(load)) {
                reasons.add("load '" + load.getId() + "' is delta-connected");
            }
        }
        for (Generator generator : network.getGeneratorStream().filter(EmtpNetlistWriter::inService).toList()) {
            if (EmtpWindTurbines.isWindTurbine(generator)) {
                List<String> turbineReasons = EmtpWindTurbines.unsupportedReasons(generator);
                if (!turbineReasons.isEmpty()) {
                    reasons.add("generator '" + generator.getId() + "': " + String.join(", ", turbineReasons));
                }
            } else if (EmtpSynchronousMachines.isMachine(generator)) {
                List<String> machineReasons = EmtpSynchronousMachines.unsupportedReasons(generator);
                if (!machineReasons.isEmpty()) {
                    reasons.add("generator '" + generator.getId() + "': " + String.join(", ", machineReasons));
                }
            } else if (!(generator.getExtension(GeneratorModel.class) instanceof InfiniteBusGeneratorModel) && !BlackBoxModels.coversMachine(generator)
                    && !BlackBoxModels.coversInverter(generator)) {
                reasons.add("generator '" + generator.getId() + "' is neither an infinite bus nor a synchronous machine");
            }
        }
        for (TwoWindingsTransformer transformer : network.getTwoWindingsTransformers()) {
            List<String> windingReasons = TransformerWindings.unsupportedReasons(transformer);
            if (!windingReasons.isEmpty()) {
                reasons.add("transformer '" + transformer.getId() + "': " + String.join(", ", windingReasons));
            }
        }
        for (ThreeWindingsTransformer transformer : network.getThreeWindingsTransformers()) {
            List<String> windingReasons = ThreeWindingsTransformerWindings.unsupportedReasons(transformer);
            if (!windingReasons.isEmpty()) {
                reasons.add("transformer '" + transformer.getId() + "': " + String.join(", ", windingReasons));
            }
        }
        // Each voltage source converter, and the DC side.
        network.getVoltageSourceConverterStream().forEach(converter -> {
            List<String> converterReasons = EmtpVoltageSourceConverters.unsupportedReasons(converter);
            if (!converterReasons.isEmpty()) {
                reasons.add("voltage source converter '" + converter.getId() + "': " + String.join(", ", converterReasons));
            }
        });
        reasons.addAll(EmtpVoltageSourceConverters.unsupportedDcReasons(network));
        reasons.addAll(EmtpBlackBoxes.unsupportedReasons(network));
        network.getStaticVarCompensatorStream().filter(EmtpNetlistWriter::inService).forEach(svc -> {
            List<String> svcReasons = EmtpStaticVarCompensators.unsupportedReasons(svc);
            if (!svcReasons.isEmpty()) {
                reasons.add("static var compensator '" + svc.getId() + "': " + String.join(", ", svcReasons));
            }
        });
        network.getBatteryStream().filter(EmtpNetlistWriter::inService).forEach(battery -> {
            List<String> batteryReasons = EmtpBatteries.unsupportedReasons(battery);
            if (!batteryReasons.isEmpty()) {
                reasons.add("battery '" + battery.getId() + "': " + String.join(", ", batteryReasons));
            }
        });
        // What starts from its bus's load-flow operating point cannot on a bus the load flow left de-energized - behind an open switch.
        Stream.of(network.getGeneratorStream(), network.getStaticVarCompensatorStream(), network.getBatteryStream(),
                        network.getLoadStream().filter(l -> l.getExtension(LoadModel.class) instanceof InfiniteBusLoadModel || EmtpInductionMotors.isMotor(l)))
                .flatMap(st -> st.map(c -> (com.powsybl.iidm.network.Injection<?>) c))
                .filter(c -> c.getTerminal().getBusBreakerView().getBus() != null && Double.isNaN(c.getTerminal().getBusBreakerView().getBus().getV()))
                .forEach(c -> reasons.add("'" + c.getId() + "' is on bus '" + c.getTerminal().getBusBreakerView().getBus().getId()
                        + "', which the load flow left de-energized"));
        network.getHvdcLineStream().forEach(hvdc -> reasons.add("'" + hvdc.getId() + "' is of a kind not written yet"));
        return reasons;
    }

    /** The resistance of a {@link Ground}'s solid earthing, per phase: ATP's. */
    private static final double GROUND_CONNECTION_OHM = 1.0e-2;

    /**
     * A shunt compensator, per phase to earth, as ATP writes it: its conductance's resistance; its susceptance a reactor's inductance
     * ({@code B < 0}) or a bank's capacitance ({@code B > 0}), {@code Dt/16C} in series with the bank as with a line's charging.
     */
    private static void writeShunt(Devices lines, ShuntCompensator shunt, EmtpSimulationSettings settings) {
        double g = shunt.getG();
        double b = shunt.getB();
        String busId = shunt.getTerminal().getBusBreakerView().getBus().getId();
        for (String phase : PHASES) {
            String node = node(busId, phase.charAt(0));
            if (g != 0.0) {
                lines.add("_RLC", id(shunt) + "_G" + phase, List.of(node), rl(1.0 / g, 0.0));
            }
            if (b < 0.0) {
                lines.add("_RLC", id(shunt) + "_L" + phase, List.of(node), rl(0.0, -1.0 / (b * omega(settings))));
            } else if (b > 0.0) {
                double capacitance = b / omega(settings);
                lines.comment(NumericalAids.COMMENT_MARKER + ": the R, Dt/16C in series with the capacitor bank");
                lines.add("_RLC", id(shunt) + "_C" + phase, List.of(node), number(NumericalAids.shuntCapacitanceDampingOhm(capacitance, settings.timeStepSeconds()))
                        + ",0," + number(capacitance) + ",0,0,");
            }
        }
    }

    /** The node of {@code connectable}'s end {@code side} on {@code terminal}: its bus's, or, disconnected, a node of its own - {@code
     * <id>_O<side>} - as upstream's backends give an open end, nothing between it and the bus it would be on. */
    private static String endId(Identifiable<?> connectable, com.powsybl.iidm.network.Terminal terminal, int side) {
        Bus bus = terminal.getBusBreakerView().getBus();
        if (bus != null && OPERATED_ENDS.get() != null && OPERATED_ENDS.get().contains(operatedEndKey(connectable.getId(), side))) {
            return operatedEnd(connectable.getId(), side);
        }
        return bus != null ? bus.getId() : openEnd(connectable, side);
    }

    /** The branch ends the run being written operates ({@link BranchOperation}): each a node of its own, {@link #operatedEnd}. */
    private static final ThreadLocal<java.util.Set<String>> OPERATED_ENDS = new ThreadLocal<>();

    private static String operatedEndKey(String branchId, int side) {
        return branchId + "#" + side;
    }

    /** An operated branch end's node: {@code <branch>_E<side>}, its breaker between it and its bus. */
    private static String operatedEnd(String branchId, int side) {
        return sanitize(branchId) + "_E" + side;
    }

    /** Why {@code operation} cannot be written yet - empty if it can: a line's or a two-winding transformer's end connected in the load
     * flow, opened once and reclosed once after at most. */
    private static List<String> unsupportedBranchOperationReasons(Network network, BranchOperation operation, List<? extends EmtEvent> events) {
        List<String> reasons = new ArrayList<>();
        com.powsybl.iidm.network.Branch<?> branch = network.getBranch(operation.branchId());
        if (!(branch instanceof Line || branch instanceof TwoWindingsTransformer) || branch.getTerminal(operation.side()).getBusBreakerView().getBus() == null) {
            reasons.add("branch '" + operation.branchId() + "' end " + operation.side().getNum() + " is operated but as a connected line's or two-winding"
                    + " transformer's, which is not written yet");
            return reasons;
        }
        List<BranchOperation> operations = events.stream().filter(e -> e instanceof BranchOperation o && o.branchId().equals(operation.branchId())
                && o.side() == operation.side()).map(BranchOperation.class::cast).sorted(java.util.Comparator.comparingDouble(BranchOperation::timeSeconds)).toList();
        boolean openThenClose = operations.size() == 2 && operations.get(0).action() == BreakerAction.OPEN && operations.get(1).action() == BreakerAction.CLOSE;
        if (!(operations.size() == 1 && operations.get(0).action() == BreakerAction.OPEN || openThenClose)) {
            reasons.add("branch '" + operation.branchId() + "' end " + operation.side().getNum() + " is operated but opened once, then reclosed once at"
                    + " most, which is not written yet");
        }
        return reasons;
    }

    /**
     * Each operated branch end's breaker, its three poles from the bus to the end's node - earthed through 1 Gohm as a bus is, added to
     * {@code referenced}: closed from the steady state, opened at its order at its current's first zero, or whatever its current ({@link
     * FaultClearing#AT_ORDER}); reclosed, a second switch beside it closing then, as ATP's.
     */
    private static void branchBreakers(Devices devices, Network network, List<? extends EmtEvent> events, EmtpSimulationSettings settings, List<String> referenced) {
        java.util.Map<String, List<BranchOperation>> byEnd = new java.util.LinkedHashMap<>();
        events.stream().filter(BranchOperation.class::isInstance).map(BranchOperation.class::cast)
                .sorted(java.util.Comparator.comparingDouble(BranchOperation::timeSeconds))
                .forEach(o -> byEnd.computeIfAbsent(operatedEndKey(o.branchId(), o.side().getNum()), k -> new ArrayList<>()).add(o));
        for (List<BranchOperation> operations : byEnd.values()) {
            BranchOperation opening = operations.get(0);
            String busId = network.getBranch(opening.branchId()).getTerminal(opening.side()).getBusBreakerView().getBus().getId();
            String end = operatedEnd(opening.branchId(), opening.side().getNum());
            referenced.add(end);
            double margin = opening.clearing() == FaultClearing.AT_ORDER ? ANY_CURRENT_AMPERES : 0.0;
            for (String phase : PHASES) {
                String label = end + "_BRK" + phase;
                devices.add("_Sw0", label, List.of(node(busId, phase.charAt(0)), node(end, phase.charAt(0))), STEADY_STATE_START + ","
                        + number(NumericalAids.switchingInstant(opening.timeSeconds(), settings.timeStepSeconds())) + "," + number(margin) + ",0,0,,1,.1,.001,5,");
                if (operations.size() > 1) {
                    devices.add("_Sw0", label + "R", List.of(node(busId, phase.charAt(0)), node(end, phase.charAt(0))),
                            number(NumericalAids.switchingInstant(operations.get(1).timeSeconds(), settings.timeStepSeconds())) + "," + NEVER + ",0,0,0,,1,.1,.001,5,");
                }
            }
        }
    }

    /** Why {@code operation} cannot be written yet - empty if it can: a three-winding transformer's leg on a bus, opened only while
     * closed and closed only while open, from what the load flow has it. */
    private static List<String> unsupportedLegOperationReasons(Network network, LegOperation operation, List<? extends EmtEvent> events) {
        ThreeWindingsTransformer transformer = network.getThreeWindingsTransformer(operation.transformerId());
        if (transformer == null) {
            return List.of("three-winding transformer '" + operation.transformerId() + "' is operated, which the network has not");
        }
        com.powsybl.iidm.network.Terminal terminal = transformer.getLeg(operation.side()).getTerminal();
        if (terminal.getBusBreakerView().getConnectableBus() == null) {
            return List.of("three-winding transformer '" + operation.transformerId() + "' leg " + operation.side().getNum() + " is operated but on no bus");
        }
        boolean closed = terminal.getBusBreakerView().getBus() != null;
        for (LegOperation o : legOperations(events, operation.transformerId(), operation.side())) {
            if (o.opens() != closed) {
                return List.of("three-winding transformer '" + operation.transformerId() + "' leg " + operation.side().getNum() + " is "
                        + (o.opens() ? "opened" : "closed") + " at " + o.timeSeconds() + " s, " + (closed ? "closed" : "open") + " already");
            }
            closed = !closed;
        }
        return List.of();
    }

    /** {@code events}' operations of leg {@code side} of {@code transformerId}, in time order. */
    private static List<LegOperation> legOperations(List<? extends EmtEvent> events, String transformerId, com.powsybl.iidm.network.ThreeSides side) {
        return events.stream().filter(e -> e instanceof LegOperation o && o.transformerId().equals(transformerId) && o.side() == side)
                .map(LegOperation.class::cast).sorted(java.util.Comparator.comparingDouble(LegOperation::timeSeconds)).toList();
    }

    /**
     * Each three-winding transformer's leg the run operates ({@link LegOperation}), on a node of its own - its open end's ({@link
     * #openEnd}) if the load flow has it open, else {@link #operatedEnd}, earthed through 1 Gohm as a bus is and added to {@code
     * referenced} -: per phase, from its bus, the closed resistance every backend gives a breaker ({@link
     * NumericalAids#FAULT_ON_RESISTANCE_OHM}), then a switch per interval it is closed for, as {@link #switchBreakers}' - from the steady
     * state if the load flow has it closed; opening at its order at its current's first zero, or whatever its current ({@link
     * FaultClearing#AT_ORDER}).
     */
    private static void legBreakers(Devices devices, Network network, List<? extends EmtEvent> events, EmtpSimulationSettings settings,
                                    List<String> referenced) {
        java.util.Set<String> written = new java.util.HashSet<>();
        for (EmtEvent event : events) {
            if (!(event instanceof LegOperation first) || !written.add(operatedEndKey(first.transformerId(), first.side().getNum()))) {
                continue;
            }
            ThreeWindingsTransformer transformer = network.getThreeWindingsTransformer(first.transformerId());
            com.powsybl.iidm.network.Terminal terminal = transformer.getLeg(first.side()).getTerminal();
            boolean closedAtStart = terminal.getBusBreakerView().getBus() != null;
            String busId = terminal.getBusBreakerView().getConnectableBus().getId();
            String end;
            if (closedAtStart) {
                end = operatedEnd(transformer.getId(), first.side().getNum());
                referenced.add(end);
            } else {
                end = openEnd(transformer, first.side().getNum());
            }
            List<String[]> intervals = new ArrayList<>();
            String close = closedAtStart ? STEADY_STATE_START : null;
            for (LegOperation operation : legOperations(events, first.transformerId(), first.side())) {
                String instant = number(NumericalAids.switchingInstant(operation.timeSeconds(), settings.timeStepSeconds()));
                if (operation.opens()) {
                    intervals.add(new String[] {close, instant, number(operation.clearing() == FaultClearing.AT_ORDER ? ANY_CURRENT_AMPERES : 0.0)});
                    close = null;
                } else {
                    close = instant;
                }
            }
            if (close != null) {
                intervals.add(new String[] {close, NEVER, "0"});
            }
            for (String phase : PHASES) {
                String inner = end + "_S" + phase;
                devices.add("_RLC", end + "_R" + phase, List.of(node(busId, phase.charAt(0)), inner), rl(NumericalAids.FAULT_ON_RESISTANCE_OHM, 0.0));
                for (int k = 0; k < intervals.size(); k++) {
                    String[] interval = intervals.get(k);
                    devices.add("_Sw0", end + "_BRK" + phase + (k == 0 ? "" : String.valueOf(k + 1)), List.of(inner, node(end, phase.charAt(0))),
                            interval[0] + "," + interval[1] + "," + interval[2] + ",0,0,,1,.1,.001,5,");
                }
            }
        }
    }

    /** The electrical nodes of the network being written and its run ({@link ElectricalNodes}): which buses closed switches join. */
    private static final ThreadLocal<ElectricalNodes> NODES = new ThreadLocal<>();
    /** Each bus's node's - its group's representative's - id. */
    private static final ThreadLocal<Map<String, String>> REPRESENTATIVES = new ThreadLocal<>();

    /**
     * Each switch the run operates ({@link SwitchOperation}), its two buses two nodes: per phase, from its first bus, the closed
     * resistance every backend gives a breaker ({@link NumericalAids#FAULT_ON_RESISTANCE_OHM}), then a switch per interval it is
     * closed for - from the steady state if the load flow has it closed; opening at its order at its current's first zero, or whatever
     * its current ({@link FaultClearing#AT_ORDER}).
     */
    private static void switchBreakers(Devices devices, EmtpSimulationSettings settings) {
        ElectricalNodes nodes = NODES.get();
        for (Switch aSwitch : nodes.operatedSwitches()) {
            VoltageLevel.BusBreakerView view = aSwitch.getVoltageLevel().getBusBreakerView();
            String bus1 = view.getBus1(aSwitch.getId()).getId();
            String bus2 = view.getBus2(aSwitch.getId()).getId();
            List<String[]> intervals = new ArrayList<>();
            String close = aSwitch.isOpen() ? null : STEADY_STATE_START;
            for (SwitchOperation operation : nodes.operations(aSwitch)) {
                String instant = number(NumericalAids.switchingInstant(operation.timeSeconds(), settings.timeStepSeconds()));
                if (operation.opens()) {
                    intervals.add(new String[] {close, instant, number(operation.clearing() == FaultClearing.AT_ORDER ? ANY_CURRENT_AMPERES : 0.0)});
                    close = null;
                } else {
                    close = instant;
                }
            }
            if (close != null) {
                intervals.add(new String[] {close, NEVER, "0"});
            }
            String id = id(aSwitch);
            for (String phase : PHASES) {
                String inner = id + "_S" + phase;
                devices.add("_RLC", id + "_R" + phase, List.of(node(bus1, phase.charAt(0)), inner), rl(NumericalAids.FAULT_ON_RESISTANCE_OHM, 0.0));
                for (int k = 0; k < intervals.size(); k++) {
                    String[] interval = intervals.get(k);
                    devices.add("_Sw0", id + "_BRK" + phase + (k == 0 ? "" : String.valueOf(k + 1)), List.of(inner, node(bus2, phase.charAt(0))),
                            interval[0] + "," + interval[1] + "," + interval[2] + ",0,0,,1,.1,.001,5,");
                }
            }
        }
    }

    private static String openEnd(Identifiable<?> connectable, int side) {
        return sanitize(connectable.getId()) + "_O" + side;
    }

    /** The open ends of the branches and transformers in service: each its node, earthed through 1 Gohm as a bus is. */
    private static List<String> openEnds(Network network) {
        List<String> ends = new ArrayList<>();
        Stream.of(network.getLineStream(), network.getTwoWindingsTransformerStream(), network.getThreeWindingsTransformerStream())
                .flatMap(st -> st.map(c -> (com.powsybl.iidm.network.Connectable<?>) c))
                .filter(EmtpNetlistWriter::inService)
                .forEach(c -> {
                    List<? extends com.powsybl.iidm.network.Terminal> terminals = c.getTerminals();
                    for (int k = 0; k < terminals.size(); k++) {
                        if (terminals.get(k).getBusBreakerView().getBus() == null) {
                            ends.add(openEnd(c, k + 1));
                        }
                    }
                });
        return ends;
    }

    /** Whether {@code connectable} is connected at some end - disconnected at every one, it is out of service. */
    private static boolean inService(com.powsybl.iidm.network.Connectable<?> connectable) {
        return connectable.getTerminals().stream().anyMatch(t -> ((com.powsybl.iidm.network.Terminal) t).getBusBreakerView().getBus() != null);
    }

    /** Bus {@code busId}'s node of {@code phase}: {@code B1a}. */
    static String node(String busId, char phase) {
        Map<String, String> representatives = REPRESENTATIVES.get();
        return sanitize(representatives == null ? busId : representatives.getOrDefault(busId, busId)) + Character.toLowerCase(phase);
    }

    private static String id(Identifiable<?> identifiable) {
        return sanitize(identifiable.getId());
    }

    private static String sanitize(String id) {
        return id.replaceAll("[^A-Za-z0-9_]", "_");
    }

    static String name(Network network) {
        return sanitize(network.getId());
    }

    private static double omega(EmtpSimulationSettings settings) {
        return 2.0 * Math.PI * settings.nominalFrequencyHz();
    }

    /** {@code x} to its last digit, as EMTP reads a number. */
    static String number(double x) {
        return String.format(Locale.ROOT, "%.16G", x);
    }
}
