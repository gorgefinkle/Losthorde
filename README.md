# Losthorde / Dead Streets

Paper 26.2 / Java 25 zombie population and migration plugin.

## R07 infection system

- A damaging zombie melee hit can rarely infect a player. Default chances are 1% for ordinary zombies, 1.5% for managed walkers, 2.5% for drowned, 3.5% for husks, 5% for horde zombies and 10% for crawlers.
- Crawler classification supports the Dead Streets PDC marker, scoreboard tags (`crawler`, `deadstreets:crawler`, `deadstreets-crawler`) and custom names containing “crawler”. Integrations can mark a zombie directly with `DeadStreetsPlugin#markCrawlerInfectious(Zombie)`.
- Infection is stored on the player and persists across logout, restart, death and respawn. The poison effect is refreshed while the infection flag remains active.
- The player is clearly notified with an infection title and chat instructions. They can cure it by right-clicking the existing LOSTLootz `Antibiotics` item (legacy `PUMPKIN_SEEDS` with display name “Antibiotics”) or by drinking a vanilla Milk Bucket.
- Antibiotics are consumed only when they successfully cure an active infection. Attempting to use them while healthy does not consume the item. Milk retains its normal vanilla behavior and clears infection state.
- Chance values are configurable in `infection.chance.*-percent`; poison strength and refresh timing are under `infection.poison`.

## Existing R06 systems

Persistent zombie-spawner waves, quota-managed walkers, experimental migrating hordes and optional Metropolis population flags remain in place. Horde migration and Metropolis population activation remain opt-in as configured.

## Build and tests

Build with Java 25 and Maven: `mvn -DskipTests package`. The resulting artifact is `target/DeadStreets_R07.jar`.

Run the pure-Java regression harness with `./test_core.sh`.
