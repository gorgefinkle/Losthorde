# Losthorde / Dead Streets

Paper 26.2 / Java 25 zombie population and migration plugin with an optional Metropolis population marker integration.

**R07 adds persistent zombie-bite infection.** It remains a test candidate until the bite, Antibiotics, and milk interactions have been exercised on a live Paper server. The existing migrating-horde and Metropolis population systems retain their earlier experimental/opt-in status.

## R07 infection system

- A damaging zombie melee hit can rarely infect a player. Default chances are 1% for ordinary zombies, 1.5% for managed walkers, 2.5% for drowned, 3.5% for husks, 5% for horde zombies and 10% for crawlers.
- Crawler classification supports the Dead Streets PDC marker, scoreboard tags (`crawler`, `deadstreets:crawler`, `deadstreets-crawler`) and custom names containing “crawler”. Integrations can mark a zombie directly with `DeadStreetsPlugin#markCrawlerInfectious(Zombie)`.
- Infection is stored on the player and persists across logout, restart, death and respawn. The poison effect is refreshed while the infection flag remains active; infection does not silently time out.
- The player receives a prominent `YOU ARE INFECTED` title and chat instructions explaining both cures. Returning infected players receive the instructions again.
- Right-click the existing LOSTLootz `Antibiotics` item (legacy `PUMPKIN_SEEDS` with display name “Antibiotics”) or drink a vanilla Milk Bucket to clear the infection.
- Antibiotics are consumed only when they successfully cure an active infection. Attempting to use them while healthy does not consume the item. Milk retains its normal vanilla behavior and clears infection state.
- Chance values are configurable in `infection.chance.*-percent`; poison strength and refresh timing are under `infection.poison`.

## Existing systems retained

- Persistent daylight-immune zombies and 16-block proximity spawners with an initial wave, randomized 30–60-second waves and floating countdown.
- Deterministic per-build Metropolis marker reader, disabled by default pending no-pop-in verification.
- Persistent shared virtual hordes, sound-sensitive movement, loaded/unobserved-chunk activation and colored arrival warnings. **Horde migration remains opt-in and experimental.**

See [R06 status](docs/STATUS_R06.md) for the earlier verified behavior and acceptance gates. Metropolis population activation also remains disabled by default.

## Build and tests

Run `bash test_core.sh` with Java 25. For a Paper 26.2 compile, run `mvn -B -ntp -DskipTests package`. The resulting JAR is `target/DeadStreets_R07.jar`.

The GitHub Actions workflow runs the core harness, compiles the Paper plugin and uploads `DeadStreets_R07.jar` as the `DeadStreets_R07` workflow artifact.

For offline local compilation, use the `build_offline.sh` helper with `PAPER_API_JAR` set to a resolved Paper API JAR and `JAVA_HOME` set to Java 25. The script embeds only compiled plugin code and config, not the API dependency.

Do not install two DeadStreets JAR versions simultaneously. Do not enable experimental migration or Metropolis activation in a valuable world until their separate in-game checks pass.
