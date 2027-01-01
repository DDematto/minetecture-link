"""Prints the release notes for a version: its part of CHANGELOG.md, and which file is for which Minecraft."""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent


def changes(version):
    text = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
    match = re.search(rf"^## {re.escape(version)}\n(.*?)(?=^## |\Z)", text, re.M | re.S)
    if not match:
        sys.exit(f"CHANGELOG.md has no part for {version}.")
    return match[1].strip()


def releases():
    """Each build's Minecraft version and the releases it's for, newest first."""
    found = {}
    for file in (ROOT / "versions").glob("*/version.properties"):
        found[file.parent.name] = re.search(r"^releases=(.+)$", file.read_text(encoding="utf-8"), re.M)[1].split(",")
    return sorted(found.items(), key=lambda item: [int(n) for n in item[0].split(".")], reverse=True)


if __name__ == "__main__":
    print(changes(sys.argv[1]))
    print("\nDownload the file for your Minecraft version, and put it in your `mods` folder with Fabric API.\n")
    print("| File ends with | Minecraft |\n| --- | --- |")
    for minecraft, names in releases():
        print(f"| `mc{minecraft}` | {', '.join(names)} |")
