# Infected rendering (R41)

Dead Streets uses BetterModel for custom Crawler and Hulk geometry/animation. Both remain textured with the bundled official Minecraft 26.2 adult zombie skin, addressed through the dedicated Dead Streets atlas sprite. The resource pack remains a source in the single ResourcePackManager merge together with QualityArmory and MTVehicles.

## R41 anatomy, animation and limb symmetry corrections

- Crawler and Hulk left-side arms, hands, forearms, fists, legs, and boots are rebuilt by mirroring the matching right-side geometry. Paired dimensions, pivots, and face layouts are exact matches.
- Hulk's head is tucked into a forward hunch; the chest is broader than the abdomen, the forearms and fists are heavier, and the legs are shorter and thicker.
- Hulk shoulder caps are children of the arm bones, so they follow the arm gait instead of separating from the upper arms.
- Hulk model bounds were fitted against the heavy-walk animation at its maximum vertical extent; at the configured 1.53846 scale the animated visual height is three blocks.
- Each left/right pair now uses identical per-face UV coordinates and the same texture source. The former 0.25-pixel left-side UV offsets have been removed; they were only a workaround for the old UV-based pack-part identity matcher.
- R39's stable BetterModel item identities make those UV offsets unnecessary. Part identity is carried by the item names instead of subtly shifting the skin mapping.
- The heavy-walk cycle uses a contralateral gait: each arm swings opposite the leg on the same side, with mirrored left/right keyframes and a 14-degree arm-swing limit. Geometry and texture symmetry do not mean both limbs should animate in lockstep.
- R41/R42 currently author one Hulk clip, `heavy_walk`; separate idle and attack clips are not yet present. The manager currently attaches `heavy_walk` when the Hulk is prepared.
- Crawler foot bones remain children of their corresponding animated leg bones; Hulk feet continue to inherit their leg motion.

The build verifies mirrored bounds, mirrored pivots, identical UVs on all six faces, and matching texture indices for every paired limb. These data checks do not prove a successful real-client render; an in-game Minecraft client check remains necessary.

## Infected models

- Runner: native zombie presentation with increased movement speed.
- Popper: native zombie presentation with slow movement and the death burst/crawler release gameplay.
- Crawler: custom horizontal body and forward-reaching looping crawl animation, with native gameplay hitbox retained.
- Hulk: broad, heavy custom body and weighted walk animation, retaining its approximately three-block gameplay scale.

BetterModel remains optional. If it is absent or disabled, infected retain their native zombie fallback appearance and gameplay.
