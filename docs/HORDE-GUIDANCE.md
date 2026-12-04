# Horde guidance BossBar (R34)

Dead Streets now gives each player a single persistent guidance BossBar for the nearest active horde in their current world.

## What players see

- A compass ribbon with eight sectors relative to the player's facing: front, front-left, left, back-left, back, back-right, right and front-right. The active sector is highlighted.
- A 20-segment range bar. It is empty at the outer tracking limit and fills as the horde approaches.
- Rounded distance in blocks, current shared horde population and estimated travel time.
- A danger color derived from the horde's population and temperament: green, yellow, pink or red.

The target position uses the closer of the shared virtual horde anchor or a live physical horde member. If several groups are nearby, the bar follows the nearest one. It keeps the current group unless another group is more than the configured hysteresis distance closer, avoiding rapid target switching.

## Configuration

```yaml
hordes:
  guidance-range: 512
  guidance-switch-hysteresis-blocks: 40
```

The range is bounded to 128–2048 blocks; the default is 512. Set a larger value to show distant groups earlier, or a smaller value to make the tracker more local. The switch hysteresis is bounded to 0–128 blocks.

The bar is per-player and is removed on disconnect, when the player changes to a world without a tracked group, when no active horde is in range, and on plugin shutdown. It replaces the one-off full-screen horde title; the alert sound remains optional. It does not use the action bar or take over the Blood Moon scoreboard/display.
