# Architecture

The mod has two halves, and the folder they sit in says which half a file belongs to.

| Folder | What goes here | May use |
| --- | --- | --- |
| `src/main/java` | The core: website requests, sign-in, settings, builds as data | Plain Java, Gson, the logger |
| `src/client/java` | Everything in the game: keys, menus, drawing, reading the world | Minecraft client and Fabric API |
| `src/main/resources` | `fabric.mod.json`, the mod's description to Fabric | |
| `src/client/resources` | Keybind names, translations, the icon | |
| `src/gametest` | Tests that play the game. Never part of the released jar | Everything |
| `versions` | What to change in all of these for older Minecraft versions, see [VERSIONS.md](VERSIONS.md) | |

Code in `src/main` must not import Minecraft client classes. Loom enforces this: `main` can't see `client`.

## Packages

### Core (`app.minetecture.link`)

| Package | Job |
| --- | --- |
| `api` | Every HTTPS request to minetecture.app |
| `auth` | Device-code sign-in and the token file |
| `schematic` | Reading and writing `.litematic` files, and material lists |
| `ghost` | Which build is pinned where, and what of it is shown (layers, hidden blocks) |
| `settings` | The player's settings |

### Client (`app.minetecture.link.client`)

| Package | Job |
| --- | --- |
| `input` | Keybinds, in Minecraft's own Controls screen |
| `command` | The `/mt` commands for testing, in a development copy of the game only |
| `move` | Moving and rotating a placed build |
| `screen` | Menus |
| `render` | Ghost blocks, the far view, the selection box, markers, and easy place |
| `select` | Selecting an area and uploading it. `screen/WorldUpdate` uses the same area to update a website build from the world. |
| `paste` | Creative paste with `/fill` |
| `pins` | Placed builds saved per world |
| `mixin` | Small patches where Fabric API has no event: block changes, the clicks that easy place and selecting take over, and drawing ghosts with a shader pack or Improved Transparency |

## Drawing ghosts

`GhostSections` cuts each placed build into 16-block sections. A section is compared with the world only when something in it may have changed. Each frame has three steps (see `GhostRenderer`):

1. Pick the sections near you and copy the world's blocks around the changed ones, at most 1.5 ms a frame. Worker threads compare the copies with the build and write the meshes.
2. Upload finished meshes to the graphics card, at most 1.5 ms a frame. A section keeps its old mesh until then.
3. Draw what is uploaded, right after water and glass. With Improved Transparency or a shader pack on, it's drawn a little later, in a render pass of its own. Moving around costs nothing.

Everything farther away is drawn by `FarView`: a shell of the build's outer faces in each block's map color. It's built once per build on a background thread and leaves out the sections drawn in detail. While only some layers are shown, a second, smaller shell of just those layers is drawn instead.

Where regions of one build overlap, a block beats another region's air, and the earlier region wins between two blocks. Ghosts and paste both follow this.

## Rules

- No websocket. Requests happen on events, and on a timer only while an agent works on a build (see `ActivityWatch`).
- A saved file is only replaced once the new one has been read.
- Network work never runs on the game thread.
- Downloaded data is untrusted: check sizes before allocating.
- Never log tokens or codes.
