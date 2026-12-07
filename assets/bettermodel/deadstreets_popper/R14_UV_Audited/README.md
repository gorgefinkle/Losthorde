# Dead Streets Popper — R14 UV-audited candidate

This directory contains the current R14 candidate uploaded for review. It is an asset-only update; it does not change the Dead Streets gameplay JAR.

- [Editable Blockbench model](deadstreets_popper.bbmodel)
- [UV audit report](UV_AUDIT_REPORT.txt)
- [Per-face UV ledger](UV_FACE_AUDIT.csv)

The model is 31 native cubes with the vanilla Minecraft Java 26.2 zombie skin embedded. The audit ledger covers all 186 cube faces.

Important: R14 is a checkpoint, not a claim of visual approval. It passed basic structural checks (UV bounds, positive area, region assignment and face orientation), but further visual UV correction is still required. In particular, narrow faces and discontinuities at cube joins need a stricter texel-density and continuity review. Do not treat the static audit as proof that the in-game texture is acceptable.

The R14 model retains the existing `deadstreets_popper` identifier and is intended to work with the existing BetterModel bridge. Live BetterModel/Paper loading has not been verified in this update.
