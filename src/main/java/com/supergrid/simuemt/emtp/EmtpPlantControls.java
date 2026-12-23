/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.iidm.network.VoltageSourceConverter;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
import com.powsybl.simuemt.extensions.hvdc.AveragedVscInitialState;
import com.powsybl.simuemt.extensions.hvdc.plant.RepcAPlantControl;
import com.powsybl.simuemt.extensions.hvdc.plant.VscPlantControlModel;

import java.util.List;
import java.util.function.UnaryOperator;

import static com.supergrid.simuemt.emtp.EmtpNetlistWriter.number;
import static com.supergrid.simuemt.emtp.EmtpSynchronousMachines.firstOrder;
import static com.supergrid.simuemt.emtp.EmtpSynchronousMachines.function;
import static com.supergrid.simuemt.emtp.EmtpVoltageSourceConverters.integrator;
import static com.supergrid.simuemt.emtp.EmtpVoltageSourceConverters.step;

/**
 * WECC's plant control REPC_A ({@link RepcAPlantControl}) in EMTP, by the equations upstream's backends write: on its measurements,
 * generator convention, in the frame of a PLL - the voltage {@code vd + j vq} and the current {@code id + j iq} out of the plant, pu -,
 * the voltage branch giving {@code Qext} and the frequency branch {@code Pref}.
 * <ul>
 *     <li>The voltage branch: the regulated voltage - the voltage less {@code (Rc + j Xc) I} with line drop compensation, else the
 *     voltage plus {@code Kc Q} -, or the reactive power, through {@code Tfltr}; its error from the load flow's through the dead band
 *     {@code [dbd1, dbd2]} and within {@code [emin, emax]}; a PI within {@code [Qmin, Qmax]}, frozen while the voltage is under {@code
 *     Vfrz}; the lead-lag {@code (1 + s Tft) / (1 + s Tfv)}.</li>
 *     <li>The frequency branch, if on: the frequency's error {@code 1 - w / ws} through its dead band {@code [fdbd1, fdbd2]}, times
 *     {@code Ddn} below and {@code Dup} above; plus {@code Plant_pref} less the power through {@code Tp}, within {@code [femin, femax]};
 *     a PI within {@code [Pmin, Pmax]}; the lag {@code Tlag}. Off, {@code Pref} is {@code Plant_pref}.</li>
 * </ul>
 * Each PI Dynawo's {@code LimPIDFreeze}: {@code Kp e + I} within its limits, its integral rising at {@code Ki (e + (y - u) / (Kp Ni))},
 * {@link RepcAPlantControl#PI_ANTI_WINDUP_NI}, from its output's load-flow value.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
final class EmtpPlantControls {

    private EmtpPlantControls() {
    }

    /** Whether {@code converter} carries a typed plant control. */
    static boolean hasPlantControl(VoltageSourceConverter converter) {
        return converter.getExtension(VscPlantControlModel.class) instanceof RepcAPlantControl;
    }

    /**
     * {@code converter}'s typed REPC_A, its devices into {@code devices}, as upstream's ATP writes it ({@code AtpPlantControlWriter}): its
     * own PLL on the bus's phase voltages {@code v}, peak base {@code vbpk}, as the grid-following control's - {@code w = ws + Kp vq + Ki
     * int vq}, from {@code angle0} -, the converter's currents {@code currents} read in its frame, per unit of {@code currentBase} into the
     * converter - negated, out of it, the generator convention REPC_A holds -; {@code Plant_pref} the load flow's power, stepped by the
     * run's {@code powerStep}, given in the load convention. Returns the outer loops' active and reactive power references, in the load
     * convention they hold their powers in: {@code <id>_RPOP} and {@code <id>_RPOQ}.
     */
    static String[] converter(List<EmtpSynchronousMachines.Device> devices, VoltageSourceConverter converter, String id, AveragedVscInitialState initial,
                              String[] v, double vbpk, String[] currents, double currentBase, double angle0, double wSync, double timeStepSeconds,
                              ConverterPowerStep powerStep) {
        RepcAPlantControl plant = (RepcAPlantControl) converter.getExtension(VscPlantControlModel.class);
        UnaryOperator<String> name = local -> id + "_" + local;
        // Its own PLL.
        String theta = name.apply("RPT");
        String vd = name.apply("RPVD");
        String vq = name.apply("RPVQ");
        devices.add(EmtpVoltageSourceConverters.park(vd, vd, v, theta, "COS", vbpk, initial.terminalVoltage(), false));
        devices.add(EmtpVoltageSourceConverters.park(vq, vq, v, theta, "SIN", vbpk, 0.0, true));
        String integral = name.apply("RPI");
        String deviation = name.apply("RPD");
        String advance = name.apply("RPA");
        String omega = name.apply("RPW");
        devices.add(integrator(integral, integral, vq, 1.0, 0.0));
        devices.add(function(deviation, deviation, List.of(vq, integral), 0.0, "(" + number(plant.getPll().proportionalGain()) + ")*u[1]+("
                + number(plant.getPll().integralGain()) + ")*u[2]"));
        devices.add(integrator(advance, advance, deviation, 1.0, 0.0));
        devices.add(function(theta, theta, List.of(advance), angle0, "(" + number(angle0) + ")+(" + number(wSync) + ")*t+u[1]"));
        devices.add(function(omega, omega, List.of(deviation), wSync, "(" + number(wSync) + ")+u[1]"));
        // Its measurements, generator convention: the current out of the converter.
        String gd = name.apply("RPGD");
        String gq = name.apply("RPGQ");
        devices.add(EmtpVoltageSourceConverters.park(gd, gd, currents, theta, "COS", -currentBase, -initial.directCurrent(), false));
        devices.add(EmtpVoltageSourceConverters.park(gq, gq, currents, theta, "SIN", -currentBase, -initial.quadratureCurrent(), true));
        // Plant_pref: the load flow's, out of the converter, less the run's step on the power into it.
        double p0 = -initial.activePower();
        String plantReference = name.apply("RPPR");
        String stepTerm = EmtpVoltageSourceConverters.powerStepTerm(powerStep, timeStepSeconds);
        devices.add(function(plantReference, plantReference, List.of(vq), p0, "(" + number(p0) + ")" + (stepTerm.isEmpty() ? "" : "-(0" + stepTerm + ")")
                + "+0*u[1]"));
        String[] references = repcA(devices, name, plant.getVoltageBranch(), plant.getFrequencyBranch(), vd, vq, gd, gq, omega, wSync,
                new double[] {initial.terminalVoltage(), 0.0, -initial.directCurrent(), -initial.quadratureCurrent()}, p0, -initial.reactivePower(),
                plantReference);
        // Into the load convention of the outer loops.
        String activePower = name.apply("RPOP");
        String reactivePower = name.apply("RPOQ");
        devices.add(EmtpVoltageSourceConverters.scoped(function(activePower, activePower, List.of(references[0]), initial.activePower(), "-u[1]")));
        devices.add(EmtpVoltageSourceConverters.scoped(function(reactivePower, reactivePower, List.of(references[1]), initial.reactivePower(), "-u[1]")));
        return new String[] {activePower, reactivePower};
    }

    /**
     * REPC_A's devices into {@code devices}, named by {@code name}: on {@code vd, vq, id, iq} - their load-flow values {@code initial} -,
     * {@code omega} the PLL's speed, rad/s, {@code wSync} the nominal one; {@code plantReference} its {@code Plant_pref}, a signal; its
     * outputs at rest on {@code outputP0} and {@code outputQ0}. Returns its active power reference {@code Pref} and its reactive one {@code
     * Qext}, generator convention; and records the voltage under its freeze, {@code <RPZ>}.
     */
    static String[] repcA(List<EmtpSynchronousMachines.Device> devices, UnaryOperator<String> name, RepcAPlantControl.VoltageBranch vb,
                          RepcAPlantControl.FrequencyBranch fb, String vd, String vq, String id, String iq, String omega, double wSync, double[] initial,
                          double outputP0, double outputQ0, String plantReference) {
        double vd0 = initial[0];
        double vq0 = initial[1];
        double id0 = initial[2];
        double iq0 = initial[3];
        double p0 = vd0 * id0 + vq0 * iq0;
        double q0 = vq0 * id0 - vd0 * iq0;
        List<String> measured = List.of(vd, vq, id, iq);
        String p = name.apply("RPP");
        String q = name.apply("RPQ");
        String v = name.apply("RPV");
        devices.add(function(p, p, measured, p0, "u[1]*u[3]+u[2]*u[4]"));
        devices.add(function(q, q, measured, q0, "u[2]*u[3]-u[1]*u[4]"));
        devices.add(function(v, v, List.of(vd, vq), Math.hypot(vd0, vq0), "SQRT(u[1]*u[1]+u[2]*u[2])"));

        // The voltage branch.
        String regulated = name.apply("RPR");
        double regulated0;
        if (vb.lineDropCompensation()) {
            String rc = "(" + number(vb.compensationResistance()) + ")";
            String xc = "(" + number(vb.compensationReactance()) + ")";
            String real = "(u[1]-" + rc + "*u[3]+" + xc + "*u[4])";
            String imaginary = "(u[2]-" + rc + "*u[4]-" + xc + "*u[3])";
            regulated0 = Math.hypot(vd0 - vb.compensationResistance() * id0 + vb.compensationReactance() * iq0,
                    vq0 - vb.compensationResistance() * iq0 - vb.compensationReactance() * id0);
            devices.add(function(regulated, regulated, measured, regulated0, "SQRT(" + real + "*" + real + "+" + imaginary + "*" + imaginary + ")"));
        } else {
            regulated0 = Math.hypot(vd0, vq0) + vb.droopGain() * q0;
            devices.add(function(regulated, regulated, List.of(v, q), regulated0, "u[1]+(" + number(vb.droopGain()) + ")*u[2]"));
        }
        String filtered = name.apply("RPF");
        String error = name.apply("RPE");
        double reference = vb.voltageControl() ? regulated0 : q0;
        devices.add(firstOrder(filtered, filtered, vb.voltageControl() ? regulated : q, reference, 1.0, 1.0, 0.0, vb.filterTimeConstant()));
        devices.add(function(error, error, List.of(filtered), 0.0, "(" + number(reference) + ")-u[1]"));
        String limitedError = deadbandAndLimits(devices, name, "RE", error, vb.deadbandMin(), vb.deadbandMax(), vb.errorMin(), vb.errorMax());
        String frozen = name.apply("RPZ");
        devices.add(EmtpVoltageSourceConverters.scoped(function(frozen, frozen, List.of(v), 0.0, step("(" + number(vb.freezeVoltage()) + ")-u[1]"))));
        String qPi = pi(devices, name, "RQ", limitedError, frozen, vb.proportionalGain(), vb.integralGain(), vb.reactivePowerMin(), vb.reactivePowerMax(),
                outputQ0);
        String qExt = name.apply("RPX");
        devices.add(firstOrder(qExt, qExt, qPi, outputQ0, 1.0, 1.0, vb.leadTimeConstant(), vb.lagTimeConstant()));

        // The frequency branch.
        if (!fb.enabled()) {
            return new String[] {plantReference, qExt};
        }
        String frequencyError = name.apply("RPFE");
        devices.add(function(frequencyError, frequencyError, List.of(omega), 0.0, "1-u[1]/(" + number(wSync) + ")"));
        String deviation = deadbandAndLimits(devices, name, "RF", frequencyError, fb.frequencyDeadbandMin(), fb.frequencyDeadbandMax(), Double.NaN,
                Double.NaN);
        String droop = name.apply("RPFD");
        devices.add(function(droop, droop, List.of(deviation), 0.0, "(" + number(fb.downDroop()) + ")*" + min("u[1]", "0") + "+("
                + number(fb.upDroop()) + ")*" + max("u[1]", "0")));
        String filteredPower = name.apply("RPPF");
        devices.add(firstOrder(filteredPower, filteredPower, p, p0, 1.0, 1.0, 0.0, fb.powerFilterTimeConstant()));
        String powerError = name.apply("RPPE");
        devices.add(function(powerError, powerError, List.of(droop, plantReference, filteredPower), 0.0, "u[1]+u[2]-u[3]"));
        String limitedPowerError = deadbandAndLimits(devices, name, "RG", powerError, 0.0, 0.0, fb.errorMin(), fb.errorMax());
        String pPi = pi(devices, name, "RA", limitedPowerError, null, fb.proportionalGain(), fb.integralGain(), fb.activePowerMin(), fb.activePowerMax(),
                outputP0);
        String pRef = name.apply("RPL");
        devices.add(firstOrder(pRef, pRef, pPi, outputP0, 1.0, 1.0, 0.0, fb.lagTimeConstant()));
        return new String[] {pRef, qExt};
    }

    /** A PI {@code Kp e + I} within {@code [min, max]}, Dynawo's {@code LimPIDFreeze}: its integral from {@code initial}, rising at
     * {@code Ki (e + (y - u) / (Kp Ni))}, stopped while {@code frozen} - a signal, or none - is 1. Returns the limited output. */
    private static String pi(List<EmtpSynchronousMachines.Device> devices, UnaryOperator<String> name, String prefix, String error, String frozen,
                             double kp, double ki, double min, double max, double initial) {
        String integral = name.apply(prefix + "J");
        String unlimited = name.apply(prefix + "U");
        String output = name.apply(prefix + "O");
        String integrand = name.apply(prefix + "N");
        devices.add(function(unlimited, unlimited, List.of(error, integral), initial, "(" + number(kp) + ")*u[1]+u[2]"));
        devices.add(function(output, output, List.of(unlimited), Math.min(Math.max(initial, min), max), clamp("u[1]", number(min), number(max))));
        String windBack = "(u[2]-u[3])/(" + number(kp * RepcAPlantControl.PI_ANTI_WINDUP_NI) + ")";
        if (frozen == null) {
            devices.add(function(integrand, integrand, List.of(error, output, unlimited), 0.0, "(" + number(ki) + ")*(u[1]+" + windBack + ")"));
        } else {
            devices.add(function(integrand, integrand, List.of(error, output, unlimited, frozen), 0.0, "(" + number(ki) + ")*(u[1]+" + windBack
                    + ")*(1-u[4])"));
        }
        devices.add(integrator(integral, integral, integrand, 1.0, initial));
        return output;
    }

    /** {@code error}'s dead band - 0 within {@code [dbMin, dbMax]}, {@code error} less the edge beyond, none if both are 0 - then its
     * limits {@code [min, max]}, none if NaN. Returns the result's signal. */
    private static String deadbandAndLimits(List<EmtpSynchronousMachines.Device> devices, UnaryOperator<String> name, String prefix, String error,
                                            double dbMin, double dbMax, double min, double max) {
        // A device each, EMTP's expressions kept short (long ones fail to assemble).
        String result = error;
        if (dbMin != 0.0 || dbMax != 0.0) {
            result = name.apply(prefix + "D");
            devices.add(function(result, result, List.of(error), 0.0, step("u[1]-(" + number(dbMax) + ")") + "*(u[1]-(" + number(dbMax) + "))+"
                    + step("(" + number(dbMin) + ")-u[1]") + "*(u[1]-(" + number(dbMin) + "))"));
        }
        if (!Double.isNaN(min)) {
            String limited = name.apply(prefix + "M");
            devices.add(function(limited, limited, List.of(result), 0.0, clamp("u[1]", number(min), number(max))));
            result = limited;
        }
        return result;
    }

    private static String min(String a, String b) {
        return "0.5*((" + a + ")+(" + b + ")-ABS((" + a + ")-(" + b + ")))";
    }

    private static String max(String a, String b) {
        return "0.5*((" + a + ")+(" + b + ")+ABS((" + a + ")-(" + b + ")))";
    }

    private static String clamp(String x, String low, String high) {
        return max(min(x, "(" + high + ")"), "(" + low + ")");
    }
}
