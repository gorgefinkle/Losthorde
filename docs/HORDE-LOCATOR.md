# Virtual horde waypoints in the vanilla Player Locator Bar (R36)

Dead Streets sends the native Minecraft position-waypoint packet to the vanilla XP Player Locator Bar. Horde dots represent the shared horde migration state; they are not attached to individual zombies.

## Behavior

- Every active horde has one stable UUID-backed waypoint.
- Its position is the horde's persisted virtual lead coordinate. That coordinate advances with the group's migration heading and is saved in the horde state.
- A dot is sent only while the virtual horde lead is within range **and moving toward that player**. Groups travelling sideways or away are not advertised as approaching hordes.
- The server sends a native waypoint TRACK packet when an approaching horde enters range, UPDATE packets as its virtual lead moves, and UNTRACK when it stops approaching, leaves range, or ends.
- Multiple approaching hordes appear as separate vanilla locator dots.
- The waypoint continues to exist when the horde is entirely virtual, when all its zombies are in unloaded chunks, and after the group has no pending virtual members.
- No dummy entity is spawned, no chunk is force-loaded, and no zombie's waypoint transmit attribute is modified.
- Player waypoint transmission/visibility is untouched. This feature does not reveal other players.

The waypoint is sent only to players in the same world and within the configured horizontal tracking range. A dot is offered only when the horde's migration heading has a meaningful component toward that player. Its Y coordinate is aligned to the viewing player's current block height so the bar communicates horizontal approach direction without a misleading vertical indicator.

## Configuration

```yaml
hordes:
  locator:
    enabled: true
    tracking-range-blocks: 1024
```

Set `enabled: false` to remove all horde dots. The tracking range is clamped to 128–8192 blocks. The client's vanilla Locator Bar must be enabled by the world `locatorBar` gamerule and the player's client display setting.

## Implementation

Paper 26.2 does not expose arbitrary position-waypoint creation through the stable Bukkit API. Dead Streets uses the vanilla `ClientboundTrackedWaypointPacket` position TRACK/UPDATE/UNTRACK operations through a cached reflective bridge to Paper's Mojang-mapped packet classes. Startup smoke tests construct all three packet forms on the actual Paper 26.2 runtime before the release can pass CI.
