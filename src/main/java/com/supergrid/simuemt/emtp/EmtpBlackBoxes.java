/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.commons.PowsyblException;
import com.powsybl.iidm.network.Generator;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VoltageSourceConverter;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxArtifact;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxInitialValue;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxMeasurement;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModel;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModelStore;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxModels;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxPreInitialisation;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxQuantity;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxRate;
import com.powsybl.simuemt.extensions.blackbox.BlackBoxSignal;
import com.powsybl.simuemt.extensions.circuit.MachineInitialState;
import com.powsybl.simuemt.extensions.circuit.NumericalAids;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
import com.powsybl.simuemt.extensions.event.PowerReferenceStep;
import com.powsybl.simuemt.extensions.event.ReferenceStep;
import com.powsybl.simuemt.extensions.excitation.ExcitationSystemModel;
import com.powsybl.simuemt.extensions.excitation.SimplifiedAvrModel;
import com.powsybl.simuemt.extensions.hvdc.AveragedVscInitialState;
import com.powsybl.simuemt.extensions.hvdc.OvercurrentProtection;
import com.powsybl.simuemt.extensions.hvdc.VoltageSourceConverterModels;
import com.powsybl.simuemt.extensions.hvdc.VscProtectionModel;
import com.powsybl.simuemt.extensions.pss.Pss1AModel;
import com.powsybl.simuemt.extensions.pss.PssModel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.supergrid.simuemt.emtp.EmtpNetlistWriter.number;

