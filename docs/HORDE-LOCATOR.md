# Horde locator and materialization (R37)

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

Virtual hordes stop their abstract migration before entering the shared player-observation area. To make physical zombies available at that boundary, the prefetch corridor now includes already-generated chunks just behind the horde anchor, on the unobserved side. Materialization still checks both actual chunk viewers and the recent shared observation guard; watched chunks are never spawn locations. Physical zombies then move naturally through the observed area.

The locator itself does not require any zombie to be loaded. When physical members are loaded, the waypoint remains a group-level migration marker rather than switching to a nearby entity.

## Configuration

```yaml
hordes:
  locator:
    enabled: true
    tracking-range-blocks: 1024
```

Set `enabled: false` to remove all horde dots. The tracking range is clamped to 128–8192 blocks. The client's vanilla Locator Bar must be enabled by the world `locatorBar` gamerule and the player's client display setting.

## Implementation and validation

Paper 26.2 does not expose arbitrary position-waypoint creation through the stable Bukkit API. Dead Streets uses the vanilla `ClientboundTrackedWaypointPacket` position TRACK/UPDATE/UNTRACK operations through a cached reflective bridge to Paper's Mojang-mapped packet classes. CI validates packet construction on Paper 26.2, the shared-anchor behavior, the protected-boundary policy, and that materialization prefetch stages chunks behind the anchor. A real connected-client gameplay/render test remains separate from those automated checks.
