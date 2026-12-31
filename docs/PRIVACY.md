# What Minetecture Link sends and stores

Every request the mod makes, what it sends and why. The mod only makes a request when you do something in its menu. Nothing runs in the background.

## Sent to minetecture.app

| When | What |
| --- | --- |
| You link your account | A device code request. Your password is only ever typed on the website. |
| The menu opens, once per game | A request for your name, to say hi |
| You open Your builds or press Refresh | A request for your build list |
| You point at a build in the list | A request for its picture, once per version |
| You pin a build | A request for its file. Nothing is downloaded if you already have that version. |
| You upload a selected area | The area's blocks as a `.litematic` file, and the name you gave it |
| You unlink | A request to cancel the mod's sign-in on the site |

## Stored on your computer

| File | What |
| --- | --- |
| `%APPDATA%\Minetecture` (Windows), `~/Library/Application Support/Minetecture` (macOS), `~/.config/minetecture` (Linux) | Your sign-in tokens. Delete it or press Unlink to sign out. |
| `config/minetecture-link.json` in each modpack | Your settings |
| `builds` in the Minetecture folder | Downloaded copies of the builds you pinned |
| `pins.json` in the Minetecture folder | Which build is pinned where, per world. A world is named by its save folder or its server address, which stay on your computer. |
| `schematics` in your game folder | A copy of each area you upload |

## Never sent

- Your Minecraft password, Microsoft account or session token.
- Your files, other mods or computer details.
- The address of the server you play on, or anything about your world beyond the blocks you choose to upload.
