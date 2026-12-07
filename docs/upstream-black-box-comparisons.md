<!--
Copyright (c) 2026, SuperGrid Institute
All rights reserved. Proprietary and confidential.
-->

# For upstream: black box against white control, on P and Q as drawn

Status: **to pass on to powsybl-simu-EMT** - written down 2026-12-07, upstream at `13489c9b`. Not proposed as a pull request
there: it changes ATP's, Xyce's and Kestrel's solver tests, none of which can be run here. The text below can go as it is into
an issue on JB-H/powsybl-simu-EMT.

Checked meanwhile and nothing left to say: upstream's deblocking tests (ATP, Xyce, Kestrel) already run on the `-transformers`
benches, the old bench's 0.81 pu clamp and -0.15 pu over the first 20 ms put down to the earth path.

---

**Black box vs white control: compare P and Q as drawn, not the white control's lagged measurement**

The black-box comparisons (`XyceBlackBoxTest#assertIslandAlike` and the fault and deblocking ones, likewise in Kestrel) take
the converters' P and Q from `V(P_VSCn)` / `V(Q_VSCn)`: the black box's are unfiltered, the white control's go through its 1 ms
measurement lag. Through a power step, the lag alone moves a 10-20 ms mean - which is what the tolerances then hold, e.g.
1.7e-2 through the out-of-phase reclosing since `6f9178d1`.

Measured in EMTP (powsybl-simu-EMT-plus, `gfm_vsc` / `gfm_converter` 1.4.0, 2026-12-07), comparing each side's instantaneous
terminal P and Q instead - the bus voltages against the converter's currents, as ATP's `JPN`/`JQN` (`1f71cc38`) - which equal
the black box's own P and Q exactly and the white control's unfiltered ones to 1e-9:

| case | lagged white P/Q | instantaneous on both sides |
|---|---|---|
| grid-forming out-of-phase reclosing | 1.13e-2 | 5.2e-4 |
| grid-forming fault's onset, 0.30-0.31 s | 5.8e-2 | 6.4e-4 |
| grid-following protected restart | 2.2e-2 | 2.9e-3 |
| grid-following deep DC fault | 2.8e-2 | 5.1e-3 |

Suggestion: record an instantaneous P and Q per converter in Xyce and Kestrel, as ATP's `JPN`/`JQN`, and compare black box
against white on them (ATP's comparisons can use `JPN`/`JQN` as they are); the island and reclosing tolerances could then drop by
an order of magnitude or more.

Related, in case it shows in ATP: the white control's virtual admittance only matched `gfm_vsc` on the current limit's circle
(`6f9178d1`'s rule) once every reader of its state - the raw rates, the rule and the current reference - read it a step back,
as the DLL's explicit step does. Solved within the step, EMTP's white control drifted 1.8e-2 off the DLL through a fault; stepped
as the DLL, 1.7e-3. Xyce's continuous solution was already within 2.5e-3, so this may only matter for ATP's TACS.

---

In the overlay: `EmtpBlackBoxTest#instantaneous` (#168) and `EmtpGridFormingControls`' one-step-back state (#167).
