<!--
Copyright (c) 2026, SuperGrid Institute
All rights reserved. Proprietary and confidential.
-->

# For upstream: the phase reactors' losses in load flow 2

Status: **to pass on to powsybl-simu-EMT** - written down 2026-12-07, upstream at `13489c9b`. The background, and what was ruled
out before the intermediate network existed, is in [converter-losses-in-load-flow.md](converter-losses-in-load-flow.md). The text
below can go as it is into an issue on JB-H/powsybl-simu-EMT.

---

**Give load flow 2 the phase reactors' losses, as a completion of the intermediate network**

Every backend starts an averaged converter (VSC or MMC) behind its phase reactor `R + jX` (`AveragedConverterModel`), which
loses `R |i|^2 = R (P^2 + Q^2) / V^2` at its AC terminal. The load flow knows nothing of it: a `P_PCC` or `DC_DROOP` converter
still holds its own power, but each DC grid's `V_DC` converter ends an EMT run delivering the load flow's power plus every phase
reactor's loss on that grid - 4.3e-3 to 5.4e-3 of its rating on the network studies (CIGRE B4's CBA1 5.4e-3 in PSCAD
Professional, 2026-11-27). `DcLossBalance` (`cbd50a7c`) corrects what the tests expect; the start itself stays off.

The intermediate network (`EmtIntermediateNetwork`, `ConverterTransformerCompletion`) now has what this needs: a completion
applied before load flow 2, load flow 2 held to load flow 1 at each point of connection, the `V_DC` converter's active power
left free to follow the losses added (`Correspondence#activePowerHeld`), `Completion#refine` re-running load flow 2 while a
setpoint hangs on its result, and everything taken off again once the export is written.

Proposal: a `PhaseReactorLossCompletion`.

- `appliesTo`: a network with an averaged converter whose phase reactor has a resistance.
- `apply`: each such converter's `IdleLoss` (MW, which OpenLoadFlow's AC/DC balance already takes,
  `P_AC + I_dc U_dc = idle + ...`) set to its reactor's `R (P^2 + Q^2) / V^2` at load flow 1's terminal state; a correspondence
  per converter, standing at its own terminal, its active power held but at a `V_DC` converter.
- `refine`: the same loss recomputed on load flow 2's result, moved if it changed beyond a tolerance - it depends on the current,
  so two or three of `LOAD_FLOW_PASSES` should settle it.
- `revert`: each `IdleLoss` back to 0.

Why not the phase reactor as a branch, as the described transformer is: the converter would move to an internal node, its
EMF's, where its EMT controls - which measure the point of connection's voltage and the current through the reactor - would
read the wrong voltage; and every backend would write the reactor twice, as a branch and in its averaged model, unless each
learned to skip it. The idle loss changes no topology and nothing the writers write.

What else moves:

- `EmtSupportedModels` refuses a converter with losses (`getIdleLoss() != 0`, ...): it should go on refusing the losses a user
  gives, not the completion's - checked on the input network, or knowing the completion's values.
- Load flow 2 moves the `V_DC` converters' active power and the DC voltages, by 0.1 to 0.5% on the studies; every other
  converter's P, Q and V at its point of connection are load flow 1's by construction. `AveragedVscInitialState`'s DC side would
  then start balanced: its EMF's power is the terminal's less `R |i|^2`, which is what load flow 2's DC current now carries.
- ATP's, Xyce's and Kestrel's comparisons and tables that read a `V_DC` converter's power or a DC voltage would have to be rerun;
  `DcLossBalance` could then go, or stay as a check that the loss takers are on the load flow.

What the overlay (powsybl-simu-EMT-plus) can check once it is installed: EMTP and PSCAD Professional on the network studies and
the example coverage - each `V_DC` converter on load flow 2's power within its usual 2e-4 pu, rather than on `DcLossBalance`'s.

---
