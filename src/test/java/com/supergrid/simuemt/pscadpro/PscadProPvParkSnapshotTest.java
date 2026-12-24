/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.pscadpro;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;
import com.powsybl.simuemt.pscad.PscadCircuit;
import com.powsybl.simuemt.pscad.PscadEdition;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.powsybl.simuemt.pscad.PscadSwitching;
import com.powsybl.simuemt.testresources.BusVoltagesCheck;
import com.powsybl.simuemt.testresources.ExampleNetworks;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * A wind turbine and a solar park, whose converters their controls set at every step, started in PSCAD Professional from their
 * steady state: the template brings them onto the load flow, and its snapshot is patched with the network's steady state around
 * the currents they inject there (upstream's {@code pscad-snapshot-pv-parks}).
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
@Tag("pscad")
class PscadProPvParkSnapshotTest {

    static final double FREQUENCY = 50.0;
    static final double STOP = 0.1;
    static final double TIME_STEP = 20.0e-6;

    /**
     * Upstream's wind and PV bench ({@link ExampleNetworks#createWindAndPvNetwork}), no event, restarted from its patched snapshot: every
     * bus on the load flow over the restart's first three periods - from its first output, a step in - as over its last, within 1e-4 pu
     * and 5e-3 degree, angles from B1 ({@link BusVoltagesCheck}). Kept in {@code target/pscad/pv-park-snapshot}.
     *
     * <p>Run 2026-12-24, 1 min: 2.87e-5 pu and 9.8e-4 degree (B3) over the first periods, 2.89e-5 pu and 9.9e-4 degree over the last -
     * steady from its first step. Before, the steady state refused the converters, set by their controls at every step.
     */
    @Test
    void startsOnItsLoadFlowFromThePatchedSnapshot() throws IOException {
        Path workDir = Files.createDirectories(Path.of("target", "pscad", "pv-park-snapshot"));
        Network network = bench();
        PscadSimulationSettings settings = new PscadSimulationSettings(TIME_STEP, STOP, FREQUENCY, PscadEdition.PROFESSIONAL, PscadSwitching.ON_TIME_STEP);
        PscadProSimulation.PscadProRun run = PscadProRuns.runFromSteadyState(network, workDir, settings, List.of(), PscadProSettings.defaults());
        PscadCircuit circuit = run.project().circuit();
        BusVoltagesCheck.check(network, run.output(), bus -> circuit.voltageChannel(bus, 'A'), "B1", 3.0 / FREQUENCY + TIME_STEP, FREQUENCY, 1.0e-4, 5.0e-3);
        BusVoltagesCheck.check(network, run.output(), bus -> circuit.voltageChannel(bus, 'A'), "B1", STOP, FREQUENCY, 1.0e-4, 5.0e-3);
    }

    static Network bench() {
        Network network = ExampleNetworks.createWindAndPvNetwork();
        EmtNetworkPreprocessor.preprocess(network, LocalComputationManager.getDefault());
        return network;
    }
}
