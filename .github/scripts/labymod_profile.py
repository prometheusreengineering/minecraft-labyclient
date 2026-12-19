#!/usr/bin/env python3
"""Puts the Prometheus loader and this patch into a LabyMod folder labymod_client.py fetched.

  labymod_profile.py <dir> <patch jar> <loader dir>

<loader dir> holds stage 0 (prometheus-*-minecraft.jar), prometheus-core.jar and patches.json, as prometheus-minecraft
builds them. The game only gets stage 0, in the mods folder of the loader the game runs (labymod_client.py mods). The
core and the patch come from their paths, given as JVM arguments in <dir>/prometheus.args (for labymod_client.py
command --jvm), with the prometheus folder at <dir>/prometheus: the core reads patches.json from its cache, offline,
and the patch saves there, never in a real Prometheus folder.

Until prometheus-minecraft's patches.json lists this patch, its entry is added to the cached copy here, the way it
will be listed there (classPaths names a LabyMod class that is never a mixin target: the core loads it untransformed).
"""
import glob
import json
import os
import shutil
import subprocess
import sys

REPOSITORY = "minecraft-labyclient"
ENTRY = {"name": "LabyMod", "classPaths": ["net.labymod.api.Laby"], "repositoryName": REPOSITORY}


def main(argv):
    if len(argv) != 3:
        raise SystemExit(__doc__)
    root, patch, loader = (os.path.abspath(path) for path in argv)
    stage0 = glob.glob(os.path.join(loader, "prometheus-*-minecraft.jar"))
    if len(stage0) != 1:
        raise SystemExit("expected one stage 0 jar in %s, found %s" % (loader, stage0))

    mods = subprocess.run([sys.executable, "-I", os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                                             "labymod_client.py"), "mods", root],
                          check=True, capture_output=True, text=True).stdout.strip()
    shutil.rmtree(mods, ignore_errors=True)
    os.makedirs(mods)
    shutil.copy(stage0[0], mods)

    folder = os.path.join(root, "prometheus")
    os.makedirs(os.path.join(folder, "cache"), exist_ok=True)
    with open(os.path.join(loader, "patches.json"), encoding="utf-8") as source:
        patches = json.load(source)
    if not any(patch_entry.get("repositoryName") == REPOSITORY for patch_entry in patches):
        patches.append(ENTRY)
        print("patches.json has no %s entry yet: added %s" % (REPOSITORY, json.dumps(ENTRY)))
    with open(os.path.join(folder, "cache", "patches.json"), "w", encoding="utf-8") as out:
        json.dump(patches, out, indent=2)

    with open(os.path.join(root, "prometheus.args"), "w") as out:
        out.write("\n".join([
            "-Dprometheus.folder=" + folder,
            "-Dprometheus.offline=true",
            "-Dprometheus.core.path=" + os.path.join(loader, "prometheus-core.jar"),
            "-Dprometheus.patch.%s.path=%s" % (REPOSITORY, patch),
        ]) + "\n")
    print("%s in %s, core and patch from their paths, prometheus folder %s" % (os.path.basename(stage0[0]), mods,
                                                                             folder))


if __name__ == "__main__":
    main(sys.argv[1:])
