<p align="center">
  <img src="src/main/resources/assets/minetecture-link/icon.png" width="96" alt="">
</p>

<h1 align="center">Minetecture Link</h1>

<p align="center">
  <b>See a build in your world before you place a single block.</b><br>
  A free, open source Fabric mod that runs on your side only.
</p>

<p align="center">
  <img alt="Minecraft 1.21 to 26.4" src="https://img.shields.io/badge/Minecraft-1.21_to_26.4-3c8527">
  <img alt="Fabric" src="https://img.shields.io/badge/loader-Fabric-dbb69b">
  <img alt="Client side" src="https://img.shields.io/badge/side-client-4c8eda">
  <a href="LICENSE.txt"><img alt="MIT license" src="https://img.shields.io/badge/license-MIT-lightgrey"></a>
</p>

<p align="center">
  <a href="https://minetecture.app">Website</a> ·
  <a href="https://discord.gg/gRs8d8jQaG">Discord</a> ·
  <a href="https://github.com/DDematto/minetecture-link/releases">Download</a> ·
  <a href="CHANGELOG.md">Changelog</a> ·
  <a href="https://github.com/DDematto/minetecture-link/issues">Report a problem</a>
</p>

![A dragon and a pagoda half built, with the rest still see-through ghost blocks](docs/images/hero.jpg)

