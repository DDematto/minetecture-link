# What Minetecture Link sends and stores

Every request the mod makes, what it sends and why. There is no live connection, and the mod only talks to minetecture.app, over HTTPS. Until you link an account it sends nothing at all, except the code request when you press Link.

## Sent to minetecture.app

| When | What |
| --- | --- |
| You link your account | A request for a code, then a check every few seconds until you approve it on the website. Your password is only ever typed on the website. |
| The menu opens for the first time in a game | A request for your account's name, to say hi |
| The menu opens, you join a world with a website build placed in it, or you come back to the game window there | A request for your build list, and for which builds an agent is working on |
| An agent is working on one of your builds, and the menu is open or a website build is placed in your world | The same question about agents every 10 seconds, then every 30 seconds for up to 5 minutes after the last sign of work |
| A website build placed in your world has changed | A request for its latest blocks, including an agent's changes that aren't saved yet |
| A build's card shows in the menu | A request for its picture, once per version |
| You place a build from the website | A request for its blocks. Nothing is downloaded if you already have them. |
| The markers on a website build placed in your world have changed, and markers are on in settings | A request for them: their names and places |
| You press Update website on a build | That build's updated blocks as a `.litematic` file, with the changes you chose from your world inside its area |
| You press Undo update | That build's blocks as they were before your last update |
| You upload a selected area | The area's blocks as a `.litematic` file, and the name you gave it. Not your Minecraft name. |
| You unlink | A request to cancel the mod's sign-in on the site |

Every request after linking carries the mod's sign-in token, so the site knows it's you. Like any request, it also shows the site your IP address.

The website buttons open a page in your browser, after Minecraft asks. Those links say they came from the mod (`utm_source=minecraft-mod`), so we can count how many people use it.

## Stored on your computer

| File | What |
| --- | --- |
| `%APPDATA%\Minetecture` (Windows), `~/Library/Application Support/Minetecture` (macOS), `~/.config/minetecture` (Linux) | Your sign-in tokens. Press Unlink to sign out and delete them. |
| `builds` in the Minetecture folder | Downloaded copies of the builds you placed, and each one as it was before you last updated it |
| `pins.json` in the Minetecture folder | Which build is placed where, per world. A world is named by its save folder or its server address, which stay on your computer. |
| `config/minetecture-link.json` in each modpack | Your settings |
| `schematics` in your game folder | A copy of each area you upload |

## Never sent

- Your Minecraft name, password, Microsoft account or session token.
- Your files, other mods or computer details.
- The address of the server you play on, or anything about your world beyond the blocks you choose to upload.
