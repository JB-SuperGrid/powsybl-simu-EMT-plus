/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.pscadpro;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.preprocessing.EmtExtensionsXmlReader;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.pscad.PscadCircuit;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.testresources.BusVoltagesCheck;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * EMTHub's IEEE 118-bus system, upstream's ({@code d6d6038a}), at 60 Hz in PSCAD Professional - past PSCAD Free's 15 nodes, the run
 * upstream asks of this repository.
 *
 * <p>Tagged {@code pscad}: run with {@code mvn test -Ppscad}.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("pscad")
class PscadProIeee118Test {

    static final double FREQUENCY = 60.0;
    static final double TIME_STEP = 20.0e-6;
    static final PscadProSettings PRO = PscadProSettings.defaults().withTimeout(Duration.ofMinutes(60));

    /**
     * Upstream's case, event none, from rest at 20 us: every bus on the load flow over the last three periods of 0.5 s, within 2e-3 pu
     * and 0.3 degree, angles from B131 ({@link BusVoltagesCheck}), as upstream holds ATP, Xyce and Kestrel. Drawn on the page upstream's
     * {@code pscad-ieee118-page} gives it, its machines' rows apart. Kept in {@code target/pscad/ieee118}.
     *
     * <p>Run 2026-12-24, 8 min: within 9.75e-4 pu (B38) and 0.096 degree (B184) - ATP's 1.04e-3 pu and 0.08 degree, EMTP's 1.04e-3 and
     * 0.158 ({@code EmtpIeee118Test}).
     */
    @Test
    void holdsItsLoadFlowOperatingPoint() throws java.io.IOException {
        Path tempDir = java.nio.file.Files.createDirectories(Path.of("target", "pscad", "ieee118"));
        Network network = bench();
        PscadProSimulation.PscadProRun run = PscadProRuns.run(network, tempDir,
                new PscadSimulationSettings(TIME_STEP, 0.5, FREQUENCY, PscadEdition.PROFESSIONAL), List.of(), PRO);
        PscadCircuit circuit = run.project().circuit();
        BusVoltagesCheck.check(network, run.output(), bus -> circuit.voltageChannel(bus, 'A'), "B131", 0.5, FREQUENCY, 2.0e-3, 0.3);
    }

    static Network bench() {
        Network network = ExampleNetworks.readVscBench("ieee118", EmtExtensionsXmlReader::readNetwork);
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }
}
