/*
 * Copyright (c) 2026, SuperGrid Institute
 * All rights reserved. Proprietary and confidential.
 */
package com.supergrid.simuemt.emtp;

import com.powsybl.iidm.network.Connectable;
import com.powsybl.iidm.network.TwoWindingsTransformer;
import com.powsybl.simuemt.extensions.circuit.TransformerWindings;
import com.powsybl.simuemt.extensions.transformer.TransformerSaturation;
import com.powsybl.simuemt.extensions.transformer.TransformerSaturationCurve;

import java.util.ArrayList;
import java.util.List;

/**
 * A transformer's saturable core ({@link TransformerSaturation}, upstream's since its {@code 3f8bfe36}) as EMTP's non-linear inductance
 * ({@code _Lnonl}): per phase, in place of the linear magnetizing inductance, from the middle of the T to earth - where the writer hangs
 * the magnetizing branch, and where upstream's PSCAD writer saturates EMTDC's classical unit ({@code 9c80dbe9}) -, its piecewise-linear
 * current-flux characteristic EMTDC's {@code TSAT21} curve ({@link TransformerSaturationCurve}) sampled, the core's whole current, the
 * linear branch's with the saturation's. Its magnetizing current at rated voltage the linear branch's the writer would hang, IIDM's
 * {@code |b|}; flux and current on winding 1's base: {@code sqrt(2) V1 / (sqrt(3) omega)} and {@code sqrt(2) S / (sqrt(3) V1)}.
 * Connected in the steady state on its first segment's slope, the unsaturated core's; no hysteresis, as upstream's.
 *
 * <p>The samples: every 0.05 pu of flux up to 0.8, every 0.01 pu through the knee up to 2.5 - the curve's slope there up to ten
 * times the air core's -, every 0.1 pu up to 4, then 6 and 10 pu, EMTP extending the last segment, the air core's slope by then;
 * the same mirrored. Written for a two-winding transformer star-earthed on both sides with no phase tap changer; the others refused
 * by name, as upstream's backends refuse what they do not write.
 *
 * @author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
 */
final class EmtpTransformerSaturations {

    /** The flux samples, pu, positive half. */
    static final double[] FLUX_SAMPLES = fluxSamples();

    private EmtpTransformerSaturations() {
    }

    /** Whether the writer writes {@code connectable}'s saturable core: a two-winding transformer with neither winding connections nor
     * a phase tap changer. */
    static boolean written(Connectable<?> connectable) {
        return connectable instanceof TwoWindingsTransformer transformer && TransformerWindings.of(transformer) == null
                && transformer.getOptionalPhaseTapChanger().isEmpty();
    }

    /** {@code transformer}'s core curve, {@code magnetizingSusceptance} its linear magnetizing branch's on winding 1, S, its rating
     * {@code ratedS} MVA at {@code ratedU1} kV. */
    static TransformerSaturationCurve curve(TwoWindingsTransformer transformer, double magnetizingSusceptance) {
        double magnetizingCurrent = magnetizingSusceptance * transformer.getRatedU1() * transformer.getRatedU1() / transformer.getRatedS();
        return transformer.getExtension(TransformerSaturation.class).curve(magnetizingCurrent);
    }

    /** The {@code _Lnonl} data lines of {@code transformer}'s core, on {@code omega}: the initialisation line, scopes of its current and
     * flux, then the current-flux pairs, A and Wb. */
    static List<String> data(TwoWindingsTransformer transformer, double magnetizingSusceptance, double omega) {
        TransformerSaturationCurve curve = curve(transformer, magnetizingSusceptance);
        double fluxBase = Math.sqrt(2.0) * transformer.getRatedU1() * 1.0e3 / (Math.sqrt(3.0) * omega);
        double currentBase = Math.sqrt(2.0) * transformer.getRatedS() * 1.0e6 / (Math.sqrt(3.0) * transformer.getRatedU1() * 1.0e3);
        List<String> lines = new ArrayList<>();
        lines.add("1,0,1e-08,,?i,,?f,");
        for (int k = FLUX_SAMPLES.length - 1; k >= 0; k--) {
            lines.add(pair(-curve.current(FLUX_SAMPLES[k]) * currentBase, -FLUX_SAMPLES[k] * fluxBase));
        }
        lines.add("0 0");
        for (double flux : FLUX_SAMPLES) {
            lines.add(pair(curve.current(flux) * currentBase, flux * fluxBase));
        }
        return lines;
    }

    private static String pair(double current, double flux) {
        return EmtpNetlistWriter.number(current) + " " + EmtpNetlistWriter.number(flux);
    }

    private static double[] fluxSamples() {
        List<Double> samples = new ArrayList<>();
        for (int k = 1; k <= 16; k++) {
            samples.add(0.05 * k);
        }
        for (int k = 81; k <= 250; k++) {
            samples.add(0.01 * k);
        }
        for (int k = 26; k <= 40; k++) {
            samples.add(0.1 * k);
        }
        samples.add(6.0);
        samples.add(10.0);
        return samples.stream().mapToDouble(Double::doubleValue).toArray();
    }
}
