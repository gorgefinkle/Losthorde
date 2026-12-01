# Infected rendering (R33)

Dead Streets uses BetterModel for custom Crawler and Hulk geometry/animation. Both remain textured with the bundled official Minecraft 26.2 adult zombie skin, addressed through the dedicated Dead Streets atlas sprite. The resource pack remains a source in the single ResourcePackManager merge together with QualityArmory and MTVehicles.

## R33 model corrections

- Crawler arms are rotated into a forward-reaching prone pose; the previous upright arm swing made them point backward after the body was rotated horizontal.
- Crawler and Hulk feet are child bones of their corresponding animated leg bones. There is no independent foot cycle to drift out of sync.
- The left-side limb faces use the same known-good zombie atlas panels as their matching right-side limbs, with a tiny UV offset so the pack injector can still audit every model part independently.
- Hulk proportions have been rebuilt around a broad torso, oversized shoulders, heavier forearms, fists, thicker legs and larger boots. Its walk cycle is slower and more weighted; it is not simply a scaled-up runner.

The server-side tests validate model structure, UV signatures, the forward crawler arm rotations, the broad Hulk silhouette and the foot-bone hierarchy. They do not prove a successful real-client render; a Minecraft client test remains necessary.

## Infected models

- Runner: native zombie presentation with increased movement speed.
- Popper: native zombie presentation with slow movement and the death burst/crawler release gameplay.
- Crawler: custom horizontal body and forward-reaching looping crawl animation, with native gameplay hitbox retained.
- Hulk: broad, heavy custom body and weighted walk animation, retaining its approximately three-block gameplay scale.

BetterModel remains optional. If it is absent or disabled, infected retain their native zombie fallback appearance and gameplay.
