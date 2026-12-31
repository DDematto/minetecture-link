# Architecture

The mod has two halves, and the folder they sit in says which half a file belongs to.

| Folder | What goes here | May use |
| --- | --- | --- |
| `src/main/java` | The core: website requests, sign-in, settings, builds as data | Plain Java, Gson, the logger |
| `src/client/java` | Everything in the game: keys, menus, drawing, reading the world | Minecraft client and Fabric API |
| `src/main/resources` | `fabric.mod.json`, the mod's description to Fabric | |
| `src/client/resources` | Keybind names, translations, the icon | |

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
| `command` | The `/mt` commands |
| `screen` | Menus |
| `render` | Ghost blocks, the far view, the selection box, and easy place |
| `select` | Selecting an area and uploading it |
| `paste` | Creative paste |
| `pins` | Pins saved per world |
| `mixin` | The clicks that easy place and selecting take over |

## Drawing ghosts

Each frame has three steps (see `GhostRenderer`):

1. Compare the pinned build with the world near you, a couple of milliseconds a frame.
2. When a comparison ends with different results, upload its boxes to the graphics card once.
3. Draw what is uploaded. Moving around costs nothing.

Beyond the detail range, `FarView` draws a shell of the build's outer faces in each block's map color. It's built once per pin on a background thread, cut into 16-block tiles, and skips the tiles the detailed ghosts cover.

## Rules

- No websocket and no background polling. Requests happen on events only.
- Network work never runs on the game thread.
- Downloaded data is untrusted: check sizes before allocating.
- Never log tokens or codes.
