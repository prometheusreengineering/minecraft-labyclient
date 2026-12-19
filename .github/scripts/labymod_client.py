#!/usr/bin/env python3
"""LabyMod without its launcher, for CI.

  fetch <version> <loader> <dir>    download LabyMod's latest production build for that Minecraft version and loader
                                    into <dir>, the way the LabyMod launcher does
  targets                           print, as JSON, every Minecraft version and loader the patch can run in: each
                                    version LabyMod ships, with each loader addon (labyfabric, labyforge,
                                    labyneoforge) the addon store lists for it
  command <dir> [--jvm FILE]... [game args...]
                                    print the JVM command that starts it (one argument per line), with the JVM
                                    arguments in each FILE (one per line) added

<version> is a Minecraft version (1.8.9, 26.3), <loader> fabric, forge or neoforge. Everything lives in <dir>:
launch.json (what fetch found), libraries/ (the class path: LabyMod's jar, its libraries, Minecraft's and the client),
natives/, assets/ (Minecraft's assets but sounds and languages; LabyMod's own in assets/labymod), jre/ (Mojang's Java runtime for
the version, as the launcher uses), addons/ (the loader addon and what it depends on) and game/, the game directory,
whose labymod-neo/<loader>/<version>/mods/ is the loader's mods folder.

Everything comes from public, unauthenticated APIs the LabyMod launcher uses too (LabyMod's release storage, the
flintmc.net addon store, Mojang's piston/launchermeta), checked against the sha1 each publishes. The game gets a
made-up offline account: no account, token or LabyMod sign-in anywhere. Only the standard library.
"""
import hashlib
import json
import os
import platform
import stat
import sys
import time
import urllib.request
import uuid
import zipfile
from concurrent.futures import ThreadPoolExecutor

RELEASES = "https://releases.r2.labymod.net/api/v1"
LAUNCHER_META = RELEASES + "/launcher/meta.json"
ADDON_INDEX = "https://flintmc.net/api/client-store/get-index"
ADDON_JAR = "https://flintmc.net/api/client-store/fetch-jar-by-hash/"
ASSET_OBJECTS = "https://resources.download.minecraft.net"
SKIPPED_ASSETS = ("minecraft/sounds/", "minecraft/lang/", "realms/lang/")
USER_AGENT = "prometheus-labyclient-ci"
CHANNEL = "production"
# The launcher's names (its Fm/Im/Lm tables): the instance's loader, its addon, and its -Dnet.labymod.<x>-dir.
LOADERS = {"fabric": "labyfabric", "forge": "labyforge", "neoforge": "labyneoforge"}
PLAYER = "Prometheus"


# Google's mirror of Maven Central, tried first: Central answers CI's runners with 429 at times, even after retries.
CENTRAL = ("https://repo.maven.apache.org/maven2/", "https://repo1.maven.org/maven2/")
CENTRAL_MIRROR = "https://maven-central.storage-download.googleapis.com/maven2/"


def request(url):
    for prefix in CENTRAL:
        if url.startswith(prefix):
            try:
                return get(CENTRAL_MIRROR + url[len(prefix):], 2)
            except SystemExit as error:
                print("%s; trying Maven Central" % error, file=sys.stderr)
    return get(url, 6)


def get(url, attempts):
    for attempt in range(attempts):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": USER_AGENT}),
                                        timeout=120) as response:
                return response.read()
        except OSError as error:
            if attempt == attempts - 1:
                raise SystemExit("cannot download %s: %s" % (url, error))
            time.sleep(10 * (attempt + 1))


def download(url, sha1=None):
    data = request(url)
    if sha1 and hashlib.sha1(data).hexdigest() != sha1:
        raise SystemExit("%s: sha1 %s, expected %s" % (url, hashlib.sha1(data).hexdigest(), sha1))
    return data


def save(url, sha1, target):
    """Downloads to target unless it's there with that sha1 already."""
    if sha1 and os.path.isfile(target):
        with open(target, "rb") as existing:
            if hashlib.sha1(existing.read()).hexdigest() == sha1:
                return target
    data = download(url, sha1)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    with open(target + ".part", "wb") as out:
        out.write(data)
    os.replace(target + ".part", target)
    return target


