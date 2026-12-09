/**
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
 * InterOPERA's five terminals ({@code interopera-5t}) in EMTP, its cables distributed lines (upstream's {@code bergeronDcLineModel}).
 * Each conductor of each cable one lumped pi, cable #5's 800 km had a resonance near its half-wave, {@code 1 / (2 tau)} = 110 Hz, which
 * AC/DC #4's control fed into an undamped mode - grown from noise to a limit cycle of 0.062 pu on C4N's DC voltage by 1.5 s, in PSCAD
 * Professional alike (2026-12-09). Split in two pi sections or more, or as travelling waves, the mode was gone, the two alike.
 *
 * <p>Tagged {@code emtp}: run with {@code mvn test -Pemtp}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("emtp")
class EmtpInterOperaFiveTerminalTest {

    private static final double FREQUENCY = 50.0;
    private static final double TIME_STEP = 20.0e-6;
    private static final double STEP = 0.3;
    private static final double RUN_END = 1.0;
    /** The mode's frequency, Hz, with the cables lumped. */
    private static final double MODE_HZ = 110.08;

    /**
     * C4N's power reference stepped by 0.05 pu at 0.3 s: its DC voltage's 110 Hz component 0.45 s on, over 27 of its periods, below 1e-5
     * pu - where, lumped, it had grown to 1.5e-3. Run 2026-12-09: 8.2e-8 pu at the rule's proportional gain 0.7572, 3.0e-8 at upstream's
     * 0.28 ({@code f86ccd4b}), the step's own response, 66 to 80 Hz, gone within 0.15 s.
     */
    @Test
    void aPowerStepAtTheFarEndOfTheLongestCableDiesAway() {
        Network network = EmtExtensionsXmlReader.readNetwork(ExampleNetworks.resource("/interopera-5t.xiidm"),
                ExampleNetworks.resource("/interopera-5t-extensions.xml"));
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());

        EmtpOutput output = EmtpRunner.run(EmtpNetlistWriter.write(network, Path.of("target", "emtp", "interopera-5t-power-step"),
                new EmtpSimulationSettings(TIME_STEP, RUN_END, FREQUENCY), List.of(new ConverterPowerStep("C4N", STEP, 0.05))), EmtpSettings.defaults())
                .output();

        double from = STEP + 0.45;
        double mode = output.fundamentalPhasor("control:C4N_VDC", MODE_HZ, from, from + 27 / MODE_HZ).magnitude();
        System.out.printf(Locale.ROOT, "IO5T EMTP C4N VDC at %.2f Hz from %.2f s: %.2e pu%n", MODE_HZ, from, mode);
        assertThat(mode).as("C4N's DC voltage at %s Hz, pu", MODE_HZ).isLessThan(1.0e-5);
    }
}
