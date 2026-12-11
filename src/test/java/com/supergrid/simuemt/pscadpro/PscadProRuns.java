/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.pscadpro;

import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.powsybl.simuemt.pscad.PscadSimulationSettings;
import com.supergrid.simuemt.IntermediateNetworks;

import java.nio.file.Path;
import java.util.List;

/**
 * {@link PscadProSimulation}'s runs as the pipeline writes them, from the network's intermediate network ({@link
 * IntermediateNetworks}): the whole run, template and restart alike, from the same load flow 2.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
public final class PscadProRuns {

    private PscadProRuns() {
    }

    /** {@link PscadProSimulation#run} from {@code network}'s intermediate network. */
    public static PscadProSimulation.PscadProRun run(Network network, Path workDir, PscadSimulationSettings settings,
                                                     List<? extends EmtEvent> events, PscadProSettings pro) {
        return IntermediateNetworks.written(network, workDir, intermediate -> PscadProSimulation.run(intermediate, workDir, settings, events, pro));
    }

    /** {@link PscadProSimulation#runFromSteadyState} from {@code network}'s intermediate network. */
    public static PscadProSimulation.PscadProRun runFromSteadyState(Network network, Path workDir, PscadSimulationSettings settings,
                                                                    List<? extends EmtEvent> events, PscadProSettings pro) {
        return IntermediateNetworks.written(network, workDir,
                intermediate -> PscadProSimulation.runFromSteadyState(intermediate, workDir, settings, events, pro));
    }
}
