# Dead Streets Popper — R15 UV orientation correction

This is the corrected candidate model, branched from the R14 UV-audited checkpoint.

- [Editable Blockbench model](deadstreets_popper.bbmodel)
- [UV orientation audit](UV_AUDIT_REPORT.txt)
- [Per-face signed UV ledger](UV_FACE_AUDIT.csv)

R14 had normalized every UV rectangle to positive width and height. That discarded Blockbench's face-direction orientation for the south, west, up and down cube faces. R15 restores the native signs without changing any atlas region bounds. The report and CSV deliberately preserve signed coordinates so later audits can detect accidental re-normalization.

The model retains the `deadstreets_popper` identifier, vanilla zombie texture bytes, 31 cube elements, existing rig/outliner, and the four existing animation clips. This folder is an asset-only update; no gameplay JAR or plugin code changed.

R15 has passed structural and signed-orientation checks. A live Blockbench visual inspection and BetterModel/Paper load test have not yet been performed.
