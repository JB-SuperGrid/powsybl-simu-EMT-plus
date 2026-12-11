/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt;

import com.powsybl.computation.local.LocalComputationManager;
import com.powsybl.iidm.network.Network;
import com.powsybl.simuemt.preprocessing.EmtNetworkPreprocessor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;

/**
 * A network written as upstream's pipeline writes it, from its intermediate network ({@link
 * EmtNetworkPreprocessor#intermediateNetworkScope}): the network itself when nothing is to complete, load flow 2's state otherwise -
 * every backend starting from the same load flow. Upstream's writers refuse a network whose converters the intermediate network
 * completes, written from load flow 1's state (upstream {@code 697310e4}).
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
public final class IntermediateNetworks {

    private IntermediateNetworks() {
    }

    /** What {@code export} writes, or runs, from {@code network}'s intermediate network, its trace left in {@code directory}: the
     * intermediate network lives only while {@code export} runs. */
    public static <R> R written(Network network, Path directory, Function<Network, R> export) {
        try {
            return EmtNetworkPreprocessor.intermediateNetworkScope(LocalComputationManager.getDefault())
                    .write(network, Files.createDirectories(directory), intermediate -> export.apply(intermediate.network()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
