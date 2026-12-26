#!/usr/bin/env python3
"""Downloads LabyMod's latest production build, for compiling and testing against (never shipped).

  fetch_labymod.py <dir>

Writes <dir>/labymod.mock.jar (LabyMod's one jar, for every Minecraft version), the Laby libraries the patch uses
(<dir>/<artifact>.jar) and <dir>/labymod.txt (version and commit). Everything comes from LabyMod's public release API,
which the LabyMod launcher downloads from too, and is checked against the sha1 LabyMod publishes for it.
"""
import hashlib
import json
import os
import sys
import time
import urllib.request

API = "https://releases.r2.labymod.net/api/v1"
# The Laby libraries the patch compiles against, besides LabyMod's own jar.
LIBRARIES = ["net.laby:labylib-cosmetics", "net.laby:labylib-bedrock", "net.laby:labylib-core",
             "net.laby:labylib-http-validation", "net.laby:labylib-labyconnect", "net.laby:labyconnect-protocol"]
USER_AGENT = "prometheus-labyclient-ci"


def fetch(url):
    for attempt in range(4):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(request, timeout=120) as response:
                return response.read()
        except OSError as error:
            if attempt == 3:
                raise SystemExit("cannot download %s: %s" % (url, error))
            time.sleep(5 * (attempt + 1))


def save(url, sha1, path):
    data = fetch(url)
    actual = hashlib.sha1(data).hexdigest()
    if actual != sha1:
        raise SystemExit("%s: sha1 %s, LabyMod publishes %s" % (url, actual, sha1))
    with open(path, "wb") as out:
        out.write(data)
    print("%s (%d bytes, sha1 ok)" % (path, len(data)))


def main(argv):
    if len(argv) != 1:
        raise SystemExit(__doc__)
    out = argv[0]
    os.makedirs(out, exist_ok=True)
    latest = json.loads(fetch(API + "/manifest/production/latest.json"))
    commit = latest["commitReference"]
    save("%s/download/labymod4/production/%s.jar" % (API, commit), latest["sha1"], os.path.join(out, "labymod.mock.jar"))

    libraries = json.loads(fetch("%s/libraries/production/%s.json" % (API, commit)))["libraries"]
    for wanted in LIBRARIES:
        found = [lib for lib in libraries if lib["name"].rsplit(":", 1)[0] == wanted]
        if len(found) != 1:
            raise SystemExit("%s: %d entries in LabyMod's libraries" % (wanted, len(found)))
        save(found[0]["url"], found[0]["sha1"], os.path.join(out, wanted.split(":")[1] + ".jar"))

    with open(os.path.join(out, "labymod.txt"), "w", newline="\n") as info:
        info.write("version=%s\ncommit=%s\n" % (latest["labyModVersion"], commit))
    print("LabyMod %s (%s)" % (latest["labyModVersion"], commit))


if __name__ == "__main__":
    main(sys.argv[1:])
