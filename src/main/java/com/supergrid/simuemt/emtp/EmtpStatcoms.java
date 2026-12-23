/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.StaticVarCompensator;
import com.powsybl.simuemt.extensions.svc.StaticVarCompensatorModel;
import com.powsybl.simuemt.extensions.svc.Svsmo3InitialState;
import com.powsybl.simuemt.extensions.svc.Svsmo3Logic;
import com.powsybl.simuemt.extensions.svc.Svsmo3Model;
import com.powsybl.simuemt.extensions.wind.Wt4bModel;

import java.util.ArrayList;
import java.util.List;

import static com.supergrid.simuemt.emtp.EmtpNetlistWriter.number;
import static com.supergrid.simuemt.emtp.EmtpSynchronousMachines.firstOrder;
import static com.supergrid.simuemt.emtp.EmtpSynchronousMachines.function;
import static com.supergrid.simuemt.emtp.EmtpVoltageSourceConverters.integrator;
import static com.supergrid.simuemt.emtp.EmtpVoltageSourceConverters.scoped;
import static com.supergrid.simuemt.emtp.EmtpVoltageSourceConverters.step;
import static com.supergrid.simuemt.emtp.EmtpWindTurbines.clamp;

/**
 * An {@link Svsmo3Model} static var compensator in EMTP, WECC's STATCOM, by the equations every upstream backend writes ({@link
 * Svsmo3Logic}), as upstream's {@code AtpWt4bWriter} writes them in TACS: on the WT4B's injector and PLL ({@link EmtpInjector}), on its
 * MBASE, its currents {@code (0, It)}, capacitive positive.
 * <ul>
 *     <li>The measurement: the bus voltage's amplitude {@code V}, {@code sqrt((2/3) (va^2 + vb^2 + vc^2))} over the base crest, through
 *     {@code (1 + s Tc1) / (1 + s Tb1)}.</li>
 *     <li>The error {@code Vref - Vr - Xc0 It} within {@code [vemin, vemax]}, through {@code (1 + s Tc2) / (1 + s Tb2)} if {@code Tb2}
 *     is set.</li>
 *     <li>The rating {@code Ishrt Imax1} until the time over {@code Imax1} reaches {@code Tdelay1}; the limits on {@code V}: both times
 *     {@code (V - UV2) / (UV1 - UV2)} within [0, 1], the capacitive one {@code 1 - 2 (V - OV1) / (OV2 - OV1)} past {@code OV1}, both 0
 *     past {@code OV2}.</li>
 *     <li>The PI, its integral stopped past a limit it is pushed beyond, its output within the limits; the firing delay {@code To}.</li>
 *     <li>The time over the continuous rating, counting while {@code |It| > Imax1}, wound back once back to normal.</li>
 * </ul>
 * Recorded: {@code control:<id>_VM}, {@code _VR}, {@code _IT}, {@code _IR}, {@code _TU} - upstream's PSCAD {@code SV}, {@code SVR},
 * {@code SIT}, {@code SIR}, {@code STAU}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
final class EmtpStatcoms {

    private EmtpStatcoms() {
    }

    /** Whether {@code svc} is an SVSMO3 STATCOM. */
    static boolean isStatcom(StaticVarCompensator svc) {
        return svc.getExtension(StaticVarCompensatorModel.class) instanceof Svsmo3Model;
    }

    /** {@code svc}'s devices on its bus's phases {@code phaseNodes}, its bus displaced by {@code offsetDegrees} - its vector group's. */
    static List<EmtpSynchronousMachines.Device> statcom(StaticVarCompensator svc, String[] phaseNodes, double offsetDegrees, EmtpSimulationSettings settings) {
        Svsmo3Model model = (Svsmo3Model) svc.getExtension(StaticVarCompensatorModel.class);
        Svsmo3InitialState initial = Svsmo3InitialState.of(svc, model);
        Bus bus = svc.getTerminal().getBusBreakerView().getBus();
        double nominalKv = bus.getVoltageLevel().getNominalV();
        double vbpk = nominalKv * 1.0e3 * Math.sqrt(2.0 / 3.0);
        String id = EmtpVoltageSourceConverters.sanitize(svc.getId());
        List<EmtpSynchronousMachines.Device> devices = new ArrayList<>();
        Statcom s = new Statcom(id, devices);
        double v0 = initial.terminalVoltage();
        double it0 = initial.current();
        String zero = s.n("ZERO");
        devices.add(new EmtpSynchronousMachines.Device("_c_cst", List.of("_c_cst;" + zero + ";1;1;" + zero + ",", "0,S1,")));
        EmtpInjector injector = new EmtpInjector(id, devices, phaseNodes, zero, nominalKv, model.getModelBase(), Math.toRadians(bus.getAngle() + offsetDegrees),
                v0, 0.0, it0, settings, Double.NaN, Double.NaN);
        injector.powerStage();
        injector.pll(new Wt4bModel.Pll(Svsmo3Logic.PLL_PROPORTIONAL_GAIN, Svsmo3Logic.PLL_INTEGRAL_GAIN, Svsmo3Logic.PLL_FREQUENCY_MAX,
                Svsmo3Logic.PLL_FREQUENCY_MIN));

        // The measurement: the amplitude, through Tc1/Tb1.
        String v = s.recorded("VM", List.of(s.n("Va"), s.n("Vb"), s.n("Vc")), v0, "SQRT((u[1]*u[1]+u[2]*u[2]+u[3]*u[3])*"
                + number(2.0 / 3.0 / (vbpk * vbpk)) + ")");
        devices.add(scoped(firstOrder(s.n("VR"), s.n("VR"), v, v0, 1.0, 1.0, model.getMeasurementLeadTimeConstant(), model.getMeasurementLagTimeConstant())));
        // The error, the slope on It, within [vemin, vemax], through Tc2/Tb2.
        String it = s.n("IT");
        String error = s.f("ER", List.of(s.n("VR"), it), initial.error(), clamp("(" + number(initial.voltageReference()) + ")-u[1]-("
                + number(model.getSlope()) + ")*u[2]", number(model.getVoltageErrorMin()), number(model.getVoltageErrorMax())));
        if (model.getLagTimeConstant() > 0.0) {
            devices.add(firstOrder(s.n("EE"), s.n("EE"), error, initial.error(), 1.0, 1.0, model.getLeadTimeConstant(), model.getLagTimeConstant()));
            error = s.n("EE");
        }

        // The rating, Ishrt Imax1 until the time over Imax1 reaches Tdelay1, and the limits on V.
        double imax1 = model.getContinuousCurrentRating();
        String tau = s.n("TU");
        double rating0 = model.getShortTermRatingDelay() > 0.0 ? model.getShortTermCurrentRating() * imax1 : imax1;
        String rating = model.getShortTermRatingDelay() > 0.0
                ? s.recorded("IR", List.of(tau), rating0, number(imax1) + "*(1+(" + number(model.getShortTermCurrentRating() - 1.0) + ")*"
                        + step("(" + number(model.getShortTermRatingDelay()) + ")-u[1]") + ")")
                : s.recorded("IR", List.of(tau), rating0, number(imax1) + "+0*u[1]");
        String under = clamp("(u[2]-(" + number(model.getUndervoltage2()) + "))/" + number(model.getUndervoltage1() - model.getUndervoltage2()), "0", "1");
        s.f("FB", List.of(rating, v), -Svsmo3Logic.inductiveLimit(model, v0, rating0), "u[1]*" + under + "*" + step("(" + number(model.getOvervoltage2())
                + ")-u[2]"));
        String over = clamp("(u[2]-(" + number(model.getOvervoltage1()) + "))/" + number(model.getOvervoltage2() - model.getOvervoltage1()), "0", "1");
        String hi = s.f("HI", List.of(s.n("FB"), v), Svsmo3Logic.capacitiveLimit(model, v0, rating0), "u[1]*(1-2*" + over + ")");
        String lo = s.f("LO", List.of(s.n("FB")), Svsmo3Logic.inductiveLimit(model, v0, rating0), "-u[1]");

        // The regulator: its integral stopped past a limit it is pushed beyond, its output clamped; then the firing delay.
        String x = s.n("X");
        s.f("XN", List.of(error, x, hi, lo), 0.0, "(" + number(model.getIntegralGain()) + ")*u[1]*(1-" + step("u[2]-u[3]") + "*" + step("u[1]")
                + "-" + step("u[4]-u[2]") + "*" + step("-u[1]") + ")");
        devices.add(integrator(x, x, s.n("XN"), 1.0, initial.integralState()));
        String u = s.f("U", List.of(error, x), it0, "(" + number(model.getProportionalGain()) + ")*u[1]+u[2]");
        String y = s.f("Y", List.of(u, lo, hi), it0, clamp("u[1]", "u[2]", "u[3]"));
        devices.add(scoped(firstOrder(it, it, y, it0, 1.0, 1.0, 0.0, model.getFiringDelayTimeConstant())));

        // The time over the continuous rating: counting while |It| > Imax1, wound back once back to normal - in [UV1, OV1], the regulator
        // asking less than Imax1.
        s.f("TN", List.of(it, v, u, tau), 0.0, step("ABS(u[1])-" + number(imax1)) + "-" + step("u[2]-(" + number(model.getUndervoltage1()) + ")") + "*"
                + step("(" + number(model.getOvervoltage1()) + ")-u[2]") + "*" + step(number(imax1) + "-ABS(u[3])") + "*u[4]/"
                + number(Svsmo3Logic.TIMER_RESET_TIME_CONSTANT_S));
        devices.add(scoped(integrator(tau, tau, s.n("TN"), 1.0, 0.0)));

        // The injector: (id, iq) = (0, It), pu of MBASE.
        injector.emf(zero, it);
        return devices;
    }

    /** One STATCOM's control devices {@code <id>_<code>}. */
    private record Statcom(String id, List<EmtpSynchronousMachines.Device> devices) {

        String n(String code) {
            return id + "_" + code;
        }

        String f(String code, List<String> inputs, double rest, String expression) {
            devices.add(function(n(code), n(code), inputs, rest, expression));
            return n(code);
        }

        String recorded(String code, List<String> inputs, double rest, String expression) {
            devices.add(scoped(function(n(code), n(code), inputs, rest, expression)));
            return n(code);
        }
    }
}