def os_name():
    return {"win32": "windows", "darwin": "osx"}.get(sys.platform, "linux")


def allowed(rules):
    """Mojang's library and argument rules, for this OS and an x64 machine, with every feature off."""
    if not rules:
        return True
    result = False
    for rule in rules:
        matches = True
        wanted_os = rule.get("os", {})
        if "name" in wanted_os and wanted_os["name"] != os_name():
            matches = False
        if "arch" in wanted_os and wanted_os["arch"] != "x86_64" and wanted_os["arch"] != platform.machine().lower():
            matches = False
        if any(rule.get("features", {}).values()):
            matches = False
        if matches:
            result = rule["action"] == "allow"
    return result


def version_key(version):
    return [int(part) for part in version.split(".")]


def latest():
    return json.loads(request(RELEASES + "/manifest/%s/latest.json" % CHANNEL))


def supports(range_string, version):
    """The addon store's version_string: comma-separated versions and inclusive ranges (a<b) over LabyMod's
    versions."""
    for part in range_string.split(","):
        part = part.strip()
        if "<" in part:
            low, high = part.split("<", 1)
            if version_key(low) <= version_key(version) <= version_key(high):
                return True
        elif part == version:
            return True
    return False


def addon_index():
    return {addon["namespace"]: addon for addon in json.loads(request(ADDON_INDEX))}


def targets():
    manifest = latest()
    versions = [entry["version"] for entry in manifest["minecraftVersions"] if entry.get("type") == "release"]
    addons = addon_index()
    found = []
    for version in versions:
        for loader, namespace in LOADERS.items():
            addon = addons.get(namespace)
            if addon and supports(addon["version_string"], version):
                found.append({"version": version, "loader": loader})
    if not found:
        raise SystemExit("the addon store lists no loader for any LabyMod version")
    found.sort(key=lambda target: (version_key(target["version"]), target["loader"]))
    print(json.dumps(found))


def maven_path(name):
    """group:artifact:version[:classifier] -> its path in a Maven repository."""
    parts = name.split(":")
    group, artifact, version = parts[0], parts[1], parts[2]
    classifier = "-" + parts[3] if len(parts) > 3 else ""
    return "/".join(group.split(".") + [artifact, version, "%s-%s%s.jar" % (artifact, version, classifier)])


def library_key(name):
    """What the launcher dedupes libraries by: group:artifact[:classifier]."""
    parts = name.split(":")
    return ":".join(parts[:2] + parts[3:])


def java_runtime(component, root):
    """Mojang's Java runtime the launcher starts this version with (launcher/meta.json's runtimeUrl)."""
    meta = json.loads(request(LAUNCHER_META))
    runtimes = json.loads(request(meta["runtimeUrl"]))
    machine = platform.machine().lower()
    if sys.platform == "win32":
        key = "windows-arm64" if machine in ("arm64", "aarch64") else "windows-x64"
    elif sys.platform == "darwin":
        key = "mac-os-arm64" if machine in ("arm64", "aarch64") else "mac-os"
    else:
        key = "linux-aarch64" if machine in ("arm64", "aarch64") else "linux"
    entries = runtimes.get(key, {}).get(component)
    if not entries:
        raise SystemExit("Mojang has no %s runtime for %s" % (component, key))
    files = json.loads(request(entries[0]["manifest"]["url"]))["files"]
    jre = os.path.join(root, "jre")

    def place(item):
        path, entry = item
        target = os.path.join(jre, *path.split("/"))
        if entry["type"] == "directory":
            os.makedirs(target, exist_ok=True)
        elif entry["type"] == "file":
            raw = entry["downloads"]["raw"]
            save(raw["url"], raw["sha1"], target)
            if entry.get("executable"):
                os.chmod(target, os.stat(target).st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)

    with ThreadPoolExecutor(16) as pool:
        list(pool.map(place, sorted(files.items())))
    for path, entry in files.items():
        if entry["type"] == "link":
            link = os.path.join(jre, *path.split("/"))
            if not os.path.lexists(link):
                os.symlink(entry["target"], link)
    # java.exe, not javaw.exe: the game's output goes to the console.
    java = os.path.join(jre, "bin", "java.exe" if sys.platform == "win32" else "java")
    if sys.platform == "darwin" and not os.path.isfile(java):
        java = os.path.join(jre, "jre.bundle", "Contents", "Home", "bin", "java")
    if not os.path.isfile(java):
        raise SystemExit("no java in Mojang's %s runtime" % component)
    return java


