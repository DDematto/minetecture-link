# Minecraft versions

One set of sources builds the mod for every supported version. `src/` is written for the newest
Minecraft. Each older version has a folder in `versions/` that says what to change, starting from
the version after it, so 1.21.8 is `src/` with the changes for 26.3, 26.2, 26.1, 1.21.11, 1.21.10
and 1.21.8, in that order. A fix in `src/` reaches every version.

| Build with | Works with | Java |
| --- | --- | --- |
| `-Pmc=26.4` | >=26.4 <=26.4.1 | 25 |
| `-Pmc=26.3` | 26.3 | 25 |
| `-Pmc=26.2` | 26.2 | 25 |
| `-Pmc=26.1` | >=26.1 <=26.1.2 | 25 |
| `-Pmc=1.21.11` | 1.21.11 | 21 |
| `-Pmc=1.21.10` | 1.21.10 | 21 |
| `-Pmc=1.21.8` | >=1.21.6 <=1.21.8 | 21 |
| `-Pmc=1.21.5` | 1.21.5 | 21 |
| `-Pmc=1.21.4` | 1.21.4 | 21 |
| `-Pmc=1.21.3` | >=1.21.2 <=1.21.3 | 21 |
| `-Pmc=1.21.1` | >=1.21 <=1.21.1 | 21 |

```
gradlew build                    the newest version
gradlew build -Pmc=1.21.1        one of the others; the jar is in build/1.21.1/libs
gradlew runClient -Pmc=1.21.1    play it
```

Gradle itself runs on Java 25. The older games are compiled for, and played on, Java 21.

## A version's folder

- `version.properties`: the Minecraft, Fabric API and Java versions, and `from`, the version it starts from.
- `src/`: whole files that replace the ones so far or join them. An empty file named
  `DELETED-<name>` takes one away.
- `changes.txt`: text to replace, for differences too small for a whole file.

```
# Lines like this are comments.
@ render/EasyPlace.java
- the text to find, exactly
+ the text to put there
@ *
~ \ba regular expression\((\w+)\)
+ with $1 from it
```

`@` names the end of a path, or `*` for every Java file. Several `-`, `~` or `+` lines in a row are
one text of several lines. An empty line ends a change. Within a version, its `src/` goes in first,
then its changes, from top to bottom. A change that finds nothing stops the build, so none is ever
skipped silently after an edit in `src/`.

To see what a version's sources look like, run `gradlew makeSources -Pmc=1.21.1` and open
`build/1.21.1/sources`.

## Tests

`gradlew runClientGameTest -Pmc=<version>` plays the game by itself, offline, against a stand-in
website on this computer and in a game folder of its own. Fabric's game tests start with 1.21.4, so
`versions/1.21.3` brings a small stand-in for them.

`GAMETEST_PART=1/3` plays the first third of the checks, so several games can share the work.

## A new Minecraft version

1. Make `versions/<old newest>/` with a `version.properties`, and point `newest_version` in
   `gradle.properties` at the new one, which gets a `version.properties` without `from`.
2. Update `src/` for the new version.
3. Put what changed, the other way round, in the old version's `changes.txt`.

## Publishing a version

1. Set `mod_version` in `gradle.properties`, and add a part for it in `CHANGELOG.md`.
2. On GitHub, open **Actions**, **Release**, and press **Run workflow**. Pushing a tag such as `v1.0.1` does the same.

It builds and tests every Minecraft version, then makes the GitHub release with all the files. A version that's already released is left alone. `releases` in each `version.properties` lists the Minecraft versions its file is for.

It also uploads the files to CurseForge and Modrinth once the repository has their settings (**Settings**, **Secrets and variables**, **Actions**): the variables `CURSEFORGE_PROJECT_ID` and `MODRINTH_PROJECT_ID`, and the secrets `CURSEFORGE_TOKEN` and `MODRINTH_TOKEN`.
