# Horde waypoints in the vanilla Player Locator Bar (R35)

Dead Streets uses Minecraft Java's built-in XP Player Locator Bar for horde direction. It does not create a BossBar, action-bar string, compass ribbon, or custom client HUD.

## How it works

Each active horde selects one of its existing physical zombie members as the waypoint transmitter. The selected entity receives a nonzero `minecraft:waypoint_transmit_range` attribute, which makes it appear in the vanilla locator bar. All other horde zombies keep the default zero transmit range, so a group does not produce a row of dots.

The selected member UUID is saved with the horde record and tagged on the entity. This survives chunk unloads and server restarts. If the designated member dies, Dead Streets promotes another loaded member. The waypoint uses that zombie's actual position, so the dot moves with a real horde member.

The marker is created only once the horde has at least one physical member. Until materialization there is no living entity at the virtual horde anchor to transmit a vanilla waypoint. This preserves the existing virtual-population and safe-materialization rules and does not force-load or generate chunks.

## Configuration

```yaml
hordes:
  locator:
    enabled: true
    transmit-range: 512
```

Set `enabled: false` to disable horde dots. `transmit-range` is clamped to Minecraft's supported attribute range. Player transmit settings are not changed, so players hidden from one another remain hidden.

The world must have Minecraft's vanilla `locatorBar` gamerule enabled for the locator UI to display waypoints. On Java 1.21.6 and later this is the built-in Player Locator Bar, which occupies the XP-bar position when active. See the official [Java Edition 1.21.6 notes](https://www.minecraft.net/en-us/article/minecraft-java-edition-1-21-6) for the locator-bar gamerule and waypoint attributes.