Minetecture Link shows a schematic in your world as see-through ghost blocks and helps you build it, block by block. It also links to [Minetecture](https://minetecture.app), where you design builds in the browser by hand or with an AI agent. The account is optional: the mod works on its own with any `.litematic` file.

## What it does

| | |
| --- | --- |
| ![Looking at a missing lantern, with its name on screen](docs/images/easy-place.jpg)<br>**Build from ghosts.** Real textures, and the name of the block you look at. With easy place, hold right click to place the right block, facing the right way. | ![Purple and orange marks on the front steps of a house, and text that says Should be Stone Brick Stairs](docs/images/colors.jpg)<br>**Spot mistakes.** Wrong blocks are marked by color, with text that says what should be there. |
| ![The materials list beside a half-built house](docs/images/materials.jpg)<br>**Know what's left.** The materials list counts what's still to place and what you carry. | ![One layer of a castle shown as ghosts](docs/images/layer.jpg)<br>**Go layer by layer.** Along X, Y or Z, with Page Up and Page Down. |
| ![A green box around a house, ready to upload](docs/images/select.jpg)<br>**Save what you built.** Select an area in your world to make a schematic and a new website build. | ![Named outlines around parts of a castle](docs/images/markers.jpg)<br>**See your notes.** Places you mark on the website show in the world with their names. |

You can also move and rotate a build before you start, or paste the whole thing in creative.

## How it works with the website

1. **Design it on the website.** Build with the editor, or with an AI agent.
2. **Place it in your world.** Press **K**, pick the build, and it appears as ghosts at your feet. Nothing is changed in the world yet.
3. **Build it.** Place the blocks yourself, use easy place, or paste it in creative.
4. **Keep both in step.** Changes on the website appear in your world, even while an agent is still working. What you change in the world goes back with **Update website**, and you can undo it.

| Before a change on the website | After it |
| --- | --- |
| ![A modern house with one floor of ghosts above it](docs/images/before.jpg) | ![The same house with a new upper floor in ghosts](docs/images/after.jpg) |

## Install

1. Install [Fabric](https://fabricmc.net/use/installer/) for your Minecraft version. It works with every release from 1.21 to 26.4.1, except 1.21.9.
2. Download the jar for your version from [Releases](https://github.com/DDematto/minetecture-link/releases), and [Fabric API](https://modrinth.com/mod/fabric-api) for the same version. Put both in your `mods` folder.
3. Start the game, join a world, and press **K**.

<details>
<summary><b>Which file is for which Minecraft version</b></summary>

| File ends with | Minecraft | Java |
| --- | --- | --- |
| `mc26.4` | 26.4, 26.4.1 | 25 |
| `mc26.3` | 26.3 | 25 |
| `mc26.2` | 26.2 | 25 |
| `mc26.1` | 26.1, 26.1.1, 26.1.2 | 25 |
| `mc1.21.11` | 1.21.11 | 21 |
| `mc1.21.10` | 1.21.10 | 21 |
| `mc1.21.8` | 1.21.6, 1.21.7, 1.21.8 | 21 |
| `mc1.21.5` | 1.21.5 | 21 |
| `mc1.21.4` | 1.21.4 | 21 |
| `mc1.21.3` | 1.21.2, 1.21.3 | 21 |
| `mc1.21.1` | 1.21, 1.21.1 | 21 |

The Minecraft Launcher brings the right Java by itself. Fabric API for 1.21.9 lacks a part the mod draws with, so use 1.21.10 instead.

</details>

Servers don't need the mod.

## Ghost colors

| You see | It means |
| --- | --- |
| 🟦 The block's own texture, see-through, with a thin blue outline | Missing: place it here. |
| 🟪 Purple over a block in your world | A block goes here, but not this one. |
| 🟥 Red over a block in your world | Nothing goes here. |
| 🟧 Orange over a block in your world | The right block, but turned or set the wrong way. |

Look at any of them to read what should be there.

## The menu

![The menu beside a finished house](docs/images/menu.jpg)

Press **K**. The menu shows the builds placed in this world, or on the **All** tab, your website builds and the `.litematic` files in your `schematics` folder.

| In the menu | What it does |
| --- | --- |
| A build in All | Click it, then Place here: it appears as ghosts at your feet. |
| A build in this world | Show or hide it, move or rotate it, see its materials, open it on the website, or remove it. |
| Create schematic | Left click one corner and right click the other, from up to 160 blocks away. Scroll to push the side you look at, Ctrl and scroll to move the whole box, then press Enter to name and upload it. A copy is saved in `schematics`. |
| Update website | For a placed website build. Compares it with your world and saves what you choose as a new version: new blocks, changed blocks, and removing missing ones. Close the menu and scroll or click blocks to make its area bigger. It asks again before it deletes or replaces website blocks, and Undo update puts the last version back. |
| Move | Scroll to push the build the way you look, or right click to put it where you point. The left and right arrow keys rotate it. Enter finishes, left click puts it back. |
| Rotate | Turns the build a quarter to the right. Only your world changes: the file and the website keep the build as it is. |
| Materials | What's still to place, counting what already stands in loaded chunks, and what you carry. Click a line to hide those blocks. |
| Paste | Creative with permission for `/fill` only. Places the whole build, and clears what's in the way unless you turn that off. This can't be undone. |
| Settings | Opacity, layers, easy place, markers, and linking your account. You link with a code, and only type your password on the website. |

When an agent works on a placed build on the website, a small dot on the build's card shows it's working (green) or needs you (blue). Click it to open the build.

## Keys

All can be changed in Options, Controls, Minetecture:

| Key | Does |
| --- | --- |
| K | Open the menu |
| H | Hide or show ghosts |
| Page Up, Page Down | Move up or down a layer, once you've picked a layer mode |
| Home | Cycle the layer mode: all, only this layer, this layer and below, this layer and above |
| End | Switch the layer direction: Y, X or Z |
| Left arrow, Right arrow | Rotate the build you're moving |
| Enter | Finish selecting, moving, or choosing an area to update |

[Litematica](https://github.com/maruohon/litematica) also uses Page Up and Page Down by default. If you use both mods, change one of them in Controls.

<details>
<summary><b>Good to know: servers, shaders and limits</b></summary>

- Your game only knows the blocks in loaded chunks, so stand near the whole area before you upload it.
- Parts of a build far away show in simple colors and aren't compared with your world.
- Paste places blocks without updates, so sand stays put and water doesn't flow. On Minecraft 1.21.4 and older, loose sand falls and water flows, as the game has no command without updates there. Chunks too far away wait until you come near.
- On someone else's server, paste and easy place slow down, because servers log commands and look for fast clicks. "Unsafe" easy place doesn't slow down and can place in mid-air, which anti-cheat plugins may flag.
- Ghosts, paste and Update website cover blocks only. Chest contents, signs' text and entities are left out, and what the website's build already has of them stays.
- Ghosts work with Sodium, and with Iris shader packs (tested with Complementary and BSL). With a pack on, glass or water in front of a ghost hides it.

</details>

## Privacy

It only talks to minetecture.app, when you use it or while an agent works on one of your builds. It never sends your Minecraft name, your server's address or anything about your computer beyond what an HTTPS request needs. [docs/PRIVACY.md](docs/PRIVACY.md) lists every request.

## For developers

Requires Java 25, and Java 21 as well for Minecraft 1.21.

```
./gradlew build                  # the newest Minecraft; the jar ends up in build/26.4/libs
./gradlew build -Pmc=1.21.1      # another version
./gradlew runClient              # starts a development copy of Minecraft with the mod
./gradlew runClientGameTest      # plays the game by itself to test the mod, offline
```

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): how the code is laid out.
- [docs/VERSIONS.md](docs/VERSIONS.md): how one set of sources builds for every Minecraft version.

## License and credits

[MIT](LICENSE.txt). The `.litematic` file format comes from Litematica. This mod has its own code and isn't connected with that project.

Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.
