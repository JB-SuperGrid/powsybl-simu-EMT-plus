/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.iidm.network.Bus;
import com.powsybl.iidm.network.Generator;
import com.powsybl.simuemt.extensions.circuit.NumericalAids;
import com.powsybl.simuemt.extensions.circuit.VectorGroupOffsets;
import com.powsybl.simuemt.extensions.event.PowerReferenceStep;
import com.powsybl.simuemt.extensions.solar.PvModel;
import com.powsybl.simuemt.extensions.wind.WeccInverter;
import com.powsybl.simuemt.extensions.wind.WeccPlantInitialState;
import com.powsybl.simuemt.extensions.wind.Wt3Model;
import com.powsybl.simuemt.extensions.wind.Wt4bInitialState;
import com.powsybl.simuemt.extensions.wind.Wt4bLogic;
import com.powsybl.simuemt.extensions.wind.Wt4bModel;

import java.util.ArrayList;
import java.util.List;

import static com.supergrid.simuemt.emtp.EmtpNetlistWriter.number;
import static com.supergrid.simuemt.emtp.EmtpSynchronousMachines.firstOrder;
import static com.supergrid.simuemt.emtp.EmtpSynchronousMachines.function;
import static com.supergrid.simuemt.emtp.EmtpVoltageSourceConverters.integrator;
import static com.supergrid.simuemt.emtp.EmtpVoltageSourceConverters.scoped;
import static com.supergrid.simuemt.emtp.EmtpVoltageSourceConverters.step;

