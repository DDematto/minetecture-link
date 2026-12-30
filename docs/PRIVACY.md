# What Minetecture Link sends and stores

This page will list, for every request the mod makes, what is sent and why. It is filled in as each feature is built.

## Sent to minetecture.app

| When | What |
| --- | --- |
| You link your account | A device code request. Your password is only ever typed on the website. |
| _(more rows as features land)_ | |

## Stored on your computer

| File | What |
| --- | --- |
| `%APPDATA%\Minetecture` (Windows), `~/Library/Application Support/Minetecture` (macOS), `~/.config/minetecture` (Linux) | Your sign-in tokens. Delete it or press Unlink to sign out. |
| `config/minetecture-link.json` in each modpack | Your settings |

## Never sent

- Your Minecraft password, Microsoft account or session token.
- Your files, other mods or computer details.
- The address of the server you play on (only a one-way hash, to tell servers apart).
