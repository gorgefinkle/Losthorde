# Dead Streets R12

Paper 26.2 / Java 25 zombie gameplay, player bite infection, crawler death loot, and optional Metropolis population integration.

## Player infection

- A damaging zombie melee hit makes an independent infection roll on that hit. The system stores infection on the **player**, not on the zombie.
- Default per-hit chances are 1% for ordinary zombies, 1.5% for managed walkers, 2.5% for drowned, 3.5% for husks, and 5% for horde zombies. There is no crawler-specific infection profile.
- Infection is stored on the player and survives logout or server restart while they are alive. **Death clears the infection immediately**, including its stored flag and poison effect; respawning does not restore it.
- The player receives an infection title and chat instructions. Returning infected players receive the instructions again.
- Drinking a vanilla Milk Bucket clears infection. Right-clicking an Antibiotics item also clears it.
- Antibiotics use the existing legacy item signature (`PUMPKIN_SEEDS` named `Antibiotics`). Dead Streets creates and recognizes this item itself; no new LOSTLootz JAR, API, or plugin dependency is required.
- Antibiotics are consumed only when they successfully cure an active infection. Attempting to use them while healthy does not consume the item.
- Chance values are configurable in `infection.chance.*-percent`; poison strength and refresh timing are under `infection.poison`.

## Crawler death loot

Crawler loot is triggered by a crawler's **death**, independently of the player's infection status and independently of the crawler's limb configuration.

- A crawler is identified by the Dead Streets crawler-loot marker, one of the supported crawler scoreboard tags (`crawler`, `deadstreets:crawler`, `deadstreets-crawler`), or a custom name containing `crawler`.
- Integrations can mark a crawler with `DeadStreetsPlugin#markCrawlerForLoot(Zombie)`. This marker is separate from player infection.
- Common scavenged items, medical Antibiotics, and rare finds use independent configurable per-death rolls. Defaults are 55%, 6%, and 1%, respectively.
- All crawler drops are generated from vanilla materials and the legacy Antibiotics item signature. Rare finds do not call into LOSTLootz or require an updated dependency.

## Poppers

- Newly created Dead Streets managed walkers have a configurable **2%** chance to become a Popper. This applies to proximity-spawner, Metropolis population, and physical horde walkers; ordinary natural zombies are not rerolled.
- The Popper is now a dedicated, original Blockbench model with a heavy low-hanging gut, slumped shirt, swollen neck growths, thick hanging arms, and short legs. It takes broad silhouette inspiration from the Left 4 Dead Boomer, without reusing Valve model or texture assets.
- The rig is approximately 2.3 blocks tall before the 1.08 entity scale multiplier. BetterModel hides the vanilla zombie body while the native zombie remains authoritative for AI, health, hitboxes, infection, and death.
- Model animations: `idle` (breathing/tremors), `walk` (heavy alternating gait and delayed belly sway), `attack` (forward lurch and arm swing), and `death` (knees buckle and the body falls forward).
- **The Popper explodes strictly on death.** The death animation plays first when BetterModel and the model asset are available; detonation follows its completion. A safety fallback prevents a missing animation callback from suppressing the death blast.
- Each death attempts exactly one crawler-marked managed zombie and creates a uniformly random 0–4 Cave Spiders. The crawler is eligible for the existing crawler death loot.
- The blast defaults to power 2.5, does not set fire, and does not break blocks. Nearby entities still take explosion damage.
- BetterModel is an optional visual dependency for Dead Streets, but required for the custom model and animations. The R12 JAR compiles against BetterModel Bukkit API 3.8.0 and degrades to the vanilla zombie appearance when BetterModel or the model asset is absent.

### Install the Popper model

1. Install a Paper 26.2-compatible BetterModel 3.8.0 or newer.
2. Extract `DeadStreets_PopperModel_R12.zip` and copy `models/deadstreets_popper.bbmodel` into `plugins/BetterModel/models/`.
3. Keep `popper_texture.png` alongside your editable model source; the PNG is already embedded in the `.bbmodel`.
4. Run `/bettermodel reload` and ensure clients accept BetterModel's generated resource pack.
5. Install Dead Streets R12. No LOSTLootz update is needed.

The model archive includes the editable Blockbench project and a separate texture file.
## Existing systems retained

- Persistent daylight-immune zombies and proximity spawners with randomized waves and floating countdown.
- Deterministic per-build Metropolis marker reader, disabled by default pending no-pop-in verification.
- Persistent shared virtual hordes, sound-sensitive movement, loaded/unobserved-chunk activation, and colored arrival warnings. Horde migration remains opt-in and experimental.

## Build and tests

Run `bash test_core.sh` with Java 25. For a Paper 26.2 compile, run `mvn -B -ntp -DskipTests package`. The resulting JAR is `target/DeadStreets_R12.jar`.

The GitHub Actions workflow runs the core harness, compiles the Paper plugin, and uploads `DeadStreets_R12.jar` as the `DeadStreets_R12` workflow artifact.

For offline local compilation, use `build_offline.sh` with `PAPER_API_JAR` set to a resolved Paper API JAR and `JAVA_HOME` set to Java 25. The script embeds only compiled plugin code and config, not the API dependency.

Do not install two DeadStreets JAR versions simultaneously. Do not enable experimental migration or Metropolis activation in a valuable world until their separate in-game checks pass.