/**
 * A {@link Wt4bModel} wind turbine in EMTP, Dynawo's WT4B, by the equations every backend writes ({@link Wt4bLogic}): in pu of its rating,
 * generator convention, its currents {@code (id, iq)} the injector's - a positive {@code iq} producing reactive power. Blocked, its bus has
 * an RC to earth on each phase from the start, upstream's ({@link NumericalAids#WIND_TURBINE_BUS_SNUBBER_F}, {@link
 * NumericalAids#WIND_TURBINE_BUS_SNUBBER_OHM}), which holds it once its breaker has let go.
 * <ul>
 *     <li>The PLL on its terminal's Park transform, {@code wdev = Kp vq + I}, {@code I} the integral of {@code Ki vq} held within {@code
 *     [OmegaMin - 1, OmegaMax - 1]}.</li>
 *     <li>REEC_A: its fault ride-through while the voltage is out of {@code [VDip, VUp]}, freezing what integrates; the reactive power
 *     reference the load flow's within {@code [QMin, QMax]}, over the filtered voltage through {@code tIq}; the injection {@code Kqv} times
 *     the voltage's deviation past its dead band within {@code [Iql1, Iqh1]}, held at {@code IqFrz} - or on the voltage - for {@code tHoldIq}
 *     after a dip; the active current the power order over the voltage; the current limits on the filtered voltage's tables and {@code
 *     IMax}, the reactive current first unless {@code PQFlag}, the active one's held {@code tHoldIpMax} after a dip.</li>
 *     <li>REGC_A: the converter's lag on each current, the active one's rise at most {@code Rrpwr}, within the low voltage power logic's
 *     limit if on; the reactive one's rate limited after a dip the way the initial reactive power's sign says.</li>
 *     <li>The injector: an EMF {@code E = vf + Zc (id - j iq) + Kp ((id - j iq) - i)} in the loop's frame behind {@link
 *     Wt4bLogic#INJECTOR_COUPLING_REACTANCE_PU} and its damping, {@code vf} the terminal voltage through {@link
 *     Wt4bLogic#INJECTOR_VOLTAGE_TIME_CONSTANT_S}, {@code i} the current it injects, read on a meter - rebuilt a step ahead of the loop's
 *     angle, EMTP's network taking a control signal a step late.</li>
 * </ul>
 * Dynawo's discrete logic continuous, as {@link Wt4bLogic} writes it: the time since the last dip ended, reset while one lasts; each hold 1
 * while it is under its duration. Blocked ({@code ConverterBlocking} on its generator): the injector's currents times a flag stepping to 0
 * at its instant, and a breaker between its bus and its meter letting go of each phase at its current's first zero, or under 1 A, behind
 * a forcing switch from the bus opened half a period on whatever its current, a resistance across it - for good (upstream's {@link
 * Wt4bLogic#BLOCKING_BREAKER_FORCING_PERIODS}).
 *
 * <p>REEC_A's power factor, reactive power and voltage controls, as upstream's backends write them: with {@code PfFlag}, the reactive
 * power reference the active power through {@code tpREEC} times the power factor angle's tangent; with {@code VFlag}, the voltage
 * reference a PI on the reactive power within {@code [VMin, VMax]}, rather than {@code VRef1} plus the reference; with {@code QFlag}, the
 * reactive current a PI on the voltage within {@code +/- IqMax}, rather than the reference over the voltage through {@code tIq} - each PI's
 * integral frozen through a dip and wound back at {@link Wt4bLogic#PI_ANTI_WINDUP_NI}, from the load flow's state. A negative {@code
 * tHoldIq} is written (the injection held on the voltage).
 *
 * <p>A WECC PV park ({@link PvModel}, upstream's {@code a61e84e5}) the same way, its REEC_B REEC_A with flat current limits on its commands
 * through their 10 ms lags ({@link PvModel#CURRENT_LIMIT_INPUT_TIME_CONSTANT_S}), its injection whatever the ride-through, its active power
 * order the plant control's through Dynawo's slew rate limiter and {@code tPord}, frozen through a dip, within {@code [PMin, PMax]}; its
 * plant control REPC_A ({@link EmtpPlantControls}) on its group transformer's grid side, probed there, in the PLL's frame, its {@code
 * Plant_pref} stepped by a {@code PowerReferenceStep}.
 *
 * <p>A WECC type 3 turbine ({@link Wt3Model}, upstream's) the same way, REEC_A's power order its mechanics', as upstream's {@code
 * AtpWt3Writer} writes them: the torque control WTGQa on the plant control's reference - or the load flow's power, stepped -, REEC_A's
 * slew limiter, speed product ({@code PFlag}) and lag, the pitch control WTGPa, the aerodynamics WTGAa and the two-mass drive train
 * WTGTa on the electrical power; Dynawo's limited integrators each state's rate stopped at its bounds.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
final class EmtpWindTurbines {

    private static final double[] PHASE_OFFSETS = {0.0, -2.0 * Math.PI / 3.0, 2.0 * Math.PI / 3.0};

    private EmtpWindTurbines() {
    }

    /** Dynawo's slew rate limiter on REEC_B's active power reference, upstream's: its gap to the reference over this, within {@code
     * [DPMin, DPMax]}. */
    static final double SLEW_TIME_CONSTANT_S = 0.001;

    /** Whether {@code generator} is a WECC inverter: a WT4B, a PV park ({@link PvModel}) or a type 3 turbine. */
    static boolean isWindTurbine(Generator generator) {
        return WeccInverter.of(generator) != null;
    }

    /** Why {@code generator}'s WECC inverter cannot be written yet - empty if it can. */
    static List<String> unsupportedReasons(Generator generator) {
        return new ArrayList<>();
    }

    /** Whether {@code generator}'s power reference can be stepped: a plant control's {@code Plant_pref}, or a type 3 turbine's torque
     * control's reference. */
    static boolean takesPowerReferenceStep(Generator generator) {
        WeccInverter inverter = WeccInverter.of(generator);
        return inverter != null && (inverter.hasPlantControl() || inverter.isTypeThree());
    }

    /** {@code generator}'s devices on its bus's phases {@code phaseNodes}, its plant control's on {@code plantPhaseNodes} - its group
     * transformer's grid side, {@code null} without one -, blocked at {@code blockingSeconds} - {@code NaN} for never -, its {@code
     * Plant_pref} stepped by {@code step}, or not ({@code null}). */
    static List<EmtpSynchronousMachines.Device> turbine(Generator generator, String[] phaseNodes, String[] plantPhaseNodes, double blockingSeconds,
                                                        PowerReferenceStep step, EmtpSimulationSettings settings) {
        return new Turbine(generator, phaseNodes, plantPhaseNodes, blockingSeconds, step, settings).write();
    }

    /** One turbine's devices. */
    private static final class Turbine {

        private final Generator generator;
        private final String[] phaseNodes;
        private final String[] plantPhaseNodes;
        private final double blockingSeconds;
        private final PowerReferenceStep step;
        private final EmtpSimulationSettings settings;
        private final WeccInverter model;
        private final Wt4bInitialState initial;
        private final Wt4bLogic logic;
        private final String id;
        private final List<EmtpSynchronousMachines.Device> devices = new ArrayList<>();

        private Turbine(Generator generator, String[] phaseNodes, String[] plantPhaseNodes, double blockingSeconds, PowerReferenceStep step,
                        EmtpSimulationSettings settings) {
            this.generator = generator;
            this.phaseNodes = phaseNodes;
            this.plantPhaseNodes = plantPhaseNodes;
            this.blockingSeconds = blockingSeconds;
            this.step = step;
            this.settings = settings;
            this.model = WeccInverter.of(generator);
            this.initial = Wt4bInitialState.of(generator);
            this.logic = new Wt4bLogic(model, initial);
            this.id = EmtpVoltageSourceConverters.sanitize(generator.getId());
        }

        private String n(String code) {
            return id + "_" + code;
        }

        /** The function {@code <id>_<code>} of {@code inputs}, at rest on {@code rest}. */
        private String f(String code, List<String> inputs, double rest, String expression) {
            devices.add(function(n(code), n(code), inputs, rest, expression));
            return n(code);
        }

        /** The same, its output recorded. */
        private String recorded(String code, List<String> inputs, double rest, String expression) {
            devices.add(scoped(function(n(code), n(code), inputs, rest, expression)));
            return n(code);
        }

        /** The integral {@code <id>_<code>} of {@code rate}, from {@code output0}. */
        private String integral(String code, String rate, double output0) {
            devices.add(integrator(n(code), n(code), rate, 1.0, output0));
            return n(code);
        }

        /** {@code input} through a lag {@code 1 / (1 + sT)}, at rest on {@code rest}. */
        private String lag(String code, String input, double rest, double timeConstant) {
            devices.add(firstOrder(n(code), n(code), input, rest, 1.0, 1.0, 0.0, timeConstant));
            return n(code);
        }

        private List<EmtpSynchronousMachines.Device> write() {
            Wt4bModel.ElectricalControl reec = model.electricalControl();
            PvModel.ElectricalControl reecB = model.electricalControlB();
            Wt4bModel.GeneratorConverter regc = model.generatorConverter();
            Wt4bModel.Pll pll = model.pll();
            double omega = 2.0 * Math.PI * settings.nominalFrequencyHz();
            double dt = settings.timeStepSeconds();
            double vbpk = initial.nominalKv() * 1.0e3 * Math.sqrt(2.0 / 3.0);
            double ibpk = initial.ratedMva() * 1.0e6 / (1.5 * vbpk);
            Bus bus = generator.getTerminal().getBusBreakerView().getBus();
            double theta0 = initial.angle() + Math.toRadians(VectorGroupOffsets.of(generator.getNetwork()).degrees(bus));
            double u0 = initial.voltage();
            double id0 = initial.activeCurrent();
            double iq0 = initial.reactiveCurrent();
            Wt4bLogic.Coupling coupling = Wt4bLogic.injectorCoupling(settings.nominalFrequencyHz(), dt);
            double ed0 = coupling.directEmf(u0, id0, iq0);
            double eq0 = coupling.quadratureEmf(0.0, id0, iq0);
            String zero = n("ZERO");
            devices.add(new EmtpSynchronousMachines.Device("_c_cst", List.of("_c_cst;" + zero + ";1;1;" + zero + ",", "0,S1,")));

            // The power stage, phase by phase: the bus voltage's probe; behind a breaker if it is blocked, the meter the injector's current is
            // read on; the coupling reactance and its damping; the EMF, its stand-in in the steady state.
            double couplingH = Wt4bLogic.INJECTOR_COUPLING_REACTANCE_PU * initial.nominalKv() * initial.nominalKv() / initial.ratedMva() / omega;
            String star = n("N");
            String[] v = new String[3];
            String[] i = new String[3];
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
                    devices.add(element("_RLC", n("BRR" + phase), List.of(node, forcing), number(Wt4bLogic.blockingBreakerOhms(initial)) + ",0,0,0,0,"));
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

            // The PLL.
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

            // The injector's currents, REGC_A's - blocked, times a flag stepping to 0 at its instant -, and the measurements.
            String jd = n("ID");
            String jq = n("IQ");
            if (!Double.isNaN(blockingSeconds)) {
                String release = number(NumericalAids.switchingInstant(blockingSeconds, dt));
                f("JD", List.of(n("ID")), id0, "u[1]*" + step("(" + release + ")-t"));
                f("JQ", List.of(n("IQ")), iq0, "u[1]*" + step("(" + release + ")-t"));
                jd = n("JD");
                jq = n("JQ");
            }
            String u = recorded("U", List.of(vd, vq), u0, "SQRT(u[1]*u[1]+u[2]*u[2])");
            recorded("P", List.of(vd, vq, jd, jq), initial.activePower(), "u[1]*u[3]-u[2]*u[4]");
            recorded("Q", List.of(vd, vq, jd, jq), initial.reactivePower(), "u[2]*u[3]+u[1]*u[4]");

            // REEC_A: the fault ride-through; the voltage filtered.
            String frt = recorded("FRT", List.of(u), 0.0, step("(" + number(reec.voltageDipThreshold()) + ")-u[1]") + "+" + step("u[1]-("
                    + number(reec.voltageUpThreshold()) + ")"));
            String run = f("RN", List.of(frt), 1.0, "1-u[1]");
            String uf = lag("UF", u, u0, reec.voltageFilterTimeConstant());
            String floored = "0.5*(u[1]+" + number(Wt4bLogic.VOLTAGE_FLOOR_PU) + "+ABS(u[1]-" + number(Wt4bLogic.VOLTAGE_FLOOR_PU) + "))";
            // The plant control (REPC_A), at its group transformer's grid side, in the PLL's frame: its active and reactive power references.
            String[] plantReferences = model.hasPlantControl() ? plantControl(theta, jd, jq, omega) : null;
            // The reactive power reference: the load flow's, or the active power's on its power factor; within [QMin, QMax].
            double qRef0 = reec.powerFactorControl() ? Math.tan(initial.powerFactorAngle()) * initial.activePower() : initial.reactivePower();
            double qLim0 = Math.min(Math.max(qRef0, reec.reactivePowerMin()), reec.reactivePowerMax());
            String qLim;
            if (reec.powerFactorControl()) {
                String pf = lag("PF", n("P"), initial.activePower(), reec.activePowerFilterTimeConstant());
                qLim = f("QL", List.of(pf), qLim0, clamp("(" + number(Math.tan(initial.powerFactorAngle())) + ")*u[1]", number(reec.reactivePowerMin()),
                        number(reec.reactivePowerMax())));
            } else if (plantReferences != null) {
                qLim = f("QL", List.of(plantReferences[1]), qLim0, clamp("u[1]", number(reec.reactivePowerMin()), number(reec.reactivePowerMax())));
            } else {
                qLim = f("QL", List.of(zero), qLim0, number(qLim0) + "+0*u[1]");
            }
            // The time since the last dip ended, every hold's clock.
            f("SNR", List.of(run, frt, n("SN")), 1.0, "u[1]-u[2]*u[3]/" + number(Wt4bLogic.TIMER_RESET_TIME_CONSTANT_S));
            String since = integral("SN", n("SNR"), Wt4bLogic.TIME_SINCE_DIP_INITIAL_S);

            // The current limits, on the filtered voltage's tables, the reactive current first unless PQFlag.
            String ipTable = table("TP", reec.activeCurrentLimit(), uf);
            String iqTable = table("TQ", reec.reactiveCurrentLimit(), uf);
            String imax2 = number(reec.currentMax() * reec.currentMax());
            // REEC_B's limits (CurrentLimitsCalculationB): on the commands through their lags, its tables flat.
            String idLimit = reecB == null ? n("IDC") : lag("LMD", n("IDC"), id0, PvModel.CURRENT_LIMIT_INPUT_TIME_CONSTANT_S);
            String iqLimit = reecB == null ? n("IC") : lag("LMQ", n("IC"), iq0, PvModel.CURRENT_LIMIT_INPUT_TIME_CONSTANT_S);
            String headroom = "SQRT(0.5*((" + imax2 + "-u[2]*u[2])+ABS(" + imax2 + "-u[2]*u[2])))";
            String ipLimit;
            String iqMax;
            if (reec.activePowerPriority()) {
                ipLimit = f("IPR", List.of(ipTable), logic.activeCurrentLimit0(), min("u[1]", number(reec.currentMax())));
                iqMax = f("IQM", List.of(iqTable, idLimit), Math.min(Wt4bModel.ElectricalControl.limitAt(reec.reactiveCurrentLimit(), u0),
                        Math.sqrt(Math.max(reec.currentMax() * reec.currentMax() - id0 * id0, 0.0))), min("u[1]", headroom));
            } else {
                iqMax = f("IQM", List.of(iqTable), Math.min(Wt4bModel.ElectricalControl.limitAt(reec.reactiveCurrentLimit(), u0), reec.currentMax()),
                        min("u[1]", number(reec.currentMax())));
                ipLimit = f("IPR", List.of(ipTable, iqLimit), logic.activeCurrentLimit0(), min("u[1]", headroom));
            }
            String ipMax = ipLimit;
            if (reec.activeCurrentLimitHoldTime() > 0.0) {
                f("IPN", List.of(frt, ipLimit, n("IPS")), 0.0, "u[1]*(u[2]-u[3])/" + number(Wt4bLogic.SAMPLE_TIME_CONSTANT_S));
                integral("IPS", n("IPN"), logic.activeCurrentLimit0());
                ipMax = f("IPM", List.of(run, since, n("IPS"), ipLimit), logic.activeCurrentLimit0(), "u[1]*" + step("(" + number(reec.activeCurrentLimitHoldTime())
                        + ")-u[2]") + "*(u[3]-u[4])+u[4]");
            }

            // The reactive current: the voltage PI's, or the reference over the voltage through tIq - frozen through a dip; plus the
            // injection and its logic.
            String iqBase;
            if (reec.voltageControl()) {
                String vSel;
                if (reec.reactivePowerControl()) {
                    String qError = f("QE", List.of(qLim, n("Q")), qLim0 - initial.reactivePower(), "u[1]-u[2]");
                    vSel = pi("QPI", qError, reec.reactivePowerProportionalGain(), reec.reactivePowerIntegralGain(), number(reec.voltageMin()),
                            number(reec.voltageMax()), List.of(), logic.reactivePowerPiIntegral0(), run);
                } else {
                    vSel = f("VS", List.of(qLim), Math.min(Math.max(reec.voltageBias() + qLim0, reec.voltageMin()), reec.voltageMax()),
                            clamp("(" + number(reec.voltageBias()) + ")+u[1]", number(reec.voltageMin()), number(reec.voltageMax())));
                }
                String vError = f("VE", List.of(vSel, uf), 0.0, "u[1]-u[2]");
                iqBase = pi("VPI", vError, reec.voltageProportionalGain(), reec.voltageIntegralGain(), "-u[2]", "u[2]", List.of(iqMax),
                        logic.voltagePiIntegral0(), run);
            } else {
                f("BN", List.of(run, uf, n("IB"), qLim), 0.0, "u[1]*(u[4]/(" + floored.replace("u[1]", "u[2]") + ")-u[3])/"
                        + number(reec.reactiveCurrentTimeConstant()));
                iqBase = integral("IB", n("BN"), iq0);
            }
            String deviation = "(" + number(initial.injectionVoltageReference(reec)) + ")-u[1]";
            String high = "0.5*((" + deviation + "-(" + number(reec.injectionDeadbandHigh()) + "))+ABS(" + deviation + "-(" + number(reec.injectionDeadbandHigh()) + ")))";
            String low = "0.5*((" + deviation + "-(" + number(reec.injectionDeadbandLow()) + "))-ABS(" + deviation + "-(" + number(reec.injectionDeadbandLow()) + ")))";
            f("DZ", List.of(uf), 0.0, "(" + number(reec.injectionGain()) + ")*(" + high + "+" + low + ")");
            String injection = f("IV", List.of(n("DZ")), 0.0, clamp("u[1]", number(reec.injectionMin()), number(reec.injectionMax())));
            if (reecB != null) {
                // REEC_B's: whatever the ride-through.
                f("IJ", List.of(injection), 0.0, "u[1]");
            } else if (reec.injectionHoldTime() != 0.0) {
                String held = reec.injectionHoldTime() < 0.0 ? "u[4]" : number(reec.frozenInjection());
                f("IJ", List.of(frt, run, since, injection), 0.0, "u[1]*u[4]+u[2]*" + step("(" + number(Math.abs(reec.injectionHoldTime())) + ")-u[3]") + "*" + held);
            } else {
                f("IJ", List.of(frt, injection), 0.0, "u[1]*u[2]");
            }
            String iqCommand = f("IC", List.of(iqBase, n("IJ"), iqMax), iq0, clamp("u[1]+u[2]", "-u[3]", "u[3]"));
            String order = order(reec, plantReferences, zero, frt, run);
            String idCommand = f("IDC", List.of(uf, ipMax, order), id0, clamp("u[3]/(" + floored + ")", "0", "u[2]"));

            // REGC_A: the active current's lag, its rise at most Rrpwr, within the low voltage power logic's limit if on.
            f("GDE", List.of(idCommand, n("GD")), 0.0, min("(u[1]-u[2])/" + number(regc.converterTimeConstant()), number(regc.activeCurrentRecoveryRate())));
            integral("GD", n("GDE"), id0);
            if (regc.lowVoltagePowerLogic()) {
                lag("UG", u, u0, regc.lvplVoltageFilterTimeConstant());
                double slope = regc.lvplGain() / (regc.lvplBreakpoint() - regc.lvplZeroCrossing());
                String ramp = "0.5*((" + number(slope) + ")*(u[2]-(" + number(regc.lvplZeroCrossing()) + "))+ABS((" + number(slope) + ")*(u[2]-("
                        + number(regc.lvplZeroCrossing()) + "))))";
                String above = step("u[2]-(" + number(regc.lvplBreakpoint()) + ")");
                recorded("ID", List.of(n("GD"), n("UG")), id0, min("u[1]", above + "*" + number(Wt4bModel.NO_LIMIT) + "+(1-" + above + ")*" + ramp));
            } else {
                recorded("ID", List.of(n("GD")), id0, "u[1]");
            }
            // The reactive current's lag, rate limited after a dip the way the initial reactive power's sign says.
            String limitedTime = step("(" + number(regc.reactiveCurrentRateLimitTime()) + ")-u[4]");
            String raw = "(u[1]-u[2])/" + number(regc.converterTimeConstant());
            String qRate = raw;
            if (logic.reactiveCurrentRateLimitedUp()) {
                qRate = min(raw, "u[3]*" + limitedTime + "*(" + number(regc.reactiveCurrentRateMax()) + ")+(1-u[3]*" + limitedTime + ")*" + number(Wt4bModel.NO_LIMIT));
            } else if (logic.reactiveCurrentRateLimitedDown()) {
                qRate = max(raw, "u[3]*" + limitedTime + "*(" + number(regc.reactiveCurrentRateMin()) + ")-(1-u[3]*" + limitedTime + ")*" + number(Wt4bModel.NO_LIMIT));
            }
            f("GQE", List.of(iqCommand, n("IQ"), run, since), 0.0, qRate);
            devices.add(scoped(integrator(n("IQ"), n("IQ"), n("GQE"), 1.0, iq0)));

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
            return devices;
        }

        /**
         * Its REPC_A ({@link EmtpPlantControls#repcA}) at its group transformer's grid side: that bus's voltage on the PLL's frame {@code
         * theta} - the group transformer YNy0, the frame the same on both sides -, the injector's currents {@code jd}, {@code jq} (WECC's
         * {@code id - j iq}, what the transformer carries, in pu), the PLL's speed; {@code Plant_pref} the load flow's power there, stepped
         * by the run's power step. Its powers and voltage there recorded ({@code control:<id>_PPP}, {@code _PPQ}, {@code _PPV}). Returns
         * its active and reactive power references, generator convention.
         */
        private String[] plantControl(String theta, String jd, String jq, double omega) {
            WeccPlantInitialState plant = WeccPlantInitialState.of(generator, model, initial);
            double crest = plant.busNominalKv() * 1.0e3 * Math.sqrt(2.0 / 3.0);
            String zero = n("ZERO");
            String[] h = new String[3];
            for (int k = 0; k < 3; k++) {
                char phase = "abc".charAt(k);
                h[k] = n("H" + phase);
                devices.add(element("_cI", n("HPR" + phase), List.of(plantPhaseNodes[k], "", zero, h[k], n("HPRI" + phase), n("HPRP" + phase)),
                        "-1,1E15,0,0,0,0,>v,0,0,"));
            }
            String hvd = n("HVD");
            String hvq = n("HVQ");
            devices.add(EmtpVoltageSourceConverters.park(hvd, hvd, h, theta, "COS", crest, plant.directVoltage(), false));
            devices.add(EmtpVoltageSourceConverters.park(hvq, hvq, h, theta, "SIN", crest, plant.quadratureVoltage(), true));
            // WECC's id - j iq into REPC_A's id + j iq.
            String hiq = f("HIQ", List.of(jq), -initial.reactiveCurrent(), "-u[1]");
            recorded("PPP", List.of(hvd, hvq, jd, jq), plant.activePower(), "u[1]*u[3]-u[2]*u[4]");
            recorded("PPQ", List.of(hvd, hvq, jd, jq), plant.reactivePower(), "u[2]*u[3]+u[1]*u[4]");
            recorded("PPV", List.of(hvd, hvq), plant.voltage(), "SQRT(u[1]*u[1]+u[2]*u[2])");
            String stepped = step == null ? "+0*u[1]" : "+0*u[1]+(" + number(step.deltaPu()) + ")*" + step("t-("
                    + number(NumericalAids.switchingInstant(step.timeSeconds(), settings.timeStepSeconds())) + ")");
            String plantReference = f("HPS", List.of(zero), plant.activePower(), "(" + number(plant.activePower()) + ")" + stepped);
            String speed = f("OM", List.of(n("WD")), omega, "(" + number(omega) + ")+u[1]");
            return EmtpPlantControls.repcA(devices, local -> n("W" + local), model.plantVoltageBranch(), model.plantFrequencyBranch(), hvd, hvq, jd, hiq,
                    speed, omega, new double[] {plant.directVoltage(), plant.quadratureVoltage(), initial.activeCurrent(), -initial.reactiveCurrent()},
                    plant.outputActivePower(), plant.outputReactivePower(), plantReference);
        }

        /**
         * REEC_B's active power order from the plant control's reference {@code pRef}: Dynawo's slew rate limiter - its gap over {@link
         * #SLEW_TIME_CONSTANT_S}, within {@code [DPMin, DPMax]} -, then its lag {@code tPord} frozen during a ride-through ({@code
         * running} 0), then {@code [PMin, PMax]}.
         */
        private String activePowerOrder(Wt4bModel.ElectricalControl reec, String pRef, String running) {
            return activePowerOrder(reec, pRef, running, null, 1.0);
        }

        /** The same, a type 3 turbine's with {@code PFlag} its slew limiter's output times the generator's speed {@code speed} - {@code
         * null} without -, {@code speed0} at the load flow; {@code <id>_PRD} the order before {@code [PMin, PMax]}. */
        private String activePowerOrder(Wt4bModel.ElectricalControl reec, String pRef, String running, String speed, double speed0) {
            double p0 = initial.activePower();
            f("PSE", List.of(pRef, n("PSL")), 0.0, clamp("(u[1]-u[2])/" + number(SLEW_TIME_CONSTANT_S), number(reec.activePowerRateMin()),
                    number(reec.activePowerRateMax())));
            integral("PSL", n("PSE"), p0);
            String tPord = number(reec.activePowerOrderTimeConstant());
            if (speed == null) {
                f("PRN", List.of(running, n("PSL"), n("PRD")), 0.0, "u[1]*(u[2]-u[3])/" + tPord);
            } else {
                // Dynawo's start, as upstream's: the lag's input p0 w0 against its output p0.
                f("PRN", List.of(running, n("PSL"), n("PRD"), speed), (p0 * speed0 - p0) / reec.activePowerOrderTimeConstant(),
                        "u[1]*(u[2]*u[4]-u[3])/" + tPord);
            }
            integral("PRD", n("PRN"), p0);
            return f("PLM", List.of(n("PRD")), Math.min(Math.max(p0, reec.activePowerMin()), reec.activePowerMax()), clamp("u[1]",
                    number(reec.activePowerMin()), number(reec.activePowerMax())));
        }

        /** The active power order: a type 3 turbine's mechanics', the plant control's through REEC_B's slew and lag, or the load flow's. */
        private String order(Wt4bModel.ElectricalControl reec, String[] plantReferences, String zero, String frt, String run) {
            if (model.isTypeThree()) {
                return typeThreeOrder(reec, plantReferences, zero, frt, run);
            }
            if (plantReferences == null) {
                return f("PO", List.of(zero), logic.activePowerOrder(), number(logic.activePowerOrder()) + "+0*u[1]");
            }
            return activePowerOrder(reec, plantReferences[0], run);
        }

        /**
         * A type 3 turbine's active power order, its mechanics' ({@link Wt3Model}, upstream's {@code AtpWt3Writer}): the torque control on
         * the plant control's reference, frozen under REPC_A's {@code Vfrz}, or on the load flow's power, stepped by the run's power step,
         * frozen during a ride-through ({@code frt}); REEC_A's order of its reference; the pitch control, the aerodynamics, the two-mass
         * drive train on the electrical power. The speeds and the pitch recorded ({@code control:<id>_3MWG}, {@code _3MWT}, {@code _3TP}).
         */
        private String typeThreeOrder(Wt4bModel.ElectricalControl reec, String[] plantReferences, String zero, String frt, String running) {
            Wt3Model wt3 = model.typeThree();
            double p0 = initial.activePower();
            String pRef0;
            String freeze;
            if (plantReferences != null) {
                pRef0 = plantReferences[0];
                freeze = n("WRPZ");
            } else {
                String stepped = step == null ? "+0*u[1]" : "+0*u[1]+(" + number(step.deltaPu()) + ")*" + step("t-("
                        + number(NumericalAids.switchingInstant(step.timeSeconds(), settings.timeStepSeconds())) + ")");
                pRef0 = f("3PR0", List.of(zero), p0, "(" + number(p0) + ")" + stepped);
                freeze = frt;
            }
            Wt3Model.TorqueControl tc = wt3.getTorqueControl();
            Wt3Model.PitchControl pc = wt3.getPitchControl();
            Wt3Model.DriveTrain drive = wt3.getDriveTrain();
            Wt3Model.Aerodynamics aero = wt3.getAerodynamics();
            double omega0 = wt3.initialSpeed(p0);
            double theta0 = aero.initialPitch();
            double torque0 = p0 / omega0;
            String wg = n("3MWG");
            String wt = n("3MWT");
            String pe = n("P");

            // WTGQa: the speed reference of the filtered power; the PI on the power (TFlag) or the speed, its integrator within [TeMin,
            // TeMax] and frozen; the reference the generator's speed times its torque.
            String pf = lag("3QPF", pe, p0, tc.powerFilterTimeConstant());
            String wref = lag("3QWR", speedTable(tc.speedReference(), pf, p0, omega0), omega0, tc.speedReferenceTimeConstant());
            String error = tc.powerControl() ? f("3QE", List.of(pRef0, pf, wg), 0.0, "(u[1]-u[2])/u[3]") : f("3QE", List.of(wg, wref), 0.0, "u[1]-u[2]");
            f("3QXR", List.of(error, freeze), 0.0, "(" + number(tc.integralGain()) + ")*u[1]*(1-u[2])");
            String torqueIntegral = limitedIntegral("3QX", n("3QXR"), tc.torqueMin(), tc.torqueMax(), torque0);
            String torque = f("3QT", List.of(torqueIntegral, error), Math.min(Math.max(torque0, tc.torqueMin()), tc.torqueMax()),
                    clamp("u[1]+(" + number(tc.proportionalGain()) + ")*u[2]", number(tc.torqueMin()), number(tc.torqueMax())));
            String pRef = f("3QPR", List.of(wg, torque), p0, "u[1]*u[2]");

            // REEC_A: its slew rate limiter, times the generator's speed with PFlag, through its lag tPord frozen during a ride-through: the
            // order the pitch control reads; then [PMin, PMax].
            String limitedOrder = activePowerOrder(reec, pRef, running, wt3.isSpeedDependentPower() ? wg : null, omega0);
            String order = n("PRD");

            // WTGPa: the power's PI on Pord - Pref and the speed's on wt - wref + Kcc (Pord - Pref), each integrator and output within
            // [ThetaMin, ThetaMax]; their sum through a lag rate limited to [ThetaRMin, ThetaRMax], its output bounded - its integrator not.
            String amin = number(pc.angleMin());
            String amax = number(pc.angleMax());
            String powerError = f("3TPE", List.of(order, pRef), 0.0, "u[1]-u[2]");
            f("3TCR", List.of(powerError), 0.0, "(" + number(pc.powerIntegralGain()) + ")*u[1]");
            String powerIntegral = limitedIntegral("3TC", n("3TCR"), pc.angleMin(), pc.angleMax(), 0.0);
            double powerPitch0 = Math.min(Math.max(0.0, pc.angleMin()), pc.angleMax());
            String powerPitch = f("3TC", List.of(powerIntegral, powerError), powerPitch0, clamp("u[1]+(" + number(pc.powerProportionalGain()) + ")*u[2]",
                    amin, amax));
            String speedError = f("3TWE", List.of(wt, wref, powerError), 0.0, "u[1]-u[2]+(" + number(pc.crossCompensationGain()) + ")*u[3]");
            f("3TWR", List.of(speedError), 0.0, "(" + number(pc.speedIntegralGain()) + ")*u[1]");
            String speedIntegral = limitedIntegral("3TW", n("3TWR"), pc.angleMin(), pc.angleMax(), theta0);
            double speedPitch0 = Math.min(Math.max(theta0, pc.angleMin()), pc.angleMax());
            String speedPitch = f("3TW", List.of(speedIntegral, speedError), speedPitch0, clamp("u[1]+(" + number(pc.speedProportionalGain()) + ")*u[2]",
                    amin, amax));
            double pitch0 = speedPitch0;
            String pitch = recorded("3TP", List.of(n("3TX")), pitch0, clamp("u[1]", amin, amax));
            double pitchRate0 = (speedPitch0 + powerPitch0 - pitch0) / pc.timeConstant();
            f("3TS", List.of(speedPitch, powerPitch, pitch), Math.min(Math.max(pitchRate0, pc.rateMin()), pc.rateMax()), clamp("(u[1]+u[2]-u[3])/"
                    + number(pc.timeConstant()), number(pc.rateMin()), number(pc.rateMax())));
            integral("3TX", n("3TS"), theta0);

            // WTGAa: Pm = Pm0 - Ka theta (theta - theta0), Pm0 the load flow's power.
            String pm = f("3AP", List.of(pitch), p0 - aero.gain() * pitch0 * (pitch0 - theta0), "(" + number(p0) + ")-(" + number(aero.gain())
                    + ")*u[1]*(u[1]-(" + number(theta0) + "))");

            // WTGTa: the two masses' speed deviations and the shaft's twist, from the speed reference at the load flow's power.
            String twist = n("3MPH");
            String dwt = n("3MDT");
            String dwg = n("3MDG");
            String shaft = f("3MSH", List.of(twist, dwt, dwg), torque0, "(" + number(drive.shaftStiffness()) + ")*u[1]+(" + number(drive.shaftDamping())
                    + ")*(u[2]-u[3])");
            f("3DTN", List.of(pm, wt, shaft), 0.0, "(u[1]/u[2]-u[3])/" + number(2.0 * drive.turbineInertia()));
            integral("3MDT", n("3DTN"), 0.0);
            f("3DGN", List.of(shaft, pe, wg), 0.0, "(u[1]-u[2]/u[3])/" + number(2.0 * drive.generatorInertia()));
            integral("3MDG", n("3DGN"), 0.0);
            f("3PHN", List.of(dwt, dwg), 0.0, "u[1]-u[2]");
            integral("3MPH", n("3PHN"), torque0 / drive.shaftStiffness());
            recorded("3MWT", List.of(dwt), omega0, "(" + number(omega0) + ")+u[1]");
            recorded("3MWG", List.of(dwg), omega0, "(" + number(omega0) + ")+u[1]");
            return limitedOrder;
        }

        /** Dynawo's {@code LimitedIntegrator} {@code <id>_<code>X} of {@code rate} from {@code state0}: the rate stopped while the state is
         * at {@code hi} or {@code lo} and pushes it past. */
        private String limitedIntegral(String code, String rate, double lo, double hi, double state0) {
            String state = n(code + "X");
            f(code + "N", List.of(rate, state), 0.0, "u[1]*(1-" + step("u[2]-(" + number(hi) + ")") + "*" + step("u[1]") + "-" + step("(" + number(lo)
                    + ")-u[2]") + "*" + step("-u[1]") + ")");
            return integral(code + "X", n(code + "N"), state0);
        }

        /** The torque control's speed reference of {@code power}: linear between its points, extrapolated from the end segments, as
         * {@link Wt3Model.TorqueControl#speedAt} - the first segment's line plus each knot's change of slope past it. */
        private String speedTable(List<Wt3Model.SpeedPoint> points, String power, double p0, double speed0) {
            List<String> inputs = new ArrayList<>(List.of(power));
            double slope = slope(points, 1);
            StringBuilder expression = new StringBuilder("(" + number(points.getFirst().speed() - slope * points.getFirst().power()) + ")+("
                    + number(slope) + ")*u[1]");
            for (int k = 1; k < points.size() - 1; k++) {
                double change = slope(points, k + 1) - slope(points, k);
                if (change == 0.0) {
                    continue;
                }
                double knot = points.get(k).power();
                inputs.add(f("3QK" + k, List.of(power), Math.max(p0 - knot, 0.0), max("u[1]-(" + number(knot) + ")", "0")));
                expression.append("+(").append(number(change)).append(")*u[").append(inputs.size()).append("]");
            }
            return f("3QSP", inputs, speed0, expression.toString());
        }

        /**
         * A REEC_A PI {@code <id>_<code>} on {@code error}, as upstream's: {@code Kp (e + I)} within {@code [min, max]} - expressions of
         * {@code u[2]...}, {@code bounds} their inputs -, its integral {@code I} rising at {@code running Ki/Kp (e + (y - Kp (e + I)) / (Kp
         * Ni))} from {@code integral0}: frozen through a dip, wound back past its bounds.
         */
        private String pi(String code, String error, double proportionalGain, double integralGain, String min, String max, List<String> bounds,
                          double integral0, String running) {
            List<String> inputs = new ArrayList<>(List.of(n(code + "U")));
            inputs.addAll(bounds);
            String unlimited = f(code + "U", List.of(error, n(code + "I")), proportionalGain * integral0, "(" + number(proportionalGain) + ")*(u[1]+u[2])");
            String y = f(code, inputs, proportionalGain * integral0, clamp("u[1]", min, max));
            f(code + "N", List.of(running, error, y, unlimited), 0.0, "u[1]*(" + number(integralGain / proportionalGain) + ")*(u[2]+(u[3]-u[4])/("
                    + number(proportionalGain * Wt4bLogic.PI_ANTI_WINDUP_NI) + "))");
            integral(code + "I", n(code + "N"), integral0);
            return y;
        }

        /** A voltage-dependent current limit at {@code voltage}: its first point's value, plus each segment's rise up to it - a step, two
         * points at one voltage, rising whole past it. */
        private String table(String code, List<Wt4bModel.CurrentLimitPoint> points, String voltage) {
            List<String> terms = new ArrayList<>();
            for (int k = 1; k < points.size(); k++) {
                Wt4bModel.CurrentLimitPoint low = points.get(k - 1);
                Wt4bModel.CurrentLimitPoint high = points.get(k);
                double rise = high.current() - low.current();
                if (rise == 0.0) {
                    continue;
                }
                String term;
                if (high.voltage() > low.voltage()) {
                    term = "(" + number(rise / (high.voltage() - low.voltage())) + ")*(" + clamp("u[1]", number(low.voltage()), number(high.voltage())) + "-("
                            + number(low.voltage()) + "))";
                } else {
                    term = "(" + number(rise) + ")*" + step("u[1]-(" + number(low.voltage()) + ")");
                }
                terms.add(f(code + k, List.of(voltage), 0.0, term));
            }
            List<String> inputs = terms.isEmpty() ? List.of(voltage) : terms;
            StringBuilder sum = new StringBuilder(number(points.getFirst().current()));
            for (int k = 1; k <= terms.size(); k++) {
                sum.append("+u[").append(k).append("]");
            }
            if (terms.isEmpty()) {
                sum.append("+0*u[1]");
            }
            return f(code, inputs, Wt4bModel.ElectricalControl.limitAt(points, initial.voltage()), sum.toString());
        }
    }

    private static double slope(List<Wt3Model.SpeedPoint> points, int k) {
        Wt3Model.SpeedPoint low = points.get(k - 1);
        Wt3Model.SpeedPoint high = points.get(k);
        return (high.speed() - low.speed()) / (high.power() - low.power());
    }

    private static String min(String a, String b) {
        return "0.5*((" + a + ")+(" + b + ")-ABS((" + a + ")-(" + b + ")))";
    }

    private static String max(String a, String b) {
        return "0.5*((" + a + ")+(" + b + ")+ABS((" + a + ")-(" + b + ")))";
    }

    /** {@code x} within {@code [low, high]}. */
    private static String clamp(String x, String low, String high) {
        return max(min(x, high), low);
    }

    /** An electrical device: its header - part, name, its pins twice, its nodes - and its data line. */
    private static EmtpSynchronousMachines.Device element(String part, String name, List<String> nodes, String data) {
        return new EmtpSynchronousMachines.Device(part, List.of(part + ";" + name + ";" + nodes.size() + ";" + nodes.size() + ";" + String.join(",", nodes) + ",", data));
    }
}
