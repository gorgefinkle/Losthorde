# Dead Streets R10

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

## Existing systems retained

- Persistent daylight-immune zombies and proximity spawners with randomized waves and floating countdown.
- Deterministic per-build Metropolis marker reader, disabled by default pending no-pop-in verification.
- Persistent shared virtual hordes, sound-sensitive movement, loaded/unobserved-chunk activation, and colored arrival warnings. Horde migration remains opt-in and experimental.

## Build and tests

Run `bash test_core.sh` with Java 25. For a Paper 26.2 compile, run `mvn -B -ntp -DskipTests package`. The resulting JAR is `target/DeadStreets_R10.jar`.

The GitHub Actions workflow runs the core harness, compiles the Paper plugin, and uploads `DeadStreets_R10.jar` as the `DeadStreets_R10` workflow artifact.

For offline local compilation, use `build_offline.sh` with `PAPER_API_JAR` set to a resolved Paper API JAR and `JAVA_HOME` set to Java 25. The script embeds only compiled plugin code and config, not the API dependency.

Do not install two DeadStreets JAR versions simultaneously. Do not enable experimental migration or Metropolis activation in a valuable world until their separate in-game checks pass.
