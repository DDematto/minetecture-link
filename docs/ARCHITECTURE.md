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
| `schematic` | Builds as plain data |
| `ghost` | Which builds are shown where, and their pins |
| `sync` | When to check the website for news |
| `materials` | The material list |
| `world` | Telling worlds and servers apart |
| `settings` | The player's settings |

### Client (`app.minetecture.link.client`)

| Package | Job |
| --- | --- |
| `input` | Keybinds, in Minecraft's own Controls screen |
| `command` | The `/mt` commands |
| `screen` | Menus |
| `hud` | The on-screen status line |
| `render` | Ghost blocks, the selection box, plan markers |
| `capture` | Reading a region to upload |
| `placement` | Easy place and Paste |

## Rules

- No websocket and no background polling. Requests happen on events only.
- Network work never runs on the game thread.
- Downloaded data is untrusted: check sizes before allocating.
- Never log tokens or codes.
