# Infinity Craft – Java Edition (Fabric 26.1.2)

Port of the Bedrock add-on "Infinity Craft" (v3.0.4) by Sajjad (Molver) — TikTok: @molveramk

## Requirements
- Minecraft Java 26.1.2, Fabric Loader 0.19.3+, Fabric API 0.155.2+26.1.2 (or newer for 26.1.2)
- JDK 25 (needed by Minecraft 26.1+)

## Build
Install JDK 25 and Gradle 9.4+, then inside this folder:

    gradle build

(or run `gradle wrapper` once and use `./gradlew build`).
The jar is created in `build/libs/infinity-craft-stones-3.0.4.jar` — put it in `.minecraft/mods`.

## Usage
Operators type `!stones` in chat (or `/stones`) to receive all 5 stones.

| Stone  | Power (while in inventory) |
|--------|----------------------------|
| Red    | Regeneration II            |
| Yellow | Strength II + Haste I      |
| Black  | Resistance II              |
| Green  | Hunger always full         |
| Blue   | Speed II                   |

Holding exactly one stone shows coloured light-lines around you and colours your name.
Dropped stones glow in their colour.

`/meteor [power]` (operators): a meteor falls where you are looking and explodes (power 1-20, default 6).

## Oh My, Meteors! integration
If the mod "Oh My, Meteors!" (needs Fzzy Config) is installed, every meteor it drops releases stones
when it hits the ground (glowing, indestructible, never despawn) and the coordinates are announced in chat.
Edit `config/stones.json`: `stonesPerMeteor` (1-5, 5 = all five stones) and `dropChance` (0.0-1.0).
Remove the separate "InfinityStones" data mod: it uses the same `stones` namespace.
