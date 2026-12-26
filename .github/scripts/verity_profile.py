#!/usr/bin/env python3
"""Writes the Verity profile a CI job runs: verity.json with a game for every version and loader LabyMod ships.

  verity_profile.py [<target>...]

Run from the repository root, with target/ (the patch), loader/ (stage 0, the core and patches.json) and replay/
(minecraft-labyclient-data's snapshot) from the build job already downloaded. The targets are the snapshot's
labymod_client.py's (1.21.8-fabric), all of them by default. The ones named are also downloaded, into laby/, with
labyclient-redirect.jar put first on their class path: a test job names the ones it runs, and planning needs none.

The game only gets stage 0 (verity.json's mods); the core and the patch come from the paths below, as
-Dprometheus.core.path and -Dprometheus.patch.minecraft-labyclient.path, and the core reads patches.json from the
prometheus folder's cache, offline, so a run never asks GitHub for anything.

Each game gets its own prometheus folder: ./prometheus is copied to .prometheus in its game directory, which
-Dprometheus.folder names. Verity runs several games at once on a runner, and with one shared folder a game's saves
overwrite another's between its save and check.

With jacoco/jacocoagent.jar present (the test jobs download it), every game also runs with the JaCoCo agent, measuring
the patch's classes into coverage/game.exec; verity/Coverage writes it before Verity stops the game. LabyMod's class
loader changes the patch's bytecode, so the agent keeps the classes as each game ran them in coverage/classes: the data
only matches those (game_coverage.py, from prometheusreengineering/.github).
"""
import glob
import json
import os
import shutil
import subprocess
import sys

CLIENT = "replay/labymod_client.py"
PACKAGE = "ing.prometheusreengineer.minecraft.labyclient"
FOLDER = ".prometheus"


def labymod_client(*arguments):
    return subprocess.run([sys.executable, "-I", CLIENT, *arguments], check=True, stdout=subprocess.PIPE,
                          text=True).stdout


def fetch(targets):
    print(labymod_client("fetch", "laby", *targets), end="")
    shutil.copy("replay/labyclient-redirect.jar", "laby/labyclient-redirect.jar")
    for target in targets:
        path = "laby/%s.json" % target
        with open(path, encoding="utf-8") as source:
            client = json.load(source)
        client["classpath"].insert(0, "labyclient-redirect.jar")
        with open(path, "w", encoding="utf-8") as out:
            json.dump(client, out, indent=1)


def main(names):
    targets = json.loads(labymod_client("targets"))
    if names:
        targets = [target for target in targets if "%(minecraft)s-%(loader)s" % target in names]
        if len(targets) != len(set(names)):
            raise SystemExit("LabyMod doesn't ship all of %s" % ", ".join(names))
        fetch(names)
    root = os.getcwd().replace(os.sep, "/")
    patch, = glob.glob("target/prometheus-*-labyclient.jar")
    os.makedirs("prometheus/cache", exist_ok=True)
    shutil.copy("loader/patches.json", "prometheus/cache/patches.json")

    with open("verity.json", encoding="utf-8") as source:
        profile = json.load(source)
    profile["targets"] = [dict(target, client="laby/%(minecraft)s-%(loader)s.json" % target) for target in targets]
    profile["files"] = [{"from": "prometheus", "to": FOLDER}] + [
        {"from": "laby/game-" + loader, "to": ".", "loaders": [loader]}
        for loader in sorted({target["loader"] for target in targets})]
    profile["jvm"]["args"] += [
        "-Dprometheus.folder=" + FOLDER,
        "-Dprometheus.offline=true",
        "-Dprometheus.core.path=%s/loader/prometheus-core.jar" % root,
        "-Dprometheus.patch.minecraft-labyclient.path=%s/%s" % (root, patch.replace(os.sep, "/")),
    ]
    if os.path.isfile("jacoco/jacocoagent.jar"):
        os.makedirs("coverage", exist_ok=True)
        # inclnolocationclasses: the game's class loader defines the patch's classes without a code source
        profile["jvm"]["args"].append(
            "-javaagent:{0}/jacoco/jacocoagent.jar=destfile={0}/coverage/game.exec,append=true,"
            "classdumpdir={0}/coverage/classes,inclnolocationclasses=true,includes={1}.*,excludes={1}.shadow.*"
            .format(root, PACKAGE))
    with open("verity.json", "w", encoding="utf-8") as out:
        json.dump(profile, out, indent=2)


if __name__ == "__main__":
    main(sys.argv[1:])
