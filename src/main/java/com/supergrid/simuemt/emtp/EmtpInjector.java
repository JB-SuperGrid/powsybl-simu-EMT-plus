/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.simuemt.extensions.circuit.NumericalAids;
import com.powsybl.simuemt.extensions.wind.Wt4bLogic;
import com.powsybl.simuemt.extensions.wind.Wt4bModel;

import java.util.List;

import static com.supergrid.simuemt.emtp.EmtpNetlistWriter.number;
import static com.supergrid.simuemt.emtp.EmtpSynchronousMachines.firstOrder;
import static com.supergrid.simuemt.emtp.EmtpSynchronousMachines.function;
import static com.supergrid.simuemt.emtp.EmtpVoltageSourceConverters.integrator;
import static com.supergrid.simuemt.emtp.EmtpVoltageSourceConverters.step;
import static com.supergrid.simuemt.emtp.EmtpWindTurbines.PHASE_OFFSETS;
import static com.supergrid.simuemt.emtp.EmtpWindTurbines.clamp;
import static com.supergrid.simuemt.emtp.EmtpWindTurbines.element;

/**
 * The WT4B's injector in EMTP ({@link Wt4bLogic}), every WECC injector's - a wind turbine's, a PV park's, an SVSMO3 STATCOM's, as
 * upstream's backends share it: its power stage on its bus - the voltage's probe, behind a breaker if it is blocked the meter its current
 * is read on, the coupling reactance and its damping, the EMF and its steady-state stand-in, its star point isolated -; its PLL on its
 * terminal's Park transform; its EMF {@code E = vf + Zc (id - j iq) + Kp ((id - j iq) - i)} in the loop's frame, a step ahead. Its devices
 * {@code <id>_<code>}, in pu of {@code ratedMva}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
final class EmtpInjector {

    private final String id;
    private final List<EmtpSynchronousMachines.Device> devices;
    private final String[] phaseNodes;
    private final String zero;
    private final double nominalKv;
    private final double ratedMva;
    private final double theta0;
    private final double u0;
    private final double id0;
    private final double iq0;
    private final EmtpSimulationSettings settings;
    private final double blockingSeconds;
    private final double blockingOhms;
    private final double omega;
    private final double dt;
    private final double vbpk;
    private final double ibpk;
    private final Wt4bLogic.Coupling coupling;
    private final double ed0;
    private final double eq0;
    private final String[] v = new String[3];
    private final String[] i = new String[3];

    /**
     * {@code id}'s injector on its bus's phases {@code phaseNodes}, its devices added to {@code devices}, {@code zero} a constant 0: its
     * loop's angle {@code theta0} at the start, rad, its voltage {@code u0} and currents {@code (id0, iq0)} there, pu; blocked at {@code
     * blockingSeconds} - {@code NaN} for never -, its breaker's forcing resistance {@code blockingOhms}.
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    EmtpInjector(String id, List<EmtpSynchronousMachines.Device> devices, String[] phaseNodes, String zero, double nominalKv, double ratedMva,
                 double theta0, double u0, double id0, double iq0, EmtpSimulationSettings settings, double blockingSeconds, double blockingOhms) {
        this.id = id;
        this.devices = devices;
        this.phaseNodes = phaseNodes;
        this.zero = zero;
        this.nominalKv = nominalKv;
        this.ratedMva = ratedMva;
        this.theta0 = theta0;
        this.u0 = u0;
        this.id0 = id0;
        this.iq0 = iq0;
        this.settings = settings;
        this.blockingSeconds = blockingSeconds;
        this.blockingOhms = blockingOhms;
        this.omega = 2.0 * Math.PI * settings.nominalFrequencyHz();
        this.dt = settings.timeStepSeconds();
        this.vbpk = nominalKv * 1.0e3 * Math.sqrt(2.0 / 3.0);
        this.ibpk = ratedMva * 1.0e6 / (1.5 * vbpk);
        this.coupling = Wt4bLogic.injectorCoupling(settings.nominalFrequencyHz(), dt);
        this.ed0 = coupling.directEmf(u0, id0, iq0);
        this.eq0 = coupling.quadratureEmf(0.0, id0, iq0);
    }

    private String n(String code) {
        return id + "_" + code;
    }

    private String f(String code, List<String> inputs, double rest, String expression) {
        devices.add(function(n(code), n(code), inputs, rest, expression));
        return n(code);
    }

    private String integral(String code, String rate, double output0) {
        devices.add(integrator(n(code), n(code), rate, 1.0, output0));
        return n(code);
    }

    private String lag(String code, String input, double rest, double timeConstant) {
        devices.add(firstOrder(n(code), n(code), input, rest, 1.0, 1.0, 0.0, timeConstant));
        return n(code);
    }

    /** Its power stage. */
    void powerStage() {
        // The power stage, phase by phase: the bus voltage's probe; behind a breaker if it is blocked, the meter the injector's current is
        // read on; the coupling reactance and its damping; the EMF, its stand-in in the steady state.
        double couplingH = Wt4bLogic.INJECTOR_COUPLING_REACTANCE_PU * nominalKv * nominalKv / ratedMva / omega;
        String star = n("N");
        for (int k = 0; k < 3; k++) {
            char phase = "abc".charAt(k);
            String node = phaseNodes[k];
            v[k] = n("V" + phase);
            i[k] = n("IM" + phase);
            devices.add(element("_cI", n("PR" + phase), List.of(node, "", zero, v[k], n("PRI" + phase), n("PRP" + phase)), "-1,1E15,0,0,0,0,>v,0,0,"));
            String meterBus = node;
            if (!Double.isNaN(blockingSeconds)) {
                meterBus = n("B" + phase);
                // From the bus, its forcing switch, opened half a period on whatever its current, a resistance across it; then its breaker
                // proper, at its current's first zero or under the margin (Wt4bLogic#BLOCKING_BREAKER_FORCING_PERIODS).
                String forcing = n("F" + phase);
                double forcingSeconds = Wt4bLogic.blockingBreakerForcingSeconds(blockingSeconds, settings.nominalFrequencyHz());
                devices.add(element("_Sw0", n("BRF" + phase), List.of(node, forcing), "-1," + number(NumericalAids.switchingInstant(forcingSeconds, dt))
                        + ",1000000000,0,0,,1,.1,.001,5,"));
                devices.add(element("_RLC", n("BRR" + phase), List.of(node, forcing), number(blockingOhms) + ",0,0,0,0,"));
                devices.add(element("_Sw0", n("BRK" + phase), List.of(forcing, meterBus), "-1," + number(NumericalAids.switchingInstant(blockingSeconds, dt))
                        + "," + number(Wt4bLogic.BLOCKING_BREAKER_CURRENT_MARGIN_AMPERES) + ",0,0,,1,.1,.001,5,"));
                // Its bus's RC to earth, from the start, as every upstream backend writes it (NumericalAids#WIND_TURBINE_BUS_SNUBBER_F): its
                // breaker let go, the bus may be held by nothing but a transformer's winding.
                devices.add(element("_RLC", n("SNB" + phase), List.of(node), number(NumericalAids.WIND_TURBINE_BUS_SNUBBER_OHM) + ",0,"
                        + number(NumericalAids.WIND_TURBINE_BUS_SNUBBER_F) + ",0,0,"));
            }
            String measured = n("X" + phase);
            devices.add(element("_cV", n("MET" + phase), List.of(measured, meterBus, zero, n("MV" + phase), i[k], n("MP" + phase)), "-1,1E15,0,?v,?i,?p,>v,>i,>p,"));
            String inner = n("K" + phase);
            String standIn = n("M" + phase);
            devices.add(element("_RLC", n("LC" + phase), List.of(inner, measured), "0," + number(couplingH) + ",0,0,0,"));
            devices.add(element("_RLC", n("LCD" + phase), List.of(inner, measured), number(NumericalAids.seriesInductanceDampingOhm(couplingH, dt)) + ",0,0,0,0,"));
            devices.add(element("_Vsine", n("STD" + phase), List.of(inner, standIn), number(vbpk * Math.hypot(ed0, eq0)) + ","
                    + number(settings.nominalFrequencyHz()) + "," + number(Math.toDegrees(theta0 + Math.atan2(eq0, ed0) + PHASE_OFFSETS[k])) + ",-1,1E-15,"));
            devices.add(element("_cV", n("CV" + phase), List.of(standIn, star, n("E" + phase), n("CVV" + phase), n("CVI" + phase), n("CVP" + phase)),
                    "-1,1E15,0,?v,?i,?p,>v,>i,>p,"));
        }
        devices.add(element("_RLC", n("NREF"), List.of(star), number(NumericalAids.BUS_EARTH_REFERENCE_OHM) + ",0,0,0,0,"));
    }

    /** Its PLL ({@code <id>_VD}, {@code _VQ}, its speed deviation {@code _WD}, rad/s), on {@code pll}'s gains: returns its angle. */
    String pll(Wt4bModel.Pll pll) {
        String theta = n("TH");
        String vd = n("VD");
        String vq = n("VQ");
        devices.add(EmtpVoltageSourceConverters.park(vd, vd, v, theta, "COS", vbpk, u0, false));
        devices.add(EmtpVoltageSourceConverters.park(vq, vq, v, theta, "SIN", vbpk, 0.0, true));
        String rate = "(" + number(pll.integralGain()) + ")*u[1]";
        f("XIR", List.of(vq, n("XI")), 0.0, rate + "*(1-" + step("u[2]-(" + number(pll.frequencyMax() - 1.0) + ")") + "*" + step(rate) + "-"
                + step("(" + number(pll.frequencyMin() - 1.0) + ")-u[2]") + "*" + step("-" + rate) + ")");
        integral("XI", n("XIR"), 0.0);
        // Its frequency deviation, Kp vq plus its integral, bounded too, as upstream's (its df6bfb64, Wt4bModel.Pll).
        f("WD", List.of(vq, n("XI")), 0.0, "(" + number(omega) + ")*" + clamp("(" + number(pll.proportionalGain()) + ")*u[1]+u[2]",
                "(" + number(pll.frequencyMin() - 1.0) + ")", "(" + number(pll.frequencyMax() - 1.0) + ")"));
        integral("TI", n("WD"), 0.0);
        f("TH", List.of(n("TI")), theta0, "(" + number(theta0) + ")+(" + number(omega) + ")*t+u[1]");
        return theta;
    }

    /** Its EMF, its currents {@code jd}, {@code jq}, pu, in the PLL's frame. */
    void emf(String jd, String jq) {
        String theta = n("TH");
        String vd = n("VD");
        String vq = n("VQ");
        // The injector: the voltage through its lag, the current it injects read on its meter, its EMF a step ahead.
        String vf = lag("VF", vd, u0, Wt4bLogic.INJECTOR_VOLTAGE_TIME_CONSTANT_S);
        String vg = lag("VG", vq, 0.0, Wt4bLogic.INJECTOR_VOLTAGE_TIME_CONSTANT_S);
        devices.add(EmtpVoltageSourceConverters.park(n("IMD"), n("IMD"), i, theta, "COS", -ibpk, id0, false));
        devices.add(EmtpVoltageSourceConverters.park(n("IMQ"), n("IMQ"), i, theta, "SIN", -ibpk, iq0, false));
        double kp = Wt4bLogic.injectorCurrentGainPu(settings.nominalFrequencyHz());
        f("ED", List.of(vf, jd, jq, n("IMD")), ed0, "u[1]+(" + number(coupling.resistance()) + ")*u[2]+(" + number(coupling.reactance()) + ")*u[3]+("
                + number(kp) + ")*(u[2]-u[4])");
        f("EQ", List.of(vg, jd, jq, n("IMQ")), eq0, "u[1]+(" + number(coupling.reactance()) + ")*u[2]-(" + number(coupling.resistance()) + ")*u[3]-("
                + number(kp) + ")*(u[3]-u[4])");
        for (int k = 0; k < 3; k++) {
            double ahead = PHASE_OFFSETS[k] + omega * dt;
            f("E" + "abc".charAt(k), List.of(n("ED"), n("EQ"), theta), vbpk * (ed0 * Math.cos(theta0 + PHASE_OFFSETS[k]) - eq0 * Math.sin(theta0 + PHASE_OFFSETS[k])),
                    number(vbpk) + "*(u[1]*COS(u[3]+(" + number(ahead) + "))-u[2]*SIN(u[3]+(" + number(ahead) + ")))");
        }
    }
}