def fetch(version, loader, root):
    if loader not in LOADERS:
        raise SystemExit("loader must be one of %s" % ", ".join(LOADERS))
    root = os.path.abspath(root)
    manifest = latest()
    commit = manifest["commitReference"]
    entry = next((v for v in manifest["minecraftVersions"] if v["version"] == version), None)
    if entry is None:
        raise SystemExit("LabyMod %s doesn't ship Minecraft %s" % (manifest["labyModVersion"], version))
    addons = addon_index()
    addon = addons[LOADERS[loader]]
    if not supports(addon["version_string"], version):
        raise SystemExit("%s doesn't support Minecraft %s (%s)" % (LOADERS[loader], version, addon["version_string"]))

    libraries = os.path.join(root, "libraries")
    natives = os.path.join(root, "natives")
    jobs = []  # (url, sha1, target)
    class_path = []
    resolved = set()

    def add(name, url, sha1):
        key = library_key(name)
        if key in resolved:
            return
        resolved.add(key)
        target = os.path.join(libraries, *maven_path(name).split("/"))
        jobs.append((url, sha1, target))
        class_path.append(target)

    # LabyMod's libraries first (the launcher logs "Skipping vanilla library X because X was already resolved").
    laby_libraries = json.loads(request("%s/libraries/%s/%s.json" % (RELEASES, CHANNEL, commit)))
    for library in laby_libraries["libraries"]:
        if library["minecraftVersion"] in ("all", version):
            add(library["name"], library["url"], library["sha1"])

    # The version's own manifest (Mojang's format, LabyMod's main class and arguments): Minecraft's libraries.
    vanilla = json.loads(request(entry["customManifestUrl"]))
    native_jars = []
    for library in vanilla["libraries"]:
        if not allowed(library.get("rules")):
            continue
        downloads = library.get("downloads", {})
        if "artifact" in downloads:
            artifact = downloads["artifact"]
            add(library["name"], artifact["url"], artifact["sha1"])
        classifier = library.get("natives", {}).get(os_name())
        if classifier:
            native = downloads["classifiers"][classifier.replace("${arch}", "64")]
            target = os.path.join(root, "native-jars", *native["path"].split("/"))
            jobs.append((native["url"], native["sha1"], target))
            native_jars.append(target)

    jar = os.path.join(libraries, "net", "labymod", "LabyMod", "4-%s" % CHANNEL, "LabyMod-4-%s.jar" % CHANNEL)
    jobs.append(("%s/download/labymod4/%s/%s.jar" % (RELEASES, CHANNEL, commit), manifest["sha1"], jar))
    client = vanilla["downloads"]["client"]
    client_jar = os.path.join(libraries, "com", "mojang", "minecraft", version, "minecraft-%s-client.jar" % version)
    jobs.append((client["url"], client["sha1"], client_jar))
    class_path += [jar, client_jar]

    # LabyMod's own assets (-Dnet.labymod.assets-dir), each <name>.jar.
    labymod_assets = os.path.join(root, "assets", "labymod")
    for name, sha1 in manifest["assets"].items():
        jobs.append(("%s/download/assets/labymod4/%s/%s/%s/%s.jar" % (RELEASES, CHANNEL, commit, name, sha1), sha1,
                     os.path.join(labymod_assets, name + ".jar")))

    # The loader addon and what it needs (modcompat), by the hash the store lists.
    addon_dir = os.path.join(root, "addons")
    wanted = [addon["namespace"]] + [d["namespace"] for d in addon.get("dependencies", []) if not d.get("optional")]
    for namespace in wanted:
        jobs.append((ADDON_JAR + addons[namespace]["file_hash"], None, os.path.join(addon_dir, namespace + ".jar")))

    # Minecraft's assets but its sounds and languages (hundreds of MB, which the game starts without; English is in
    # the client jar): Forge reads the title screen's panorama from them.
    index = vanilla["assetIndex"]
    index_file = save(index["url"], index["sha1"], os.path.join(root, "assets", "indexes", index["id"] + ".json"))
    with open(index_file, encoding="utf-8") as source:
        objects = json.load(source)["objects"]
    for name, entry in objects.items():
        if name.startswith(SKIPPED_ASSETS):
            continue
        digest = entry["hash"]
        jobs.append(("%s/%s/%s" % (ASSET_OBJECTS, digest[:2], digest), digest,
                     os.path.join(root, "assets", "objects", digest[:2], digest)))
    logging = vanilla.get("logging", {}).get("client", {}).get("file")
    if logging:
        jobs.append((logging["url"], logging["sha1"], os.path.join(root, "assets", "log_configs", logging["id"])))

    # Some files are listed twice (assets share objects): two threads writing one .part would race.
    jobs = list({job[2]: job for job in jobs}.values())
    with ThreadPoolExecutor(16) as pool:
        list(pool.map(lambda job: save(*job), jobs))

    # The Maven libraries the addons ask for, where LabyMod looks first (it downloads only what's missing there): at
    # start it fetches them from Maven Central with no retry, which answers CI's runners with 429 at times.
    libraries_dir = os.path.join(root, "game", "labymod-neo", "libraries")
    maven = []
    for namespace in wanted:
        with zipfile.ZipFile(os.path.join(addon_dir, namespace + ".jar")) as archive:
            for dependency in json.loads(archive.read("addon.json")).get("mavenDependencies", []):
                path = "/".join(dependency["group"].split(".") + [dependency["name"], dependency["version"],
                                "%s-%s.jar" % (dependency["name"], dependency["version"])])
                url = dependency["repo"].rstrip("/") + "/" + path
                maven.append((url, request(url + ".sha1").decode().split()[0],
                              os.path.join(libraries_dir, *path.split("/"))))
    maven = list({job[2]: job for job in maven}.values())
    with ThreadPoolExecutor(8) as pool:
        list(pool.map(lambda job: save(*job), maven))

    # Old versions' natives (LWJGL 2, jinput) are extracted to -Djava.library.path; new ones load from the class path.
    java_natives = os.path.join(natives, "java")
    os.makedirs(java_natives, exist_ok=True)
    for native_jar in native_jars:
        with zipfile.ZipFile(native_jar) as archive:
            for member in archive.namelist():
                if member.startswith("META-INF/") or member.endswith("/"):
                    continue
                with open(os.path.join(java_natives, os.path.basename(member)), "wb") as out:
                    out.write(archive.read(member))

    java = java_runtime(vanilla["javaVersion"]["component"], root)
    launch = {
        "labyModVersion": manifest["labyModVersion"], "commit": commit, "version": version, "loader": loader,
        "java": java, "classPath": class_path, "manifest": vanilla, "addons": wanted,
        "logging": os.path.join(root, "assets", "log_configs", logging["id"]) if logging else None,
    }
    with open(os.path.join(root, "launch.json"), "w") as out:
        json.dump(launch, out, indent=1)
    print("LabyMod %s (%s) on Minecraft %s with %s: %d libraries, Java %s, in %s" % (
        manifest["labyModVersion"], commit, version, LOADERS[loader], len(class_path),
        vanilla["javaVersion"]["majorVersion"], root))


