# Minetecture Link

A client-side Fabric mod that connects Minecraft to your [Minetecture](https://minetecture.app) account.

- See your Minetecture builds in your world as ghost blocks, and place them with easy place.
- Select a region and upload it to your account.
- Check a build's status and material list without leaving the game.

Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.

## Using it

Everything is in one menu: press **K**. No commands are needed.

| Menu button | What it does |
| --- | --- |
| Your builds | Your Minetecture builds, with a picture of each. Click one to pin it where you stand. |
| Local files | `.litematic` files in your `schematics` folder. Click one to pin it. |
| Materials | What the pinned build needs, and what you still have to get. Hide a block type from the ghosts here. |
| Move pin | Nudge the pinned build one block at a time (Shift for 10), or move it to your feet. |
| Easy place | Hold right click to place the block a ghost shows, facing the right way, from your inventory. |
| Textures | Ghosts with real block textures, or plain colored boxes. |
| Opacity, Detail | How solid ghosts look, and how far full ghosts reach (32 to 128 blocks). Past that, the build shows as a light shell so you can see all of it from far away. |
| Paste | Creative with cheats only: places the whole build with `/fill`. |
| Select area | Left click one corner and right click the other, then press Enter to upload the area as a new build. A copy is saved in `schematics`. |
| Link or Unlink | Sign in through the website with a code. Your password is only ever typed on the site. |

Ghost colors: blue for a block still to place, purple for the wrong block, orange for the right block in the wrong state, red for a block that should be removed.

Keys, all changeable in Options › Controls › Minetecture:

| Key | Does |
| --- | --- |
| K | Open the menu |
| H | Hide or show ghosts |
| Page Up, Page Down | Show one layer at a time, and move up or down a layer |
| Home | Cycle the layer mode: all, only this layer, this layer and below, this layer and above |
| End | Switch the layer axis: Y, X or Z |
| Enter | Upload the selected area (while selecting) |

Litematica also uses Page Up and Page Down by default. If you use both mods, change one of them in Controls.

### Good to know

- Your game only knows the blocks in loaded chunks, so stand near the whole area before you upload it.
- The far view isn't compared with your world, because unloaded chunks can't be read. Blocks you have placed hide it.
- Paste places sand and gravel too. Over air they fall, as they always do.
- A schematic's ghosts and paste cover blocks only. Chest contents, signs' text and entities are left out.

## What this mod sends

See [docs/PRIVACY.md](docs/PRIVACY.md). In short: it only talks to minetecture.app, only when you do something in the menu, and never sends anything about your computer beyond what an HTTPS request needs.

## Building

Requires Java 25.

```
./gradlew build        # the jar ends up in build/libs
./gradlew runClient    # starts a development copy of Minecraft with the mod
```

## Layout

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## License

MIT. See [LICENSE.txt](LICENSE.txt).