/**
 * The black boxes EMTP runs: an IEEE/CIGRE B4.82 DLL - the very binary Kestrel and PSCAD load, built for win32 - through EMTPWorks'
 * own device for them, the {@code CIGRE_IEEE_DLL} toolbox's {@code _cm_dll}. EMTP's solver, {@code emtpopt.exe}, is 32-bit: it loads
 * the toolbox's x86 wrapper ({@code wrapper_1_1_0_0_x86.dll}, IEEE/CIGRE API 1.1), which it finds by itself in the toolbox folders
 * {@code Toolboxes\Toolbox.ini} lists, and the wrapper loads the model's DLL, copied beside the netlist. A win64 DLL cannot be loaded
 * there (the x64 wrapper is "not found" by the 32-bit solver).
 *
 * <p>The device, as EMTPWorks writes it (its scripts read 2026-11-22): its pins the DLL's outputs, then its inputs, one per scalar
 * port; {@code ParamsA} the numbers of outputs and inputs, then {@code 3,S0,}; then its {@code ModelData}: the wrapper, terminated by a
 * comma - EMTP reads that field on until one -, then one line per option, the project folder and the DLL's full path each as a count
 * of lines then the path cut in lines of 100 characters (EMTP reads the first 100 of a line), the inputs' accumulation flags, the
 * outputs' initial values, the parameters in the DLL's order - the study's, then the initial values the host computes, as the black
 * box lists them -, and each parameter's "variable" flag. The DLL's path must be absolute: a relative one is not loaded ("Cannot load
 * DLL at simple_avr.dll").
 *
 * <p>The DLL is called at its own sample time - the run's time step, which {@link BlackBoxModels#timeStepReasons} holds it to, as on
 * every backend - within the step's control solution, on the step's own inputs: the device "participates in control system solutions
 * without any time-step delay" (the toolbox's help). Its model initialisation is called, its outputs held on their initial values until
 * its first call.
 *
 * <p>What EMTP writes: a machine's excitation alone, with its stabilizer or with its turbine-governor ({@link #excitation}); its turbine-governor alone or its
 * stabilizer alone, on its rotor's speed ({@link #speedBlackBox}); a converter's inner and outer controls together
 * ({@link #converterControl}); a machine alone, a voltage behind its interface impedance ({@link #machine}), beside a typed simplified
 * AVR and IEEE PSS1A on its field voltage and speed, if any ({@link #typedRegulators}); a generator's whole inverter, as that machine, its
 * EMFs behind its coupling, their star point isolated ({@link #machine}).
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
final class EmtpBlackBoxes {

    /** The name upstream's support check phrases EMTP's reasons with. */
    static final String BACKEND = "EMTP";
    /** The platform of the DLLs EMTP's 32-bit solver loads. */
    static final String DLL_PLATFORM = "win32";
    /** The toolbox's wrapper for the IEEE/CIGRE API 1.1, x86. */
    static final String WRAPPER = "wrapper_1_1_0_0_x86.dll";

    /** The netlist being written, its DLLs copied beside it. */
    private static final ThreadLocal<Path> NETLIST = new ThreadLocal<>();
    /** The run's time step, while a netlist is written. */
    private static final ThreadLocal<Double> TIME_STEP = new ThreadLocal<>();

    private EmtpBlackBoxes() {
    }

    /** What EMTP cannot write of {@code network}'s black boxes: upstream's rules for a backend loading win32 DLLs, then what this backend
     * does not write yet. */
    static List<String> unsupportedReasons(Network network) {
        List<String> reasons = new ArrayList<>(BlackBoxModels.unsupportedReasons(network, BACKEND, DLL_PLATFORM).stream().map(String::strip).toList());
        // Restarted by its protection, a black box restarts its own state through its CONVERTER_BLOCKED input back to 0; one that does not
        // read it, never told it was blocked, upstream's backends refuse alike.
        network.getVoltageSourceConverterStream().filter(BlackBoxModels::coversConverterControl).filter(converter -> !readsBlocking(converter))
                .filter(converter -> converter.getExtension(VscProtectionModel.class) instanceof OvercurrentProtection protection
                        && protection.getAutomaticRestart().isPresent())
                .forEach(converter -> reasons.add("converter '" + converter.getId() + "' restarts automatically but its control is a black box"
                        + " that does not read its blocking, whose state is inside the binary"));
        return reasons;
    }

    /**
     * Why each black box of {@code network} cannot run at {@code timeStepSeconds}: a binary sampled faster than the run, or not every
     * whole number of its steps - upstream's {@code BlackBoxRate#reasons}; one sampled every whole number of them runs through upstream's
     * rate wrapper ({@link #hosted}). EMTP runs every black box from its DLL.
     */
    static List<String> timeStepReasons(Network network, double timeStepSeconds) {
        return BlackBoxRate.reasons(network, timeStepSeconds, model -> true).stream().map(String::strip).toList();
    }

    /** Whether {@code converter}'s black box reads whether the host has blocked it ({@link BlackBoxQuantity#CONVERTER_BLOCKED}): only then is
     * it deblocked, restarting its own state as that input falls back to 0. */
    static boolean readsBlocking(VoltageSourceConverter converter) {
        return BlackBoxModels.of(converter).getInputs().stream().anyMatch(input -> input.quantity() == BlackBoxQuantity.CONVERTER_BLOCKED);
    }

    /** Runs {@code writing} with the netlist {@code netlist} as the one its black boxes' DLLs are copied beside, the run stepping every
     * {@code timeStepSeconds}. */
    static <T> T writing(Path netlist, double timeStepSeconds, java.util.function.Supplier<T> writing) {
        NETLIST.set(netlist.toAbsolutePath());
        TIME_STEP.set(timeStepSeconds);
        try {
            return writing.get();
        } finally {
            NETLIST.remove();
            TIME_STEP.remove();
        }
    }

    /**
     * What EMTP loads for {@code equipment}'s black box {@code model}, its binary {@code binary} beside the netlist - the vendor's, or its
     * copy of the pre-initialisation wrapper: that binary, or, sampled every whole number of the run's steps but one, its copy of upstream's
     * rate wrapper ({@code 4ced245d}, {@code BlackBoxRate}), written with its companion file beside it - which declares the run's step,
     * calls the binary every that many steps and holds its outputs between.
     */
    private static Path hosted(com.powsybl.iidm.network.Connectable<?> equipment, BlackBoxModel<?> model, Path binary) {
        double timeStepSeconds = TIME_STEP.get();
        if (BlackBoxRate.ratio(model, timeStepSeconds) <= 1) {
            return binary;
        }
        Path directory = netlistDirectory();
        return directory.resolve(BlackBoxRate.write(equipment, model, DLL_PLATFORM, timeStepSeconds, directory));
    }

    /**
     * The black-box excitation system of {@code generator}, machine {@code name}: its DLL's instance, reading the terminal voltage {@code
     * vt}, the stabilizer's output {@code vs} ({@code null} without one: 0) and, for a black box covering the stabilizer too, the rotor's
     * speed per unit {@code speed}, on the ports bound to them, a constant on a port held at one, initialised on the load flow; its field
     * voltage on {@code efd}, also scoped ({@code control:<name>_EFD}); its stabilizer's output, if it gives it out, on {@code vs} for the
     * record only, scoped as a typed PSS1A's ({@code control:<name>_P1VS}). Covering the turbine-governor too, initialised on the load
     * flow's mechanical power {@code Pm0} as well, it drives the mass's power {@code massPower} with its own, scoped as a typed governor's
     * ({@code control:<name>_PM}), as {@link #speedBlackBox} does. The run's steps on its voltage and power references, {@code voltageStep}
     * and {@code powerStep} ({@code null}: none), on its inputs bound to those references' deviations, 0 without one (upstream's {@code
     * 71a4d92a}): the references themselves are inside it.
     */
    static List<EmtpSynchronousMachines.Device> excitation(Generator generator, String name, MachineInitialState initial, String vt, String vs,
                                                           String speed, String efd, String massPower, ReferenceStep voltageStep, ReferenceStep powerStep,
                                                           double timeStepSeconds) {
        BlackBoxModel<Generator> model = BlackBoxModels.of(generator);
        boolean withPss = model.covers(com.powsybl.simuemt.extensions.blackbox.BlackBoxSlot.PSS);
        List<EmtpSynchronousMachines.Device> devices = new ArrayList<>();
        List<String> inputs = new ArrayList<>();
        for (BlackBoxSignal input : model.getInputs()) {
            String constant = name + "_BBX_" + input.port();
            if (input.isConstant() || input.quantity() == BlackBoxQuantity.PSS_OUTPUT_PU && vs == null) {
                devices.add(constant(constant, input.isConstant() ? input.constant() : 0.0));
                inputs.add(constant);
                continue;
            }
            if (input.quantity() == BlackBoxQuantity.VOLTAGE_REFERENCE_DEVIATION_PU || input.quantity() == BlackBoxQuantity.ACTIVE_POWER_REFERENCE_DEVIATION_PU) {
                devices.add(deviation(constant, input.quantity() == BlackBoxQuantity.VOLTAGE_REFERENCE_DEVIATION_PU ? voltageStep : powerStep, vt,
                        timeStepSeconds));
                inputs.add(constant);
                continue;
            }
            inputs.add(switch (input.quantity()) {
                case TERMINAL_VOLTAGE_MAGNITUDE_PU -> vt;
                case PSS_OUTPUT_PU -> vs;
                case ROTOR_SPEED_PU -> speed;
                default -> throw new PowsyblException("SimuEmt Plus: generator '" + generator.getId() + "': input '" + input.port() + "' reads "
                        + input.quantity() + ", which EMTP does not feed a black-box excitation");
            });
        }
        List<Double> initialValues = new ArrayList<>();
        for (BlackBoxInitialValue initialValue : model.getInitialValues()) {
            initialValues.add(switch (initialValue.quantity()) {
                case TERMINAL_VOLTAGE_MAGNITUDE_PU -> initial.terminalVoltage();
                case FIELD_VOLTAGE_PU -> initial.efd();
                case MECHANICAL_POWER_PU -> initial.mechanicalPower();
                default -> throw new PowsyblException("SimuEmt Plus: generator '" + generator.getId() + "': no initial value of "
                        + initialValue.quantity() + " for a black-box excitation");
            });
        }
        List<String> outputs = new ArrayList<>();
        List<Double> initialOutputs = new ArrayList<>();
        for (BlackBoxSignal output : model.getOutputs()) {
            switch (output.quantity()) {
                case FIELD_VOLTAGE_PU -> {
                    outputs.add(efd);
                    initialOutputs.add(initial.efd());
                }
                case PSS_OUTPUT_PU -> {
                    outputs.add(withPss ? name + "_VS" : name + "_BBX_" + output.port());
                    initialOutputs.add(0.0);
                }
                case MECHANICAL_POWER_PU -> {
                    outputs.add(name + "_BBPM");
                    initialOutputs.add(initial.mechanicalPower());
                }
                default -> throw new PowsyblException("SimuEmt Plus: generator '" + generator.getId() + "': output '" + output.port() + "' gives "
                        + output.quantity() + ", which EMTP does not take from a black-box excitation");
            }
        }
        devices.add(instance(name + "_BBX", generator, model, outputs, initialOutputs, inputs, initialValues));
        devices.add(EmtpVoltageSourceConverters.scoped(EmtpSynchronousMachines.function(name + "_EFD", name + "_EFD", List.of(efd), initial.efd(), "u[1]")));
        if (withPss && outputs.contains(name + "_VS")) {
            devices.add(EmtpVoltageSourceConverters.scoped(EmtpSynchronousMachines.function(name + "_P1VS", name + "_P1VS", List.of(name + "_VS"), 0.0, "u[1]")));
        }
        if (outputs.contains(name + "_BBPM")) {
            devices.add(EmtpVoltageSourceConverters.scoped(EmtpSynchronousMachines.function(name + "_PM", massPower, List.of(name + "_BBPM"),
                    initial.mechanicalPower(), "u[1]")));
        }
        return devices;
    }

    /**
     * The black box of {@code generator}, machine {@code name}, that reads its rotor's speed alone - its turbine-governor or its
     * stabilizer -: its DLL's instance on the speed per unit {@code speed}, a constant on a port held at one. A governor's power, from the
     * load flow's {@code Pm0}, drives the machine's mass's power {@code massPower}, scoped as a typed governor's ({@code control:<name>_PM});
     * a stabilizer's output, from rest at 0, goes on {@code vs}, the typed regulator's stabilizing input, scoped as a typed PSS1A's
     * ({@code control:<name>_P1VS}). The run's step on the power reference, {@code powerStep} ({@code null}: none), on its input bound to
     * that reference's deviation, 0 without one (upstream's {@code 71a4d92a}).
     */
    static List<EmtpSynchronousMachines.Device> speedBlackBox(Generator generator, String name, MachineInitialState initial, String speed, String massPower,
                                                              String vs, ReferenceStep powerStep, double timeStepSeconds) {
        BlackBoxModel<Generator> model = BlackBoxModels.of(generator);
        boolean governor = BlackBoxModels.coversGovernor(generator);
        List<EmtpSynchronousMachines.Device> devices = new ArrayList<>();
        List<String> inputs = new ArrayList<>();
        for (BlackBoxSignal input : model.getInputs()) {
            if (input.isConstant()) {
                String constant = name + "_BBX_" + input.port();
                devices.add(constant(constant, input.constant()));
                inputs.add(constant);
            } else if (input.quantity() == BlackBoxQuantity.ROTOR_SPEED_PU) {
                inputs.add(speed);
            } else if (input.quantity() == BlackBoxQuantity.ACTIVE_POWER_REFERENCE_DEVIATION_PU) {
                String deviation = name + "_BBX_" + input.port();
                devices.add(deviation(deviation, powerStep, speed, timeStepSeconds));
                inputs.add(deviation);
            } else {
                throw new PowsyblException("SimuEmt Plus: generator '" + generator.getId() + "': input '" + input.port() + "' reads " + input.quantity()
                        + ", which EMTP does not feed a black box reading the speed");
            }
        }
        double pm0 = initial.mechanicalPower();
        List<Double> initialValues = new ArrayList<>();
        for (BlackBoxInitialValue initialValue : model.getInitialValues()) {
            if (initialValue.quantity() != BlackBoxQuantity.MECHANICAL_POWER_PU) {
                throw new PowsyblException("SimuEmt Plus: generator '" + generator.getId() + "': no initial value of " + initialValue.quantity()
                        + " for a black box reading the speed");
            }
            initialValues.add(pm0);
        }
        if (governor) {
            String power = name + "_BBPM";
            devices.add(instance(name + "_BBX", generator, model, List.of(power), List.of(pm0), inputs, initialValues));
            devices.add(EmtpVoltageSourceConverters.scoped(EmtpSynchronousMachines.function(name + "_PM", massPower, List.of(power), pm0, "u[1]")));
        } else {
            devices.add(instance(name + "_BBX", generator, model, List.of(vs), List.of(0.0), inputs, initialValues));
            devices.add(EmtpVoltageSourceConverters.scoped(EmtpSynchronousMachines.function(name + "_P1VS", name + "_P1VS", List.of(vs), 0.0, "u[1]")));
        }
        return devices;
    }

    /** {@code signal}, a reference's deviation: {@code step}'s, on the time step from its instant, or 0 without one ({@code any} an input the
     * function reads nothing of). */
    private static EmtpSynchronousMachines.Device deviation(String signal, ReferenceStep step, String any, double timeStepSeconds) {
        if (step == null) {
            return constant(signal, 0.0);
        }
        return EmtpSynchronousMachines.function(signal, signal, List.of(any), 0.0, number(step.deltaPu()) + "*" + EmtpVoltageSourceConverters.step("t-("
                + number(NumericalAids.switchingInstant(step.timeSeconds(), timeStepSeconds)) + ")") + "+0*u[1]");
    }

    /** Whether {@code generator}'s black box reads {@code quantity}, a reference's deviation: only then is that reference stepped. */
    static boolean readsDeviation(Generator generator, BlackBoxQuantity quantity) {
        return BlackBoxModels.of(generator) != null && BlackBoxModels.of(generator).getInputs().stream().anyMatch(input -> input.quantity() == quantity);
    }

    private static EmtpSynchronousMachines.Device constant(String signal, double value) {
        return new EmtpSynchronousMachines.Device("_c_cst", List.of("_c_cst;" + signal + ";1;1;" + signal + ",", number(value) + ",S1,"));
    }

    /**
     * Black box {@code model}'s {@code _cm_dll} device {@code device}: its outputs on {@code outputs}, starting at {@code initialOutputs},
     * its inputs read from {@code inputs}, its parameters the study's then {@code initialValues}; its DLL copied beside the netlist.
     */
    static EmtpSynchronousMachines.Device instance(String device, Generator generator, BlackBoxModel<?> model, List<String> outputs,
                                                   List<Double> initialOutputs, List<String> inputs, List<Double> initialValues) {
        BlackBoxArtifact artifact = BlackBoxModels.artifactFor(model, BACKEND, DLL_PLATFORM).orElseThrow();
        return instance(device, model, hosted(generator, model, BlackBoxModelStore.copyInto(artifact, netlistDirectory())), outputs, initialOutputs,
                inputs, initialValues);
    }

    /** The folder of the netlist being written, created. */
    private static Path netlistDirectory() {
        Path netlist = NETLIST.get();
        if (netlist == null) {
            throw new IllegalStateException("SimuEmt Plus: a black box written outside a netlist");
        }
        try {
            return Files.createDirectories(netlist.getParent());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("SimuEmt Plus: could not create " + netlist.getParent(), e);
        }
    }

    /**
     * The DLL {@code converter}'s black box {@code model} runs from, beside the netlist: its vendor's binary - or, pre-initialised
     * (upstream's {@code 50fd39b8}), the converter's copy of upstream's pre-initialisation wrapper, written with its companion file
     * beside the vendor's binary, on the load flow as this backend starts it: phase a's angle at t = 0 {@code angle0}, given a step back,
     * as the DLL reads the bus - on the bus's own angle the whole grid-forming converter's (upstream's {@code a0050968}) power started
     * 3.4e-3 off the one initialised on the load flow (2026-12-17), as ATP's, turned the other way, 2.4e-2. The wrapper
     * runs the binary through its own start-up on a circuit of its own before the run's first step, then on the run's time that many
     * periods ahead.
     */
    private static Path converterDll(VoltageSourceConverter converter, BlackBoxModel<VoltageSourceConverter> model, AveragedVscInitialState initial,
                                     double angle0, double omega) {
        Path directory = netlistDirectory();
        BlackBoxArtifact vendor = BlackBoxModels.win32Dll(model).orElseThrow();
        Path dll = BlackBoxModelStore.copyInto(vendor, directory);
        if (!model.isPreInitialised()) {
            return hosted(converter, model, dll);
        }
        return hosted(converter, model, directory.resolve(BlackBoxPreInitialisation.write(converter, model, vendor, initial, angle0, omega / (2.0 * Math.PI),
                directory)));
    }

    /**
     * The DLL {@code generator}'s machine black box {@code model} runs from, beside the netlist: its vendor's binary - or, pre-initialised
     * (upstream's {@code d6df9893}), the machine's copy of upstream's pre-initialisation wrapper, written with its companion file beside
     * the vendor's binary, on the load flow, phase a's angle its bus's plus {@code offsetDegrees} - the machine's offset a step back, as
     * the DLL reads the bus: on its own offset, the buses settled 0.38 degree off the load flow (20 us, 0.36 a step) -: the wrapper finds
     * the field voltage that holds it there before the run's first step, and gives it as the binary's INITIAL_FIELD_VOLTAGE_PU.
     */
    private static Path machineDll(Generator generator, BlackBoxModel<Generator> model, double offsetDegrees, double frequencyHz) {
        Path directory = netlistDirectory();
        BlackBoxArtifact vendor = BlackBoxModels.win32Dll(model).orElseThrow();
        Path dll = BlackBoxModelStore.copyInto(vendor, directory);
        if (!model.isPreInitialised()) {
            return hosted(generator, model, dll);
        }
        return hosted(generator, model, directory.resolve(BlackBoxPreInitialisation.write(generator, model, vendor, offsetDegrees, frequencyHz, directory)));
    }

    /** The same, its DLL {@code dll}, already beside the netlist. */
    private static EmtpSynchronousMachines.Device instance(String device, BlackBoxModel<?> model, Path dll, List<String> outputs,
                                                           List<Double> initialOutputs, List<String> inputs, List<Double> initialValues) {
        Path netlist = NETLIST.get();
        String file = netlist.getFileName().toString();
        Path project = netlist.resolveSibling(file.substring(0, file.length() - ".net".length()) + "_pj");

        List<String> pins = new ArrayList<>(outputs);
        pins.addAll(inputs);
        List<String> lines = new ArrayList<>(header("_cm_dll;" + device + ";" + pins.size() + ";" + pins.size() + ";", pins));
        lines.add(outputs.size() + "," + inputs.size() + ",3,S0,");
        lines.add(WRAPPER + ",");
        // The DLL not copied for this instance; the project folder, then the DLL, each a count of lines and the lines.
        lines.add("0");
        lines.addAll(path(readablePath(project.toAbsolutePath() + "\\")));
        lines.addAll(path(readablePath(dll.toAbsolutePath().toString())));
        // The model's initialisation called; no interpolation; warnings allowed; the parameters' limits and fixed values enforced;
        // its initialisation not called from a snapshot; several calls a step allowed; released at once; not computed at t = 0; EMTP's
        // step taken if the DLL has none.
        lines.addAll(List.of("1", "0", "1", "1", "1", "1", "1", "0", "0", "1"));
        // No snapshot, at 1 s, no file; no autoinitialisation, no phase adjustment, at 1 s, no file.
        lines.addAll(List.of("0", "1.0", "1", ".", "0", "0", "1", "1", "."));
        // No input accumulated; the initial outputs given here, not through pins.
        lines.addAll(Collections.nCopies(inputs.size(), "0"));
        lines.add("0");
        initialOutputs.forEach(value -> lines.add(number(value)));
        List<Double> parameters = new ArrayList<>(model.getParameters().values());
        parameters.addAll(initialValues);
        parameters.forEach(value -> lines.add(number(value)));
        // No parameter varied through a pin.
        lines.addAll(Collections.nCopies(parameters.size(), "0"));
        return new EmtpSynchronousMachines.Device("_cm_dll", lines);
    }

    /** A device's first line, {@code start} then its pins, each ended by its comma - on as many lines as {@link EmtpNetlistWriter#MAX_LINE}
     * takes, broken after a pin's comma, as EMTPWorks continues one. */
    static List<String> header(String start, List<String> pins) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder(start);
        for (String pin : pins) {
            if (line.length() + pin.length() + 1 > EmtpNetlistWriter.MAX_LINE) {
                lines.add(line.toString());
                line = new StringBuilder();
            }
            line.append(pin).append(',');
        }
        lines.add(line.toString());
        return lines;
    }

    /**
     * The black-box controls of {@code converter}, {@code id} in the netlist: its DLL's instance fed the bus's phase voltages {@code v} and
     * the converter's phase currents - its EMFs' {@code i}, counted out of it, negated - per unit of its peak phase bases, and its DC
     * voltage per unit of its DC terminal's nominal one; initialised on the load flow, phase a's voltage angle at t = 0 {@code angle0} as
     * this backend's waveforms have it. As Kestrel builds it: its EMFs {@code m Vdc / 2}, per unit, parked in a frame turning at the
     * nominal frequency from that angle - {@code <id>_TH}, {@code <id>_ED}, {@code <id>_EQ} -, which the typed control's power stage then
     * turns back into the EMFs, a step ahead, and the DC current ({@code EmtpVoltageSourceConverters#emfsAndDcCurrent}); the currents
     * parked in that frame for it ({@code <id>_ID}, {@code <id>_IQ}). Recorded as the other backends record a black-box control: P, Q,
     * |V| and Vdc, unfiltered ({@code control:<id>_P}, {@code _Q}, {@code _VAC}, {@code _VDC}).
     *
     * <p>A black box covering the converter's electrical part too ({@code VoltageSourceConverterModels#coversElectricalPart}, upstream's
     * {@code fabd4f11}) returns its EMFs themselves, per unit of the peak phase voltage, in place of {@code m Vdc / 2}, and the current it
     * injects into its DC terminal 1 ({@link #dcCurrentOutput}), in place of the EMFs' power over the DC voltage; the power stage around
     * them - reactor, capacitor, initial state - is the averaged converter its interface describes, as upstream's ATP and PSCAD build it.
     *
     * <p>A blockable converter - blocked by an order or by its protection, upstream's {@code 0ebcdf0b} - is cut from its EMFs and left to
     * its diodes as a typed one ({@code EmtpVoltageSourceConverters#blocking}), the black box told it through its {@code CONVERTER_BLOCKED}
     * input, the valves' gate {@code <id>_GATE}, to hold its integrators itself, its currents then read on the converter's meter, from the
     * bus into it, as a typed control reads them. Deblocked again - by an order or an automatic restart, upstream's {@code 3837a194} - only
     * through that input back to 0, the black box restarting its own state; one that does not read it is refused a deblocking - but a
     * binary released later ({@code BlackBoxModels#releasedLater}), held blocked from the run's first step until its release and deblocked
     * then without reading it, its own start-up holding its current at zero. Its power reference ({@code ACTIVE_POWER_REFERENCE_PU},
     * upstream's {@code 1f71cc38}) the load flow's plus the run's step on it, {@code powerStep} ({@code null}: none), its reactive power
     * reference ({@code REACTIVE_POWER_REFERENCE_PU}, upstream's {@code 50fd39b8}) the load flow's, and its limits and droop the network's
     * ({@code BlackBoxModels#converterLimit}).
     *
     * <p>A vendor's binary wired to its own interface (upstream's {@code 3cf26e2d}): each input in its unit - kV and kA, instantaneous - and
     * its direction, reversed where it takes the generator convention; each output nothing reads on a pin of its own, {@code <id>_BU<n>};
     * its modulation indices against its own fixed DC voltage ({@code BlackBoxModel#getModulationDcVoltage}), if it has one; a whole
     * converter's EMFs in kV and its DC current in kA, either reversed (upstream's {@code 7b43ab1a}), brought back per unit in this
     * project's direction by {@code BlackBoxModels#converterOutputPerUnit} on a function of their own ({@link #perUnitOutput}). Pre-initialised,
     * it runs through the converter's copy of the pre-initialisation wrapper ({@link #converterDll}).
     *
     * <p>Its modulation indices are those of the step before: parked a step back ({@code <id>_THB}), they are turned a step on in
     * alpha-beta - as upstream's ATP, PSCAD and Xyce turn a DLL's three-phase outputs -, on top of the step every EMF of this backend is put
     * ahead. Measured 2026-11-22 on {@code vsc-monopole-infinite-buses-2-blackbox}: parked in the frame itself, VSC1's EMF turned back
     * 0.0087 rad at the first call and its Q started 0.014 pu under the load flow's, 4.7e-3 off the white control at 0.2 s, still
     * settling - as upstream measured ATP's before it turned them; a step back, 1e-6.
     *
     * <p>Its frame's initial angle ({@code TERMINAL_VOLTAGE_ANGLE_RAD}) is given a step back, {@code angle0 - w Dt}: the DLL's frame turns
     * from it at its first call, whose outputs the source takes a step later. A grid-following control's PLL pulls its frame back onto the
     * bus whatever it starts on (VSC1 of {@code vsc-monopole-infinite-buses-2-blackbox}: 2.4e-8, 2.7e-8 and 2.4e-8 in P with the angle a
     * step back, on it or a step on); a grid-forming control's frame is its EMF's, and a step off stays. Measured 2026-11-29 on {@code
     * gfm_vsc.dll}'s VSC2 of {@code vsc-monopole-infinite-buses-3-blackbox} at 0.2 s, against its white control: 3.5e-2 pu off in P with the
     * angle a step on, 1.7e-2 on it, 2.8e-6 a step back - the bus voltages 3.3e-4, 1.6e-4, 2.3e-8.
     */
    static void converterControl(List<EmtpSynchronousMachines.Device> devices, VoltageSourceConverter converter, String id, AveragedVscInitialState initial,
                                 String[] v, String[] i, double angle0, double omega, double timeStepSeconds, ConverterPowerStep powerStep) {
        BlackBoxModel<VoltageSourceConverter> model = BlackBoxModels.of(converter);
        double vbpk = initial.peakPhaseVoltageBase();
        double ibpk = initial.peakPhaseCurrentBase();
        double dcBaseVolts = initial.dcNominalVoltage() * 1.0e3;
        double vdc0 = initial.dcVoltage() / initial.dcNominalVoltage();
        String dc = id + "Vdc";
        devices.add(EmtpSynchronousMachines.function(dc, dc, List.of(id + "_VDP", id + "_VDR"), vdc0, "(u[1]-u[2])/" + number(dcBaseVolts)));
        // The load flow's phase EMFs, the bus's phasor and the reactor's drop: what the control starts on.
        double emfMagnitude = Math.hypot(initial.directEmf(), initial.quadratureEmf());
        double emfAngle = angle0 + Math.atan2(initial.quadratureEmf(), initial.directEmf());
        List<String> inputs = new ArrayList<>();
        boolean blockable = devices.stream().anyMatch(d -> d.lines().get(0).startsWith("_c_fu;" + id + "_GATE;"));
        // Blockable, its currents read on its meter, from the bus into it - its sources', counted out of it, cut once it is blocked -, as
        // a typed control's.
        String[] read = blockable ? new String[] {id + "_IMa", id + "_IMb", id + "_IMc"} : i;
        double currentBase = blockable ? ibpk : -ibpk;
        for (BlackBoxSignal input : model.getInputs()) {
            String pin = id + input.port();
            if (input.isConstant() || input.quantity() == BlackBoxQuantity.REACTIVE_POWER_REFERENCE_PU
                    || input.quantity() == BlackBoxQuantity.ACTIVE_POWER_REFERENCE_PU && powerStep == null) {
                // Its power references the load flow's, in the binary's direction.
                double constant = input.isConstant() ? input.constant() : input.sign()
                        * (input.quantity() == BlackBoxQuantity.ACTIVE_POWER_REFERENCE_PU ? initial.activePower() : initial.reactivePower());
                devices.add(new EmtpSynchronousMachines.Device("_c_cst", List.of("_c_cst;" + pin + ";1;1;" + pin + ",", number(constant) + ",S1,")));
                inputs.add(pin);
                continue;
            }
            if (input.quantity() == BlackBoxQuantity.VOLTAGE_REFERENCE_PU) {
                // The load flow's terminal voltage, as upstream's backends feed it (a0050968): the pre-initialisation wrapper, the only
                // one let read it, overwrites it with the reference it found.
                devices.add(constant(pin, initial.terminalVoltage()));
                inputs.add(pin);
                continue;
            }
            if (input.quantity() == BlackBoxQuantity.ACTIVE_POWER_REFERENCE_PU) {
                // The load flow's plus the run's step on it, as a typed control's setpoint.
                devices.add(EmtpSynchronousMachines.function(pin, pin, List.of(id + "_ZERO"), input.sign() * initial.activePower(), "(" + number(input.sign())
                        + ")*(" + number(initial.activePower()) + EmtpVoltageSourceConverters.powerStepTerm(powerStep, timeStepSeconds) + ")+0*u[1]"));
                inputs.add(pin);
                continue;
            }
            if (input.quantity() == BlackBoxQuantity.CONVERTER_BLOCKED) {
                // 1 once blocked - the valves' gate, 1 - <id>_RUN, of a blockable converter (EmtpVoltageSourceConverters#blocking) -, else 0.
                if (blockable) {
                    inputs.add(id + "_GATE");
                } else {
                    devices.add(new EmtpSynchronousMachines.Device("_c_cst", List.of("_c_cst;" + pin + ";1;1;" + pin + ",", "0,S1,")));
                    inputs.add(pin);
                }
                continue;
            }
            int phase = switch (input.quantity()) {
                case TERMINAL_VOLTAGE_A_PU, CONVERTER_CURRENT_A_PU -> 0;
                case TERMINAL_VOLTAGE_B_PU, CONVERTER_CURRENT_B_PU -> 1;
                case TERMINAL_VOLTAGE_C_PU, CONVERTER_CURRENT_C_PU -> 2;
                case DC_VOLTAGE_PU -> -1;
                default -> throw new PowsyblException("SimuEmt Plus: converter '" + converter.getId() + "': input '" + input.port() + "' reads "
                        + input.quantity() + ", which EMTP does not feed a black-box control");
            };
            double offset = -2.0 * Math.PI / 3.0 * (phase == 2 ? -1 : phase);
            // A vendor's binary in its own unit - kV, kA: the host's volts and amperes over 1000 - and direction (upstream's 3cf26e2d).
            switch (input.quantity()) {
                case TERMINAL_VOLTAGE_A_PU, TERMINAL_VOLTAGE_B_PU, TERMINAL_VOLTAGE_C_PU -> {
                    double divisor = input.unit().divisor(vbpk, 1.0e3);
                    devices.add(EmtpSynchronousMachines.function(pin, pin, List.of(v[phase]), initial.terminalVoltage() * vbpk / divisor
                            * Math.cos(angle0 + offset), "u[1]/" + number(divisor)));
                }
                case CONVERTER_CURRENT_A_PU, CONVERTER_CURRENT_B_PU, CONVERTER_CURRENT_C_PU -> {
                    double divisor = input.unit().divisor(ibpk, 1.0e3);
                    devices.add(EmtpSynchronousMachines.function(pin, pin, List.of(read[phase]), input.sign() * ibpk / divisor
                            * Math.hypot(initial.directCurrent(), initial.quadratureCurrent())
                            * Math.cos(angle0 + Math.atan2(initial.quadratureCurrent(), initial.directCurrent()) + offset),
                            "u[1]*(" + number(input.sign() * Math.signum(currentBase) / divisor) + ")"));
                }
                default -> {
                    if (input.unit() == com.powsybl.simuemt.extensions.blackbox.BlackBoxUnit.PU) {
                        pin = dc;
                    } else {
                        // On a pin of its own: a port named Vdc - gfm_converter_published's - would take the per-unit one's, <id>Vdc.
                        pin = id + "_BI" + input.port();
                        double divisor = input.unit().divisor(dcBaseVolts, 1.0e3);
                        devices.add(EmtpSynchronousMachines.function(pin, pin, List.of(id + "_VDP", id + "_VDR"), vdc0 * dcBaseVolts / divisor,
                                "(u[1]-u[2])/" + number(divisor)));
                    }
                }
            }
            inputs.add(pin);
        }
        List<Double> initialValues = new ArrayList<>();
        for (BlackBoxInitialValue initialValue : model.getInitialValues()) {
            initialValues.add(switch (initialValue.quantity()) {
                case ACTIVE_POWER_PU -> initial.activePower();
                case REACTIVE_POWER_PU -> initial.reactivePower();
                case TERMINAL_VOLTAGE_MAGNITUDE_PU -> initial.terminalVoltage();
                case TERMINAL_VOLTAGE_ANGLE_RAD -> angle0 - omega * timeStepSeconds;
                case DC_VOLTAGE_PU -> vdc0;
                case AC_VOLTAGE_BASE_PEAK_KV -> vbpk / 1.0e3;
                case DC_VOLTAGE_BASE_KV -> initial.dcNominalVoltage();
                case ACTIVE_POWER_CONTROL -> initial.activePowerControl() ? 1.0 : 0.0;
                case AC_VOLTAGE_CONTROL -> initial.acVoltageControl() ? 1.0 : 0.0;
                default -> BlackBoxModels.converterLimit(initialValue.quantity(), converter, initial).orElseThrow(() -> new PowsyblException(
                        "SimuEmt Plus: converter '" + converter.getId() + "': no initial value of " + initialValue.quantity() + " for a black-box control"));
            });
        }
        // Its modulation indices - or, a black box covering the converter's electrical part, its EMFs per unit and its DC current.
        boolean whole = VoltageSourceConverterModels.coversElectricalPart(converter);
        // Taken against a fixed DC voltage, the binary's nominal one, in volts - or against the measured one.
        double fixedDcVolts = model.getModulationDcVoltage() > 0.0 ? model.getModulationDcVoltage() * 1.0e3 : Double.NaN;
        String[] modulation = new String[3];
        List<String> outputs = new ArrayList<>();
        List<Double> initialOutputs = new ArrayList<>();
        List<EmtpSynchronousMachines.Device> perUnit = new ArrayList<>();
        int unread = 0;
        for (BlackBoxSignal output : model.getOutputs()) {
            if (output.isUnread()) {
                // A signal nothing reads - a vendor's monitoring -, on a pin of its own.
                outputs.add(id + "_BU" + unread++);
                initialOutputs.add(0.0);
                continue;
            }
            // Given in kV or kA, or reversed (upstream's 7b43ab1a): the DLL's own value on a pin of its own, <id>_BX<port>, brought back per
            // unit, in this project's direction, on the pin the rest reads.
            double factor = BlackBoxModels.converterOutputPerUnit(output, initial);
            if (output.quantity() == BlackBoxQuantity.DC_CURRENT_PU) {
                // The load flow's DC current into terminal 1, on the rating over the DC voltage base.
                double dcCurrent = initial.dcCurrent() * initial.dcNominalVoltage() / initial.baseApparentPower();
                outputs.add(perUnitOutput(perUnit, id, output, factor, dcCurrentOutput(id), dcCurrent));
                initialOutputs.add(dcCurrent / factor);
                continue;
            }
            int phase = switch (output.quantity()) {
                case MODULATION_INDEX_A, CONVERTER_EMF_A_PU -> 0;
                case MODULATION_INDEX_B, CONVERTER_EMF_B_PU -> 1;
                case MODULATION_INDEX_C, CONVERTER_EMF_C_PU -> 2;
                default -> throw new PowsyblException("SimuEmt Plus: converter '" + converter.getId() + "': output '" + output.port() + "' gives "
                        + output.quantity() + ", which EMTP does not take from a black-box control");
            };
            modulation[phase] = id + "M" + "abc".charAt(phase);
            double emf = emfMagnitude * Math.cos(emfAngle - 2.0 * Math.PI / 3.0 * (phase == 2 ? -1 : phase));
            // e per unit itself, or m = e / (Vdc / 2), at the load flow.
            double initialOutput = whole ? emf : 2.0 * emf * vbpk / (Double.isNaN(fixedDcVolts) ? vdc0 * dcBaseVolts : fixedDcVolts);
            outputs.add(perUnitOutput(perUnit, id, output, factor, modulation[phase], initialOutput));
            initialOutputs.add(initialOutput / factor);
        }
        devices.add(instance(id + "_BBX", model, converterDll(converter, model, initial, angle0 - omega * timeStepSeconds, omega), outputs, initialOutputs, inputs, initialValues));
        devices.addAll(perUnit);

        // The frame, at the nominal frequency from the bus's angle at t = 0; the EMFs m max(Vdc, floor) / 2 per unit - the DC voltage floored
        // as the black box divided by it (BlackBoxModels#MODULATION_DC_VOLTAGE_FLOOR_PU) -, and every quantity, parked in it.
        String theta = id + "_TH";
        devices.add(EmtpSynchronousMachines.function(theta, theta, List.of(id + "_ZERO"), angle0, number(angle0) + "+" + number(omega) + "*t+0*u[1]"));
        String before = id + "_THB";
        devices.add(EmtpSynchronousMachines.function(before, before, List.of(id + "_ZERO"), angle0, number(angle0) + "+" + number(omega) + "*(t-"
                + number(timeStepSeconds) + ")+0*u[1]"));
        String[] emf = new String[3];
        String floor = number(BlackBoxModels.MODULATION_DC_VOLTAGE_FLOOR_PU);
        for (int k = 0; k < 3; k++) {
            emf[k] = id + "E" + "abc".charAt(k);
            devices.add(EmtpSynchronousMachines.function(emf[k], emf[k], List.of(modulation[k], dc), emfMagnitude * Math.cos(emfAngle - 2.0 * Math.PI / 3.0 * (k == 2 ? -1 : k)),
                    whole ? "u[1]+0*u[2]" : !Double.isNaN(fixedDcVolts) ? "u[1]*" + number(0.5 * fixedDcVolts / vbpk) + "+0*u[2]"
                    : "u[1]*0.5*((u[2]+" + floor + ")+ABS(u[2]-" + floor + "))*" + number(0.5 * dcBaseVolts / vbpk)));
        }
        devices.add(EmtpVoltageSourceConverters.park(id + "_ED", id + "_ED", emf, before, "COS", 1.0, initial.directEmf(), false));
        devices.add(EmtpVoltageSourceConverters.park(id + "_EQ", id + "_EQ", emf, before, "SIN", 1.0, initial.quadratureEmf(), true));
        devices.add(EmtpVoltageSourceConverters.park(id + "_ID", id + "_ID", read, theta, "COS", currentBase, initial.directCurrent(), false));
        devices.add(EmtpVoltageSourceConverters.park(id + "_IQ", id + "_IQ", read, theta, "SIN", currentBase, initial.quadratureCurrent(), true));
        devices.add(EmtpVoltageSourceConverters.park(id + "_VD", id + "_VD", v, theta, "COS", vbpk, initial.terminalVoltage(), false));
        devices.add(EmtpVoltageSourceConverters.park(id + "_VQ", id + "_VQ", v, theta, "SIN", vbpk, 0.0, true));
        List<String> dq = List.of(id + "_VD", id + "_VQ", id + "_ID", id + "_IQ");
        EmtpVoltageSourceConverters.measurement(devices, id + "_P", dq, "u[1]*u[3]+u[2]*u[4]", 0.0, initial.activePower());
        EmtpVoltageSourceConverters.measurement(devices, id + "_Q", dq, "u[2]*u[3]-u[1]*u[4]", 0.0, initial.reactivePower());
        EmtpVoltageSourceConverters.measurement(devices, id + "_VAC", dq.subList(0, 2), "SQRT(u[1]*u[1]+u[2]*u[2])", 0.0, initial.terminalVoltage());
        EmtpVoltageSourceConverters.measurement(devices, id + "_VDC", List.of(dc), "u[1]", 0.0, vdc0);
    }

    /**
     * The black box of {@code converter}'s plant control - upstream's {@code repc_a.dll}, beside its typed grid-following control -, as
     * upstream's ATP writes it ({@code AtpPlantControlWriter#writeBlackBox}): fed the bus's phase voltages {@code v}, the converter's
     * currents {@code read} - per unit of {@code currentBase} into it -, and the run's {@code powerStep} on its power, each in the
     * binary's unit and direction; started on the load flow, phase a's angle a step back as every DLL of this backend reads the bus
     * ({@link #converterControl}). Its references, out of the converter, the load flow's until its first call; handed on in the load
     * convention of the outer loops: {@code <id>_RPOP} and {@code <id>_RPOQ}. Read through upstream's measurement wrapper - EMTHub's PPC,
     * declared as its vendor ships it -, its copy of the wrapper in its place, beside its companion file and the vendor's binary, seen as
     * that copy declares it ({@code BlackBoxMeasurement#hostView}).
     */
    static String[] plantControl(List<EmtpSynchronousMachines.Device> devices, VoltageSourceConverter converter, String id, AveragedVscInitialState initial,
                                 String[] v, String[] read, double currentBase, double angle0, double omega, double timeStepSeconds,
                                 ConverterPowerStep powerStep) {
        // Read through upstream's measurement wrapper - EMTHub's PPC -, as its copy declares it (BlackBoxMeasurement#hostView): the same
        // signals, the vendor's parameters then the wrapper's, at the run's step.
        BlackBoxModel<VoltageSourceConverter> declared = BlackBoxModels.plantControl(converter);
        boolean measured = BlackBoxMeasurement.isMeasured(declared);
        BlackBoxModel<VoltageSourceConverter> model = BlackBoxMeasurement.plantControl(converter, DLL_PLATFORM, timeStepSeconds, omega / (2.0 * Math.PI));
        double vbpk = initial.peakPhaseVoltageBase();
        double ibpk = initial.peakPhaseCurrentBase();
        double angle = angle0 - omega * timeStepSeconds;
        List<String> inputs = new ArrayList<>();
        for (BlackBoxSignal input : model.getInputs()) {
            String pin = id + "_PC" + input.port();
            if (input.isConstant()) {
                devices.add(constant(pin, input.constant()));
                inputs.add(pin);
                continue;
            }
            if (input.quantity() == BlackBoxQuantity.ACTIVE_POWER_REFERENCE_DEVIATION_PU) {
                // The run's step on the converter's power, load convention, in the binary's direction.
                devices.add(EmtpSynchronousMachines.function(pin, pin, List.of(id + "_ZERO"), 0.0, "(" + number(input.sign()) + ")*(0"
                        + EmtpVoltageSourceConverters.powerStepTerm(powerStep, timeStepSeconds) + ")+0*u[1]"));
                inputs.add(pin);
                continue;
            }
            int phase = switch (input.quantity()) {
                case TERMINAL_VOLTAGE_A_PU, CONVERTER_CURRENT_A_PU -> 0;
                case TERMINAL_VOLTAGE_B_PU, CONVERTER_CURRENT_B_PU -> 1;
                case TERMINAL_VOLTAGE_C_PU, CONVERTER_CURRENT_C_PU -> 2;
                default -> throw new PowsyblException("SimuEmt Plus: converter '" + converter.getId() + "': input '" + input.port() + "' reads "
                        + input.quantity() + ", which EMTP does not feed a black-box plant control");
            };
            double offset = -2.0 * Math.PI / 3.0 * (phase == 2 ? -1 : phase);
            if (input.quantity().name().startsWith("TERMINAL_VOLTAGE")) {
                double divisor = input.unit().divisor(vbpk, 1.0e3);
                devices.add(EmtpSynchronousMachines.function(pin, pin, List.of(v[phase]), input.sign() * initial.terminalVoltage() * vbpk / divisor
                        * Math.cos(angle0 + offset), "u[1]*(" + number(input.sign() / divisor) + ")"));
            } else {
                double divisor = input.unit().divisor(ibpk, 1.0e3);
                devices.add(EmtpSynchronousMachines.function(pin, pin, List.of(read[phase]), input.sign() * ibpk / divisor
                        * Math.hypot(initial.directCurrent(), initial.quadratureCurrent())
                        * Math.cos(angle0 + Math.atan2(initial.quadratureCurrent(), initial.directCurrent()) + offset),
                        "u[1]*(" + number(input.sign() * Math.signum(currentBase) / divisor) + ")"));
            }
            inputs.add(pin);
        }
        List<Double> initialValues = model.getInitialValues().stream()
                .map(initialValue -> BlackBoxModels.plantControlInitialValue(initialValue.quantity(), initial, angle)).toList();
        String activeOut = id + "_RPBP";
        String reactiveOut = id + "_RPBQ";
        List<String> outputs = new ArrayList<>();
        List<Double> initialOutputs = new ArrayList<>();
        int unread = 0;
        for (BlackBoxSignal output : model.getOutputs()) {
            if (output.isUnread()) {
                outputs.add(id + "_PCU" + unread++);
                initialOutputs.add(0.0);
                continue;
            }
            boolean active = output.quantity() == BlackBoxQuantity.PLANT_ACTIVE_POWER_REFERENCE_PU;
            outputs.add(active ? activeOut : reactiveOut);
            initialOutputs.add(active ? -initial.activePower() : -initial.reactivePower());
        }
        Path dll = measured ? netlistDirectory().resolve(BlackBoxMeasurement.write(converter, declared, DLL_PLATFORM, timeStepSeconds, netlistDirectory()))
                : converterDll(converter, model, initial, angle, omega);
        devices.add(instance(id + "_PCB", model, dll, outputs, initialOutputs, inputs, initialValues));
        String activePower = id + "_RPOP";
        String reactivePower = id + "_RPOQ";
        devices.add(EmtpVoltageSourceConverters.scoped(EmtpSynchronousMachines.function(activePower, activePower, List.of(activeOut), initial.activePower(),
                "-u[1]")));
        devices.add(EmtpVoltageSourceConverters.scoped(EmtpSynchronousMachines.function(reactivePower, reactivePower, List.of(reactiveOut),
                initial.reactivePower(), "-u[1]")));
        return new String[] {activePower, reactivePower};
    }

    /**
     * The pin the DLL writes {@code output} on: {@code pin} itself when it gives it per unit in this project's direction ({@code factor}
     * 1, {@code BlackBoxModels#converterOutputPerUnit}), else a raw pin of its own, {@code <id>_BX<port>}, brought back onto {@code pin}
     * by a function multiplying it by {@code factor} - added to {@code perUnit}, starting on {@code initial}.
     */
    private static String perUnitOutput(List<EmtpSynchronousMachines.Device> perUnit, String id, BlackBoxSignal output, double factor,
                                        String pin, double initial) {
        if (factor == 1.0) {
            return pin;
        }
        String raw = id + "_BX" + output.port();
        perUnit.add(EmtpSynchronousMachines.function(pin, pin, List.of(raw), initial,
                (factor < 0.0 ? "(-u[1])*" : "u[1]*") + number(Math.abs(factor))));
        return raw;
    }

    /** The DC current per unit a black box covering {@code id}'s electrical part returns: the current it injects into its DC terminal 1,
     * on its rating over its DC voltage base ({@code EmtpVoltageSourceConverters#emfsAndDcCurrent} takes it in place of the EMFs' power
     * over the DC voltage). */
    static String dcCurrentOutput(String id) {
        return id + "Idc";
    }

    /**
     * The black-box machine of {@code generator}, on bus phase nodes {@code phaseNodes}, its terminal displaced by {@code offsetDegrees}, as
     * upstream's ATP builds it: per phase, its EMF - a controlled voltage source ({@code _cV}) to earth, as ATP's type-60 sources and
     * Kestrel's are - a converter's star point is isolated, a machine's stator earthed: from an isolated star, phase A of B2 faulted to earth,
     * B1's voltage was 43% off the white machine's -, its load-flow phasor {@code V + (R + jX) I} standing in for it in the steady state ({@code _Vsine}) - behind the model's
     * interface impedance, {@code R + jX} on the machine's rating, {@code 16L/Dt} across its inductance; the bus's voltage read by a
     * probe. Its DLL reads the bus's phase voltages and the current out of the machine - the source's, counted from its star point - per
     * unit of its peak phase bases, starts on the load flow ({@code P0}, {@code Q0}, {@code V0}, {@code Theta0} - phase a's voltage angle at
     * t = 0 as this backend's waveforms have it), and returns its EMF per unit.
     *
     * <p>The EMF is turned two steps on in alpha-beta: a step for the DLL's outputs, those of the step before ({@link #converterControl}),
     * and a step for the controlled source, which takes its control a step after it is computed - every EMF of this backend put a step
     * ahead. And its initial angle {@code Theta0} is given a step back, {@code angle - w Dt}: with no infinite bus on the bench, the
     * machine's own angle sets the network's. Measured 2026-11-22 against EMTP's own machine: turned one step, the bus 1.6e-3 off before
     * the fault, drifting to 2.8e-3; two, 4.6e-5 - and every bus 0.37 degree ahead of the load flow from the first period, a step's
     * angle, with {@code Theta0} the bus's angle, 0.73 with it a step on, within 0.006 with it a step back.
     *
     * <p>A generator's whole inverter - a wind turbine's - alike, as upstream's ATP writes it: its EMFs behind its coupling, the damping
     * across its reactance taken into the load flow's EMF ({@code BlackBoxModels#inverterCoupling}), its currents read out of it
     * ({@code INVERTER_CURRENT_*}), its EMFs given back ({@code INVERTER_EMF_*}); their star point isolated, as the typed WT4B's
     * ({@link EmtpInjector}): the zero sequence the bus's, which ATP and Kestrel, their sources earthed, add to the EMFs.
     */
    static List<EmtpSynchronousMachines.Device> machine(Generator generator, String[] phaseNodes, double offsetDegrees, EmtpSimulationSettings settings) {
        return machine(generator, phaseNodes, null, offsetDegrees, null, settings);
    }

    /**
     * The same, a black-box PV park's - an inverter reading its plant measurement point ({@code BlackBoxModels#readsPlant}) - on that point's
     * phase nodes {@code plantNodes}, its group transformer's grid side, as upstream's ATP feeds it: the point's voltages read by probes of
     * their own, per unit of its bus's peak phase base; its current the inverter's, which its group transformer carries unchanged in per
     * unit (upstream's {@code BlackBoxModels#plantMeasurementReasons}); its load flow's voltage and powers there given
     * ({@code BlackBoxPreInitialisation#plantInitialValue}); its active power reference's deviation {@code step}'s, from its instant on
     * the time step, or 0 ({@code null}).
     */
    static List<EmtpSynchronousMachines.Device> machine(Generator generator, String[] phaseNodes, String[] plantNodes, double offsetDegrees,
                                                        PowerReferenceStep step, EmtpSimulationSettings settings) {
        BlackBoxModel<Generator> model = BlackBoxModels.of(generator);
        com.powsybl.iidm.network.Bus bus = generator.getTerminal().getBusBreakerView().getBus();
        double nominalKv = bus.getVoltageLevel().getNominalV();
        double ratedMva = generator.getRatedS();
        double omega = 2.0 * Math.PI * settings.nominalFrequencyHz();
        double dt = settings.timeStepSeconds();
        double vbpk = nominalKv * 1.0e3 * Math.sqrt(2.0 / 3.0);
        double ibpk = ratedMva * 1.0e6 * Math.sqrt(2.0) / (Math.sqrt(3.0) * nominalKv * 1.0e3);
        double baseOhm = nominalKv * nominalKv / ratedMva;
        double r = model.getInterfaceResistance();
        double x = model.getInterfaceReactance();
        // An inverter's EMF drives its current through its coupling as every host builds it, the damping across its reactance with it
        // (upstream's BlackBoxModels#inverterCoupling) - which this circuit is; a machine's through its interface impedance.
        boolean inverter = BlackBoxModels.coversInverter(generator);
        double[] z = inverter ? BlackBoxModels.inverterCoupling(model, settings.nominalFrequencyHz(), dt) : new double[] {r, x};
        // The load flow's operating point, per unit of the machine's rating: V at its angle, I out of it, E = V + (R + jX) I.
        double angle = Math.toRadians(MachineInitialState.terminalAngleDegrees(generator, offsetDegrees));
        double v0 = bus.getV() / nominalKv;
        double[] i0 = MachineInitialState.terminalCurrent(generator, offsetDegrees);
        double vr = v0 * Math.cos(angle);
        double vi = v0 * Math.sin(angle);
        double er = vr + z[0] * i0[0] - z[1] * i0[1];
        double ei = vi + z[0] * i0[1] + z[1] * i0[0];
        double emf = Math.hypot(er, ei);
        double emfAngle = Math.atan2(ei, er);
        double current = Math.hypot(i0[0], i0[1]);
        double currentAngle = Math.atan2(i0[1], i0[0]);

        String id = EmtpVoltageSourceConverters.sanitize(generator.getId());
        String zero = id + "_ZERO";
        // An inverter's EMFs' star point isolated, as the typed WT4B's (EmtpInjector) and upstream's hosts' (Wt4bLogic#INJECTOR_COUPLING_REACTANCE_PU):
        // held to earth by its reference resistance only; a machine's stator earthed.
        String star = inverter ? id + "_N" : "";
        List<EmtpSynchronousMachines.Device> devices = new ArrayList<>();
        devices.add(new EmtpSynchronousMachines.Device("_c_cst", List.of("_c_cst;" + zero + ";1;1;" + zero + ",", "0,S1,")));
        if (inverter) {
            devices.add(element("_RLC", id + "_NREF", List.of(star), number(NumericalAids.BUS_EARTH_REFERENCE_OHM) + ",0,0,0,0,"));
        }
        double inductanceH = x * baseOhm / omega;
        String[] v = new String[3];
        String[] i = new String[3];
        String[] e = new String[3];
        for (int k = 0; k < 3; k++) {
            char phase = "abc".charAt(k);
            double offset = -2.0 * Math.PI / 3.0 * (k == 2 ? -1 : k);
            String inner = id + "_K" + phase;
            String junction = id + "_J" + phase;
            String standIn = id + "_M" + phase;
            v[k] = id + "_V" + phase;
            i[k] = id + "_I" + phase;
            e[k] = id + "_EMF" + phase;
            devices.add(element("_RLC", id + "_R" + phase, List.of(inner, junction), number(r * baseOhm) + ",0,0,0,0,"));
            devices.add(element("_RLC", id + "_L" + phase, List.of(junction, phaseNodes[k]), "0," + number(inductanceH) + ",0,0,0,"));
            devices.add(element("_RLC", id + "_LD" + phase, List.of(junction, phaseNodes[k]),
                    number(NumericalAids.seriesInductanceDampingOhm(inductanceH, dt)) + ",0,0,0,0,"));
            // The EMF's stand-in, in the steady state only.
            devices.add(element("_Vsine", id + "_STD" + phase, List.of(inner, standIn), number(vbpk * emf) + "," + number(settings.nominalFrequencyHz()) + ","
                    + number(Math.toDegrees(emfAngle + offset)) + ",-1,1E-15,"));
            devices.add(element("_cV", id + "_CV" + phase, List.of(standIn, star, e[k], id + "_CVV" + phase, i[k], id + "_CVP" + phase),
                    "-1,1E15,0,?v,?i,?p,>v,>i,>p,"));
            devices.add(element("_cI", id + "_PR" + phase, List.of(phaseNodes[k], "", zero, v[k], id + "_PRI" + phase, id + "_PRP" + phase),
                    "-1,1E15,0,0,0,0,>v,0,0,"));
        }
        // The DLL, on the bus's voltages and the machine's currents per unit.
        // Its signals out, but its EMFs - its speed, its field current, its field voltage at the load flow -, by quantity.
        java.util.Map<BlackBoxQuantity, String> signals = new java.util.EnumMap<>(BlackBoxQuantity.class);
        model.getOutputs().forEach(output -> signals.put(output.quantity(), id + output.port()));
        List<String> inputs = new ArrayList<>();
        for (BlackBoxSignal input : model.getInputs()) {
            String pin = id + input.port();
            if (input.isConstant()) {
                devices.add(new EmtpSynchronousMachines.Device("_c_cst", List.of("_c_cst;" + pin + ";1;1;" + pin + ",", number(input.constant()) + ",S1,")));
                inputs.add(pin);
                continue;
            }
            if (input.quantity() == BlackBoxQuantity.FIELD_VOLTAGE_PU) {
                inputs.add(typedRegulators(devices, generator, id, v, v0, vbpk, signals, pin));
                continue;
            }
            if (input.quantity() == BlackBoxQuantity.ACTIVE_POWER_REFERENCE_DEVIATION_PU) {
                devices.add(deviation(pin, step, zero, dt));
                inputs.add(pin);
                continue;
            }
            if (input.quantity().name().startsWith("PLANT_VOLTAGE")) {
                inputs.add(plantVoltage(devices, generator, input, pin, plantNodes, zero, offsetDegrees));
                continue;
            }
            if (input.quantity() == BlackBoxQuantity.MECHANICAL_POWER_PU) {
                // The load flow's, as upstream's backends and its pre-initialisation wrapper feed it (d6df9893): the machine's electrical
                // power and its stator's losses - no governor turns it.
                devices.add(constant(pin, model.isPreInitialised() ? BlackBoxPreInitialisation.mechanicalPower(generator, model, offsetDegrees)
                        : BlackBoxPreInitialisation.mechanicalPower(new double[] {vr, vi}, i0, r)));
                inputs.add(pin);
                continue;
            }
            int phase = switch (input.quantity()) {
                // A PV park's plant current: the inverter's, its group transformer carrying it unchanged in per unit.
                case TERMINAL_VOLTAGE_A_PU, MACHINE_CURRENT_A_PU, INVERTER_CURRENT_A_PU, PLANT_CURRENT_A_PU -> 0;
                case TERMINAL_VOLTAGE_B_PU, MACHINE_CURRENT_B_PU, INVERTER_CURRENT_B_PU, PLANT_CURRENT_B_PU -> 1;
                case TERMINAL_VOLTAGE_C_PU, MACHINE_CURRENT_C_PU, INVERTER_CURRENT_C_PU, PLANT_CURRENT_C_PU -> 2;
                default -> throw new PowsyblException("SimuEmt Plus: generator '" + generator.getId() + "': input '" + input.port() + "' reads "
                        + input.quantity() + ", which EMTP does not feed a black-box machine or inverter");
            };
            double offset = -2.0 * Math.PI / 3.0 * (phase == 2 ? -1 : phase);
            boolean voltage = input.quantity().name().startsWith("TERMINAL_VOLTAGE");
            devices.add(EmtpSynchronousMachines.function(pin, pin, List.of(voltage ? v[phase] : i[phase]),
                    voltage ? v0 * Math.cos(angle + offset) : current * Math.cos(currentAngle + offset), "u[1]/" + number(voltage ? vbpk : ibpk)));
            inputs.add(pin);
        }
        List<Double> initialValues = new ArrayList<>();
        for (BlackBoxInitialValue initialValue : model.getInitialValues()) {
            initialValues.add(switch (initialValue.quantity()) {
                case ACTIVE_POWER_PU -> vr * i0[0] + vi * i0[1];
                case REACTIVE_POWER_PU -> vi * i0[0] - vr * i0[1];
                case TERMINAL_VOLTAGE_MAGNITUDE_PU -> v0;
                // A step back: see above.
                case TERMINAL_VOLTAGE_ANGLE_RAD -> angle - omega * dt;
                case PLANT_VOLTAGE_MAGNITUDE_PU, PLANT_ACTIVE_POWER_PU, PLANT_REACTIVE_POWER_PU
                    -> BlackBoxPreInitialisation.plantInitialValue(generator, offsetDegrees, initialValue.quantity());
                default -> throw new PowsyblException("SimuEmt Plus: generator '" + generator.getId() + "': no initial value of "
                        + initialValue.quantity() + " for a black-box machine");
            });
        }
        String[] outputs = new String[3];
        List<String> outputPins = new ArrayList<>();
        List<Double> initialOutputValues = new ArrayList<>();
        for (BlackBoxSignal output : model.getOutputs()) {
            outputPins.add(id + output.port());
            switch (output.quantity()) {
                case MACHINE_EMF_A_PU, MACHINE_EMF_B_PU, MACHINE_EMF_C_PU, INVERTER_EMF_A_PU, INVERTER_EMF_B_PU, INVERTER_EMF_C_PU -> {
                    int phase = switch (output.quantity()) {
                        case MACHINE_EMF_A_PU, INVERTER_EMF_A_PU -> 0;
                        case MACHINE_EMF_B_PU, INVERTER_EMF_B_PU -> 1;
                        default -> 2;
                    };
                    outputs[phase] = id + output.port();
                    initialOutputValues.add(emf * Math.cos(emfAngle - 2.0 * Math.PI / 3.0 * (phase == 2 ? -1 : phase)));
                }
                // At rest until its first call, its outputs those of the step before: its speed 1; its field current and its field voltage
                // at the load flow, which only the binary knows, 0 - the typed regulator on its field voltage at the load flow then gives
                // the DLL's first call 0 plus its own state, 0, a step's field voltage of Td0' (6.5 s): nothing measurable.
                case ROTOR_SPEED_PU -> initialOutputValues.add(1.0);
                case FIELD_CURRENT_PU, INITIAL_FIELD_VOLTAGE_PU -> initialOutputValues.add(0.0);
                default -> throw new PowsyblException("SimuEmt Plus: generator '" + generator.getId() + "': output '" + output.port() + "' gives "
                        + output.quantity() + ", which EMTP does not take from a black-box machine or inverter");
            }
        }
        // Pre-initialised, the wrapper's circuit turned a step back, as Theta0 is: the DLL reads the bus a step behind.
        devices.add(instance(id + "_BBX", model, machineDll(generator, model, offsetDegrees - Math.toDegrees(omega * dt), settings.nominalFrequencyHz()), outputPins,
                initialOutputValues, inputs, initialValues));
        // Its field current, where the binary gives it, recorded: upstream's measure of a pre-initialised machine against one initialised
        // by its own data.
        String fieldCurrent = signals.get(BlackBoxQuantity.FIELD_CURRENT_PU);
        if (fieldCurrent != null) {
            devices.add(EmtpVoltageSourceConverters.scoped(EmtpSynchronousMachines.function(id + "_IFD", id + "_IFD", List.of(fieldCurrent), 0.0, "u[1]")));
        }

        // The EMFs in volts, turned two steps on: e'_k = (2/3) sum_j e_j cos(phi - (k - j) 2 pi / 3).
        double turn = 2.0 * omega * dt;
        for (int k = 0; k < 3; k++) {
            StringBuilder expression = new StringBuilder("(" + number(2.0 / 3.0 * vbpk) + ")*(");
            for (int j = 0; j < 3; j++) {
                expression.append(j == 0 ? "" : "+").append("(").append(number(Math.cos(turn - (k - j) * 2.0 * Math.PI / 3.0))).append(")*u[").append(j + 1).append("]");
            }
            expression.append(")");
            double offset = -2.0 * Math.PI / 3.0 * (k == 2 ? -1 : k);
            devices.add(EmtpSynchronousMachines.function(e[k], e[k], List.of(outputs), vbpk * emf * Math.cos(emfAngle + offset), expression.toString()));
        }
        return devices;
    }

    /** A PV park's plant measurement point's phase voltage {@code input} on {@code pin}: its node of {@code plantNodes} read by a probe,
     * per unit of its bus's peak phase base, from the load flow's ({@code BlackBoxPreInitialisation#plantLoadFlow}). Returns {@code pin}. */
    private static String plantVoltage(List<EmtpSynchronousMachines.Device> devices, Generator generator, BlackBoxSignal input, String pin,
                                       String[] plantNodes, String zero, double offsetDegrees) {
        if (plantNodes == null) {
            throw new PowsyblException("SimuEmt Plus: generator '" + generator.getId() + "': input '" + input.port() + "' reads " + input.quantity()
                    + ", but no plant measurement point was given");
        }
        int phase = switch (input.quantity()) {
            case PLANT_VOLTAGE_A_PU -> 0;
            case PLANT_VOLTAGE_B_PU -> 1;
            default -> 2;
        };
        String id = EmtpVoltageSourceConverters.sanitize(generator.getId());
        char letter = "abc".charAt(phase);
        String probe = id + "_PV" + letter;
        devices.add(element("_cI", id + "_PPR" + letter, List.of(plantNodes[phase], "", zero, probe, id + "_PPI" + letter, id + "_PPP" + letter),
                "-1,1E15,0,0,0,0,>v,0,0,"));
        com.powsybl.iidm.network.Bus plant = BlackBoxModels.groupTransformer(generator).getTerminal1().getBusBreakerView().getBus();
        double plantVbpk = plant.getVoltageLevel().getNominalV() * 1.0e3 * Math.sqrt(2.0 / 3.0);
        double[] v0 = BlackBoxPreInitialisation.plantLoadFlow(generator, offsetDegrees)[0];
        double offset = -2.0 * Math.PI / 3.0 * (phase == 2 ? -1 : phase);
        devices.add(EmtpSynchronousMachines.function(pin, pin, List.of(probe), Math.hypot(v0[0], v0[1]) * Math.cos(Math.atan2(v0[1], v0[0]) + offset),
                "u[1]/" + number(plantVbpk)));
        return pin;
    }

    /**
     * The typed regulators beside black-box machine {@code id}, as upstream's Kestrel writes them, its field voltage on {@code efd}: the
     * terminal voltage {@code Vt}, its bus's phase voltages {@code v}'s amplitude in alpha-beta, per unit of {@code vbpk}; an IEEE PSS1A in
     * service on the speed the DLL gives; the simplified AVR {@code Ka/(1+sTa)} on {@code Vt0 - Vt + Vs} - a white machine's regulator
     * starts on {@code Vref = Vt0 + Efd0/Ka}, but only the DLL knows {@code Efd0}, and gives it at every step: its state {@code Efd0 + x},
     * {@code x} from 0, {@code dx/dt = (Ka (Vt0 - Vt + Vs) - x) / Ta}, stopped at the limits of {@code Efd0 + x}, the field voltage clamped
     * to them. Disabled, the field voltage is {@code Efd0}. Returns {@code efd}.
     */
    private static String typedRegulators(List<EmtpSynchronousMachines.Device> devices, Generator generator, String id, String[] v, double vt0,
                                          double vbpk, java.util.Map<BlackBoxQuantity, String> signals, String efd) {
        String efd0 = signals.get(BlackBoxQuantity.INITIAL_FIELD_VOLTAGE_PU);
        if (efd0 == null) {
            throw new PowsyblException("SimuEmt Plus: generator '" + generator.getId() + "': a black-box machine fed by a typed excitation must give the"
                    + " field voltage it needs at the load flow, INITIAL_FIELD_VOLTAGE_PU, for that excitation to start on");
        }
        String vt = id + "_VT";
        String alpha = "(2*u[1]-u[2]-u[3])/3";
        String beta = "(u[2]-u[3])/" + number(Math.sqrt(3.0));
        devices.add(EmtpSynchronousMachines.function(vt, vt, List.of(v), vt0, "SQRT((" + alpha + ")*(" + alpha + ")+(" + beta + ")*(" + beta + "))/"
                + number(vbpk)));
        String vs = null;
        String speed = signals.get(BlackBoxQuantity.ROTOR_SPEED_PU);
        if (speed != null && generator.getExtension(PssModel.class) instanceof Pss1AModel pss && pss.isEnabled()) {
            String deviation = id + "_DW";
            devices.add(EmtpVoltageSourceConverters.scoped(EmtpSynchronousMachines.function(deviation, deviation, List.of(speed), 0.0, "u[1]-1")));
            vs = id + "_VS";
            devices.addAll(EmtpSynchronousMachines.pss1A(pss, id, deviation, vs));
        }
        if (!(generator.getExtension(ExcitationSystemModel.class) instanceof SimplifiedAvrModel avr) || !avr.isEnabled() || avr.getGain() == 0.0) {
            devices.add(EmtpSynchronousMachines.function(efd, efd, List.of(efd0), 0.0, "u[1]"));
            return efd;
        }
        String x = id + "_AVX";
        String rate = id + "_AVD";
        String max = number(avr.getMaxOutput());
        String min = number(avr.getMinOutput());
        List<String> rateInputs = new ArrayList<>(List.of(vt, x, efd0));
        String error = number(vt0) + "-u[1]";
        if (vs != null) {
            rateInputs.add(vs);
            error += "+u[4]";
        }
        String derivative = "((" + number(avr.getGain()) + ")*(" + error + ")-u[2])/" + number(avr.getTimeConstant());
        // Stopped at a limit while driven past it.
        String atMax = EmtpVoltageSourceConverters.step("u[3]+u[2]-" + max) + "*" + EmtpVoltageSourceConverters.step(derivative);
        String atMin = EmtpVoltageSourceConverters.step(min + "-u[3]-u[2]") + "*" + EmtpVoltageSourceConverters.step("-(" + derivative + ")");
        devices.add(EmtpSynchronousMachines.function(rate, rate, rateInputs, 0.0, "(1-" + atMax + "-" + atMin + ")*" + derivative));
        devices.add(EmtpVoltageSourceConverters.integrator(x, x, rate, 1.0, 0.0));
        devices.add(EmtpVoltageSourceConverters.scoped(EmtpSynchronousMachines.function(efd, efd, List.of(efd0, x), 0.0,
                EmtpVoltageSourceConverters.clampBetween("u[1]+u[2]", min, max))));
        return efd;
    }

    /** An electrical device: its header - part, name, its pins twice, its nodes - and its data line. */
    private static EmtpSynchronousMachines.Device element(String part, String name, List<String> nodes, String data) {
        return new EmtpSynchronousMachines.Device(part, List.of(part + ";" + name + ";" + nodes.size() + ";" + nodes.size() + ";" + String.join(",", nodes) + ",",
                data));
    }

    /**
     * {@code path} as the device reads one: its count of lines, then its lines of {@link EmtpNetlistWriter#MAX_LINE} characters - each but
     * the last that long exactly: the device pads a shorter one back to it with a space (a line cut a character short of an '_' read {@code
     * gf m_vsc_win32.dll}, 2026-12-02). A line starting with an '_', which EMTP would read as a device's first line, refused: {@link
     * #readablePath} spells the path so that none does.
     */
    static List<String> path(String path) {
        if (!readable(path)) {
            throw new PowsyblException("SimuEmt Plus: a path EMTP cannot read, a line of it starting with '_': " + path);
        }
        List<String> lines = new ArrayList<>();
        for (int start = 0; start < path.length(); start += EmtpNetlistWriter.MAX_LINE) {
            lines.add(path.substring(start, Math.min(path.length(), start + EmtpNetlistWriter.MAX_LINE)));
        }
        lines.add(0, Integer.toString(lines.size()));
        return lines;
    }

    /**
     * {@code path}, absolute, spelt so that no line of it as {@link #path} cuts it starts with an '_': a {@code .\\} after its root at a
     * time - the same file to Windows -, each putting every character after it two on.
     */
    static String readablePath(String path) {
        int root = path.indexOf('\\') + 1;
        String spelt = path;
        while (!readable(spelt)) {
            spelt = spelt.substring(0, root) + ".\\" + spelt.substring(root);
        }
        return spelt;
    }

    /** Whether no line of {@code path} as {@link #path} cuts it starts with an '_'. */
    static boolean readable(String path) {
        for (int start = 0; start < path.length(); start += EmtpNetlistWriter.MAX_LINE) {
            if (path.charAt(start) == '_') {
                return false;
            }
        }
        return true;
    }
}