def offline_uuid(name):
    """Minecraft's id for an offline player: Java's UUID.nameUUIDFromBytes("OfflinePlayer:" + name), a version 3
    UUID of the name's MD5 with no namespace (Python's uuid3 adds one)."""
    digest = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode("utf-8")).digest())
    digest[6] = digest[6] & 0x0F | 0x30
    digest[8] = digest[8] & 0x3F | 0x80
    return uuid.UUID(bytes=bytes(digest)).hex


def arguments(values, substitutions):
    out = []
    for value in values:
        if isinstance(value, dict):
            if not allowed(value.get("rules")):
                continue
            value = value["value"]
        for item in value if isinstance(value, list) else [value]:
            for key, replacement in substitutions.items():
                item = item.replace("${%s}" % key, replacement)
            out.append(item)
    return out


def command(root, extra):
    root = os.path.abspath(root)
    jvm = []
    while extra[:1] == ["--jvm"] and len(extra) >= 2:
        with open(extra[1]) as source:
            jvm += [line.strip() for line in source if line.strip()]
        extra = extra[2:]
    with open(os.path.join(root, "launch.json")) as source:
        launch = json.load(source)
    manifest = launch["manifest"]
    version, loader = launch["version"], launch["loader"]
    game = os.path.join(root, "game")
    natives = os.path.join(root, "natives")
    os.makedirs(game, exist_ok=True)
    os.makedirs(natives, exist_ok=True)
    loader_root = os.path.join(game, "labymod-neo")
    substitutions = {
        "natives_directory": natives, "launcher_name": "labymod-launcher", "launcher_version": "3.2.4",
        "classpath": os.pathsep.join(launch["classPath"]), "classpath_separator": os.pathsep,
        "library_directory": os.path.join(root, "libraries"),
        "auth_player_name": PLAYER, "version_name": version, "game_directory": game,
        "assets_root": os.path.join(root, "assets"), "assets_index_name": manifest["assetIndex"]["id"],
        "auth_uuid": offline_uuid(PLAYER),
        "auth_access_token": "0", "clientid": "0", "auth_xuid": "0", "user_type": "msa", "version_type": "release",
        "user_properties": "{}",
    }
    args = manifest.get("arguments", {})
    jvm_args = arguments(args.get("jvm", []), substitutions)
    if not jvm_args:
        jvm_args = ["-Djava.library.path=" + os.path.join(natives, "java"), "-cp", substitutions["classpath"]]
    loaders = list(LOADERS)
    # What the launcher adds (its f6e): LabyMod's folders, the loader the instance runs, and the other loaders' addons
    # hidden.
    labymod = [
        "-Duser.dir=" + game,
        "-Dnet.labymod.launcher=labymod-launcher",
        "-Dnet.labymod.assets-dir=" + os.path.join(root, "assets", "labymod"),
        "-Dnet.labymod.addons-dir=" + os.path.join(root, "addons"),
    ] + ["-Dnet.labymod.%s-dir=%s" % (name, os.path.join(loader_root, name)) for name in loaders] + [
        "-Dnet.labymod.hide-addons=" + ",".join(LOADERS.values()),
        "-Dnet.labymod.mod-loader=" + loader,
        "-Dnet.labymod.additional-addons=" + LOADERS[loader],
        "-Dnet.labymod.unsupported-addons=" + ",".join(LOADERS[name] for name in loaders if name != loader),
    ]
    if launch.get("logging"):
        labymod.append(manifest["logging"]["client"]["argument"].replace("${path}", launch["logging"]))
    game_args = arguments(args.get("game", []), substitutions) if args.get("game") else \
        [item for part in manifest.get("minecraftArguments", "").split() for item in arguments([part], substitutions)]
    full = [launch["java"], "-Xmx3G"] + labymod + jvm + jvm_args + [manifest["mainClass"]] + game_args + \
        ["--width", "854", "--height", "480"] + extra
    print("\n".join(full))


def mods(root):
    """The loader's mods folder inside <dir>, where stage 0 goes."""
    with open(os.path.join(os.path.abspath(root), "launch.json")) as source:
        launch = json.load(source)
    print(os.path.join(os.path.abspath(root), "game", "labymod-neo", launch["loader"], launch["version"], "mods"))


def main(argv):
    if len(argv) >= 4 and argv[0] == "fetch":
        fetch(argv[1], argv[2], argv[3])
    elif argv == ["targets"]:
        targets()
    elif len(argv) >= 2 and argv[0] == "command":
        command(argv[1], argv[2:])
    elif len(argv) == 2 and argv[0] == "mods":
        mods(argv[1])
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
