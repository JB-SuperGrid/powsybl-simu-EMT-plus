/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.ConverterPowerStep;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * InterOPERA's three terminals ({@code interopera-3t}) in EMTP: its DC side's lightly damped mode, some 110 Hz, its onshore droop
 * stations at the end of cables #2 and #4's 350 km - InterOPERA 5T's own, which one lumped pi of its 800 km cable #5 turned undamped
 * ({@link EmtpInterOperaFiveTerminalTest}).
 *
 * <p>Swept 2026-12-09 on the four onshore stations' power-loop proportional gain, a 0.05 pu step on CNWN's power reference at 0.3 s,
 * the mode's decay {@code sigma} fitted over five 0.1 s windows of CNWN's DC voltage from 0.12 s after the step:
 * <pre>
 *   Kp       cables lumped (upstream's)     as Bergeron lines
 *   0.8935   109.5 Hz  8.59 /s  1.25 %      108.5 Hz  9.07 /s  1.33 %   the rule's, upstream's
 *   1.2      109.5 Hz  6.58 /s  0.96 %      108.0 Hz  6.99 /s  1.03 %
 *   1.5      110.0 Hz  4.81 /s  0.70 %      107.5 Hz  5.11 /s  0.76 %
 *   2.0      110.5 Hz  2.44 /s  0.35 %      107.0 Hz  2.44 /s  0.36 %
 *   2.5      110.5 Hz  0.55 /s  0.08 %      106.5 Hz  0.24 /s  0.04 %
 *   3.0      110.5 Hz -1.05 /s -0.15 %      106.5 Hz -1.57 /s -0.23 %
 * </pre>
 * Undamped from about 2.6 either way: a margin of 2.9 times the rule's gain, the lumped pi of 350 km no artefact - the light damping,
 * 1.3 % at the rule's gain, the controls'.
 *
 * <p>Tagged {@code emtp}: run with {@code mvn test -Pemtp}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("emtp")
class EmtpInterOperaThreeTerminalTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    private static final double STEP = 0.3;
    private static final double RUN_END = 1.0;
    private static final String SCOPE = "control:CNWN_VDC";

    /** At upstream's gains, the mode between 100 and 120 Hz, decaying at 6 to 12 /s - 8.59 /s, 109.5 Hz on 2026-12-09. */
    @Test
    void theDcModeAtTheEndOfTheLongCablesDecays() {
        Network network = EmtExtensionsXmlReader.readNetwork(ExampleNetworks.resource("/interopera-3t.xiidm"),
                ExampleNetworks.resource("/interopera-3t-extensions.xml"));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());

        EmtpOutput output = EmtpRunner.run(EmtpNetlistWriter.write(network, Path.of("target", "emtp", "interopera-3t-power-step"),
                new EmtpSimulationSettings(TIME_STEP, RUN_END, FREQUENCY), List.of(new ConverterPowerStep("CNWN", STEP, 0.05))), EmtpSettings.defaults())
                .output();

        double from = STEP + 0.12;
        double frequency = 60.0;
        double strongest = 0.0;
        for (double f = 60.0; f <= 300.0; f += 0.5) {
            double magnitude = magnitude(output, f, from);
            if (magnitude > strongest) {
                strongest = magnitude;
                frequency = f;
            }
        }
        double[] t = new double[5];
        double[] lnA = new double[5];
        for (int k = 0; k < t.length; k++) {
            t[k] = from + 0.1 * k;
            lnA[k] = Math.log(magnitude(output, frequency, t[k]));
        }
        double sigma = -slope(t, lnA);
        System.out.printf(Locale.ROOT, "IO3T EMTP CNWN VDC mode %.1f Hz, sigma %.2f /s%n", frequency, sigma);
        assertThat(frequency).as("the mode, Hz").isBetween(100.0, 120.0);
        assertThat(sigma).as("its decay, 1/s").isBetween(6.0, 12.0);
    }

    /** The component at {@code f} over a whole number of its periods, some 0.1 s from {@code from}. */
    private static double magnitude(EmtpOutput output, double f, double from) {
        int periods = (int) Math.max(1, Math.round(0.1 * f));
        return output.fundamentalPhasor(SCOPE, f, from, from + periods / f).magnitude();
    }

    private static double slope(double[] x, double[] y) {
        double mx = 0.0;
        double my = 0.0;
        for (int i = 0; i < x.length; i++) {
            mx += x[i] / x.length;
            my += y[i] / y.length;
        }
        double num = 0.0;
        double den = 0.0;
        for (int i = 0; i < x.length; i++) {
            num += (x[i] - mx) * (y[i] - my);
            den += (x[i] - mx) * (x[i] - mx);
        }
        return num / den;
    }
}
