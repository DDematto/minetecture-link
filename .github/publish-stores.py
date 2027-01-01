"""Uploads the built files to CurseForge and Modrinth. Each one is skipped until its project id is set.

Use: python3 .github/publish-stores.py <version> <folder with the jars>
"""
import importlib
import json
import os
import pathlib
import re
import sys
import urllib.error
import urllib.request
import uuid

notes = importlib.import_module("release-notes")
CURSEFORGE = os.environ.get("CURSEFORGE_URL", "https://minecraft.curseforge.com")
MODRINTH = os.environ.get("MODRINTH_URL", "https://api.modrinth.com")
FABRIC_API_ON_MODRINTH = "P7dR8mSH"
AGENT = "minetecture-link-release"


def call(url, headers, parts=None):
    """GET, or POST a form of (name, file name or None, bytes)."""
    headers = {"User-Agent": AGENT, **headers}
    body = None
    if parts:
        edge = uuid.uuid4().hex
        body = b""
        for name, file, data in parts:
            named = f'; filename="{file}"' if file else ""
            kind = "application/java-archive" if file else "application/json"
            body += f'--{edge}\r\nContent-Disposition: form-data; name="{name}"{named}\r\nContent-Type: {kind}\r\n\r\n'.encode()
            body += data + b"\r\n"
        body += f"--{edge}--\r\n".encode()
        headers["Content-Type"] = f"multipart/form-data; boundary={edge}"
    try:
        with urllib.request.urlopen(urllib.request.Request(url, body, headers), timeout=120) as answer:
            return json.load(answer)
    except urllib.error.HTTPError as error:
        sys.exit(f"{url.split('?')[0]} answered {error.code}: {error.read(500).decode(errors='replace')}")
    except urllib.error.URLError as error:
        sys.exit(f"{url.split('?')[0]} didn't answer: {error.reason}")


def java(minecraft):
    return re.search(r"^java=(\d+)", (notes.ROOT / "versions" / minecraft / "version.properties").read_text(), re.M)[1]


def curseforge(project, token, version, files, changelog):
    head = {"X-Api-Token": token}
    types = {kind["id"]: kind["slug"] for kind in call(f"{CURSEFORGE}/api/game/version-types", head)}
    ids = {}
    for entry in call(f"{CURSEFORGE}/api/game/versions", head):
        # The same Minecraft number is also listed for server plugins, so the type matters.
        slug = types.get(entry["gameVersionTypeID"], "")
        if slug.startswith(("minecraft-", "java", "modloader", "environment")):
            ids[entry["name"]] = entry["id"]
    wanted = {minecraft: [*names, "Fabric", "Client", f"Java {java(minecraft)}"] for minecraft, names, _ in files}
    missing = {name for names in wanted.values() for name in names} - ids.keys()
    if missing:
        sys.exit(f"CurseForge doesn't list {', '.join(sorted(missing))}. Nothing was uploaded there.")
    for minecraft, names, jar in files:
        about = {
            "displayName": f"Minetecture Link {version} for Minecraft {', '.join(names)}",
            "changelog": changelog,
            "changelogType": "markdown",
            "releaseType": "release",
            "gameVersions": [ids[name] for name in wanted[minecraft]],
            "relations": {"projects": [{"slug": "fabric-api", "type": "requiredDependency"}]},
        }
        parts = [("metadata", None, json.dumps(about).encode()), ("file", jar.name, jar.read_bytes())]
        print("CurseForge", jar.name, call(f"{CURSEFORGE}/api/projects/{project}/upload-file", head, parts)["id"])


def modrinth(project, token, version, files, changelog):
    for minecraft, names, jar in files:
        about = {
            "project_id": project,
            "name": f"Minetecture Link {version} for Minecraft {', '.join(names)}",
            "version_number": f"{version}+mc{minecraft}",
            "changelog": changelog,
            "version_type": "release",
            "loaders": ["fabric"],
            "game_versions": names,
            "environment": "client_only",
            "featured": False,
            "dependencies": [{"project_id": FABRIC_API_ON_MODRINTH, "dependency_type": "required"}],
            "file_parts": ["jar"],
            "primary_file": "jar",
        }
        parts = [("data", None, json.dumps(about).encode()), ("jar", jar.name, jar.read_bytes())]
        print("Modrinth", jar.name, call(f"{MODRINTH}/v2/version", {"Authorization": token}, parts)["id"])


if __name__ == "__main__":
    version, folder = sys.argv[1], pathlib.Path(sys.argv[2])
    changelog = notes.changes(version)
    files = [(mc, names, folder / f"minetecture-link-{version}+mc{mc}.jar") for mc, names in notes.releases()]
    failed = []
    for store, send in (("CURSEFORGE", curseforge), ("MODRINTH", modrinth)):
        project, token = os.environ.get(f"{store}_PROJECT_ID"), os.environ.get(f"{store}_TOKEN")
        if not (project and token):
            print(f"{store}: no project id or token, skipped.")
            continue
        try:
            send(project, token, version, files, changelog)
        except SystemExit as error:
            # One store failing doesn't stop the other.
            failed.append(f"{store}: {error}")
    sys.exit("\n".join(failed) or None)
