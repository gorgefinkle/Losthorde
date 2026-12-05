# Horde locator and materialization (R39)

Dead Streets sends native Minecraft position-waypoint packets to the vanilla Player Locator Bar above the XP bar. Each dot represents one shared horde, never an individual nearby zombie.

## What the dot means

- The dot is a **bearing, not a distance indicator**. Centering it on the bar does not mean the player has reached the horde.
- The waypoint uses the exact same persisted migration anchor as the horde simulation. There is no separately advancing locator coordinate that can run ahead of the group.
- A waypoint is sent only while the anchor is within the configured horizontal range and its migration heading has a meaningful component toward that player.
- The horde anchor advances only when the shared observation guard permits it. The locator therefore cannot move through a watched area while the horde itself is held outside that area.
- The anchor continues to represent the group after its virtual population is fully materialized, while living group members remain.
- Multiple incoming hordes have separate stable UUID-backed dots.
- No dummy entity is spawned, no chunk is force-loaded, and no zombie waypoint-transmit attribute is changed. Player waypoint visibility remains untouched.

## Materialization

A newly created horde still starts at a suitably distant, unobserved location. Its virtual migration advances toward the player's observation boundary. **When an existing horde reaches that arrival boundary and a player is within 1,024 blocks, its queued members are materialized immediately into already-loaded chunks, including chunks the player can see.** The player-visibility restriction is a rule for where new groups are initially placed; it must not keep an existing approaching horde permanently virtual.

Horde materialization has priority over the ordinary shared walker quota. Each member still receives a durable quota reservation, receives the normal quota tag, and releases that reservation on death. The ordinary 3,000-walker cap therefore cannot strand existing horde queues. R38 allows an arrival burst of 64 members per second by default, with up to 16 per eligible loaded chunk. It never generates a chunk just to materialize a horde.

The locator itself does not require any zombie to be loaded. Until arrival, it follows the persisted group migration anchor. At the boundary, physical members are created around that anchor and can move naturally through the observed area.

## Configuration

```yaml
hordes:
  locator:
    enabled: true
    tracking-range-blocks: 1024
```

Set `enabled: false` to remove all horde dots. The tracking range is clamped to 128–8192 blocks. The client's vanilla Locator Bar must be enabled by the world `locatorBar` gamerule and the player's client display setting.

## Implementation and validation

Paper 26.2 does not expose arbitrary position-waypoint creation through the stable Bukkit API. Dead Streets uses the vanilla `ClientboundTrackedWaypointPacket` position TRACK/UPDATE/UNTRACK operations through a cached reflective bridge to Paper's Mojang-mapped packet classes. CI validates packet construction on Paper 26.2, shared-anchor behavior, arrival materialization in visible loaded chunks, priority quota admission, and queue rollback when horde-state persistence fails. A real connected-client gameplay/render test remains separate from those automated checks.
