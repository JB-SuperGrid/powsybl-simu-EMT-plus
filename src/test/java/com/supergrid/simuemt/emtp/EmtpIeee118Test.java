/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.testresources.BusVoltagesCheck;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * EMTHub's IEEE 118-bus system, upstream's ({@code d6d6038a}), at 60 Hz in EMTP, 20 us: 193 buses, 64 Bergeron lines, 84 transformers, 55
 * regulated and saturated machines, 19 solar parks.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("emtp")
class EmtpIeee118Test {

    static final double FREQUENCY = 60.0;
    static final double TIME_STEP = 20.0e-6;

    /**
     * Every bus on the load flow over the run's last three periods of 0.5 s, as upstream holds ATP, Xyce and Kestrel ({@link
     * BusVoltagesCheck}): within 2e-3 pu and 0.3 degree, angles from B131. Kept in {@code target/emtp/ieee118}.
     *
     * <p>Run 2026-12-24, 30 s: within 1.04e-3 pu (B38) and 0.158 degree (B189) - ATP's 1.04e-3 pu and 0.08 degree, Xyce's 1.25e-3 and
     * 0.15, Kestrel's 1.11e-3 and 0.19; PSCAD Professional's 9.75e-4 and 0.096 ({@code PscadProIeee118Test}). The models' difference
     * from the load flow, upstream's: the long lines distributed, the transformers' magnetizing branch mid-T.
     *
     * <p>EMTHub's fault (upstream's {@code 70c5ca74}, phase C of B26 from 0.15 to 0.35 s) is not compared here: PSCAD can run it
     * neither from its steady state - its snapshot holds no solar park, set by its controls at every step - nor from rest - the fault
     * refused while a transformer with no resistance, T_8_5_1, has nothing bounding its DC offset.
     */
    @Test
    void holdsItsLoadFlowOperatingPoint() throws IOException {
        Network network = bench();
        Path directory = Files.createDirectories(Path.of("target", "emtp", "ieee118"));
        EmtNetworkPreprocessor.intermediateNetworkScope(LocalComputationManager.getDefault()).write(network, directory, intermediate -> {
            EmtpOutput output = EmtpRunner.run(EmtpNetlists.write(intermediate.network(), directory, new EmtpSimulationSettings(TIME_STEP, 0.5, FREQUENCY)),
                    settings()).output();
            BusVoltagesCheck.check(intermediate.network(), output, bus -> EmtpNetlistWriter.voltageScope(bus, 'A'), "B131", 0.5, FREQUENCY, 2.0e-3, 0.3);
            return null;
        });
    }

    static Network bench() {
        Network network = ExampleNetworks.readVscBench("ieee118", EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }

    /** A large network: half an hour at most. */
    static EmtpSettings settings() {
        EmtpSettings defaults = EmtpSettings.defaults();
        return new EmtpSettings(defaults.emtpopt(), defaults.stateFile(), Duration.ofMinutes(30));
    }
}
