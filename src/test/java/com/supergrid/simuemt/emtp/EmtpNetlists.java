/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.extensions.event.EmtEvent;
import com.supergrid.simuemt.IntermediateNetworks;

import java.nio.file.Path;
import java.util.List;

/**
 * {@link EmtpNetlistWriter}'s netlists as the pipeline writes them, from the network's intermediate network ({@link
 * IntermediateNetworks}).
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
public final class EmtpNetlists {

    private EmtpNetlists() {
    }

    public static Path write(Network network, Path directory, EmtpSimulationSettings settings) {
        return write(network, directory, settings, List.of());
    }

    public static Path write(Network network, Path directory, EmtpSimulationSettings settings, List<? extends EmtEvent> events) {
        return IntermediateNetworks.written(network, directory, intermediate -> EmtpNetlistWriter.write(intermediate, directory, settings, events));
    }
}
