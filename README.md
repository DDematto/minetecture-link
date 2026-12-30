# Minetecture Link

A client-side Fabric mod that connects Minecraft to your [Minetecture](https://minetecture.app) account.

- See your Minetecture builds in your world as ghost blocks, and place them with easy place.
- Select a region and upload it to your account.
- Check a build's status and material list without leaving the game.

Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.

## What this mod sends

See [docs/PRIVACY.md](docs/PRIVACY.md). In short: it only talks to minetecture.app, only when you do something or a build you're showing is being worked on, and never sends anything about your computer beyond what an HTTPS request needs.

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
