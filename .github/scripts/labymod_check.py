#!/usr/bin/env python3
"""Checks a LabyMod run with the patch, from outside the game.

  labymod_check.py <dir> <prometheus folder> [seconds] [--run <command file> <output file>]
                   [--junit <file> <name>] [--coverage <jacococli.jar> <exec file>] [--self-test]

<dir> is the folder labymod_client.py fetched into. With --run it starts the game itself, from <command file>
(labymod_client.py command's output, one argument per line), with its output in <output file>, under Xvfb on Linux
without a display, with Mesa's software OpenGL picked where it's installed, and stops it once the check is done or the
game exits. Otherwise it only watches a game started elsewhere. With --junit it also writes the checks as JUnit XML,
one test case each, in a test suite called <name>. With --coverage it fetches the JaCoCo agent's data from the game
(started with output=tcpserver on 127.0.0.1:%d) into <exec file> before stopping it: the game is killed, so the agent
never writes it on exit.

With --run and --self-test it starts the game twice, with the patch's self test (SelfTest.java), which hands LabyMod
the items LabyConnect sends an account that owns one cosmetic and one emote: CI games sign in to nothing. The first
launch (-Dprometheus.labyclient.selftest=write) does what a player does in the wardrobe and on the emote wheel, through
LabyMod's own code; the second (read), in the same folders, has to restore it. The second launch's output and coverage go next to
the first's, with "-relaunch" in their names, its agent on the next port (the first's may not be free yet), and its
checks are named "relaunch: ...". Each launch is judged on the lines it added to labyclient.log.

With --run, a JVM crash writes its report (hs_err_pid<pid>.log) to <dir>. A game that crashes in native code
(Windows' access violation) before the patch started is started once more: on Windows runners games sometimes do while
opening their window. The crashed launch's output is kept, with "-crash" in its name.

Waits up to [seconds] (300 by default) for the run to show, then passes or fails:
  - the core started the patch, and the patch lifted LabyMod's transform exclusion;
  - with --self-test: the patch unlocked cosmetics and emotes from the items, granted LabyMod+, the first launch's
    changes were saved and accepted, and the second launch's unlock restored them;
  - the patch logged no WARN or ERROR (a mixin LabyMod loaded too early is one).
Exits 0 when all hold, 1 otherwise, with each check on its own line (and in $GITHUB_STEP_SUMMARY on Actions).
"""
import os
import re
import shutil
import signal
import subprocess
import sys
import time
from xml.sax.saxutils import escape, quoteattr

# Where the game's JaCoCo agent serves its data (-javaagent:jacocoagent.jar=output=tcpserver,port=...).
JACOCO_PORT = 6300
# A Windows process's exit code when it dies of an access violation (EXCEPTION_ACCESS_VIOLATION).
ACCESS_VIOLATION = 0xC0000005
SELF_TEST = "prometheus.labyclient.selftest"

# labyclient.log's lines (Wardrobe.java, SelfTest.java): what each check looks for.
STARTED = [
    ("the core started the patch", r" patch: initialized on "),
    ("LabyMod's transform exclusion lifted", r" transform exclusion of net\.labymod\.core\.: lifted on "),
]
UNLOCKED = r" user items: labyconnect sent 1 cosmetics and 1 emotes, unlocked ([1-9]\d*) cosmetics \((\d+) worn\) and ([1-9]\d*) emotes"
COMMON = [
    ("the self test handed LabyMod an account's items", r" self test: handed LabyMod the items of an account that owns one cosmetic and one emote"),
    ("every cosmetic and emote unlocked", UNLOCKED),
    ("the variants LabyConnect sent found", r" variants: labyconnect sent 1 option lists, for 1 of the \d+ unlocked cosmetics with a variant option \(1 with a choice\)"),
    ("LabyMod+ granted and shown", r" labymod\+: granted \(groups \[10(, 0)?\], rank shown 10\)"),
]
# The steps SelfTest.java takes in each launch, by the names it logs them with.
WRITE = [(name, r" self test: passed: %s$" % name) for name in (
    "items a catalog loads late are unlocked",
    "wearing a cosmetic",
    "taking a cosmetic off",
    "wearing a cosmetic with variants",
    "wearing a cosmetic again",
    "picking a variant",
    "picking the player a cosmetic shows",
    "rearranging the emote wheel",
    "leaving owned items to LabyConnect",
    "keeping everything through a profile push",
)] + [
    ("the texture of a cosmetic worn again reloaded", r" cosmetic \d+ \(.*\): put back on "),
    ("the texture of a cosmetic showing another player reloaded", r" cosmetic \d+ \(.*\): shows another player's skin "),
    ("done", r" self test: write done"),
]
READ = [(name, r" self test: passed: %s$" % name) for name in (
    "the worn cosmetic is back, with its variant",
    "the cosmetic taken off stays off",
    "the emote wheel's order is back",
)] + [
    ("the unlock wore the saved cosmetic", UNLOCKED.replace(r"\((\d+) worn\)", r"\(([1-9]\d*) worn\)")),
    ("done", r" self test: read done"),
]


def read(path):
    try:
        with open(path, encoding="utf-8", errors="replace") as source:
            return source.read().splitlines()
    except OSError:
        return []


def found(log, pattern):
    return any(re.search(pattern, line) for line in log)


def log_start(folder):
    """Where a launch's lines start in labyclient.log: its length and first line now."""
    log = read(os.path.join(folder, "logs", "labyclient.log"))
    return len(log), log[0] if log else None


def results(folder, start=(0, None), mode=None):
    log = read(os.path.join(folder, "logs", "labyclient.log"))
    # A launch that starts the log anew (its first line differs) wrote all of it.
    length, first = start
    if log and log[0] == first:
        log = log[length:]
    expected = list(STARTED)
    if mode:
        expected += [("self test: " + name, pattern) for name, pattern in COMMON]
        expected += [("self test: " + name, pattern) for name, pattern in (WRITE if mode == "write" else READ)]
    checks = [(name, found(log, pattern)) for name, pattern in expected]
    problems = [line for line in log if " WARN " in line or " ERROR " in line]
    checks.append(("the patch logged no WARN or ERROR", not problems))
    return checks, problems


def start_game(command_file, output_file, cwd, jvm=(), port=JACOCO_PORT):
    with open(command_file, encoding="utf-8") as source:
        args = [line.rstrip("\r\n") for line in source if line.strip()]
    # The first argument is Java: JVM options go right after it. A crash's report goes where CI uploads it from.
    error_file = "-XX:ErrorFile=" + os.path.join(os.path.abspath(cwd), "hs_err_pid%p.log")
    args = args[:1] + [error_file] + list(jvm) + args[1:]
    # A relaunch's agent can't have the first game's port: it may not be free yet, and the agent then stops the JVM.
    agent = "port=%d" % JACOCO_PORT
    args = [arg.replace(agent, "port=%d" % port) if arg.startswith("-javaagent:") else arg for arg in args]
    env = dict(os.environ, LIBGL_ALWAYS_SOFTWARE="1", GALLIUM_DRIVER="llvmpipe")
    if sys.platform.startswith("linux") and not os.environ.get("DISPLAY"):
        if not shutil.which("xvfb-run"):
            raise SystemExit("no display and no xvfb-run")
        # LWJGL 2 (1.12.2 and older) lists display modes with the xrandr command, so RANDR must be on.
        args = ["xvfb-run", "-a", "-s", "-screen 0 1280x720x24 +extension GLX +extension RANDR +render"] + args
        # Minecraft 26.3+ opens its window with SDL3, which needs EGL: Xvfb's GLX visuals aren't sRGB-capable.
        env["SDL_VIDEO_FORCE_EGL"] = "1"
    flags = {"creationflags": subprocess.CREATE_NEW_PROCESS_GROUP} if os.name == "nt" else {"start_new_session": True}
    game_dir = os.path.join(cwd, "game")
    os.makedirs(game_dir, exist_ok=True)
    output = open(output_file, "w", encoding="utf-8", errors="replace")
    return subprocess.Popen(args, stdout=output, stderr=subprocess.STDOUT, cwd=game_dir, env=env, **flags)


def stop_game(game):
    if game.poll() is not None:
        return
    if os.name == "nt":
        subprocess.run(["taskkill", "/F", "/T", "/PID", str(game.pid)], stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL)
    else:
        try:
            os.killpg(game.pid, signal.SIGKILL)
        except OSError:
            pass
    game.wait()


def option(argv, name):
    """Takes "<name> <a> <b>" out of argv; returns the two values, or None."""
    if name not in argv:
        return None
    at = argv.index(name)
    if len(argv) < at + 3:
        raise SystemExit(__doc__ % JACOCO_PORT)
    values = argv[at + 1:at + 3]
    del argv[at:at + 3]
    return values


def dump_coverage(jacococli, destination, port=JACOCO_PORT):
    """Fetches the agent's data; a game that never started the agent leaves no file, which CI reports."""
    try:
        subprocess.run(["java", "-jar", jacococli, "dump", "--address", "127.0.0.1", "--port", str(port),
                        "--destfile", destination, "--retry", "3"], stdout=subprocess.DEVNULL,
                       stderr=subprocess.STDOUT, timeout=60)
    except (OSError, subprocess.SubprocessError) as e:
        print("Could not fetch the game's coverage: %s" % e)


def write_junit(path, suite, checks, details):
    cases = []
    for name, ok in checks:
        case = "  <testcase classname=%s name=%s>" % (quoteattr(suite), quoteattr(name))
        if not ok:
            case += "\n    <failure message=%s>%s</failure>\n  " % (quoteattr("FAIL " + name), escape(details))
        cases.append(case + "</testcase>")
    failures = sum(1 for _, ok in checks if not ok)
    with open(path, "w", encoding="utf-8") as out:
        out.write('<?xml version="1.0" encoding="UTF-8"?>\n')
        out.write('<testsuite name=%s tests="%d" failures="%d" errors="0" skipped="0">\n'
                  % (quoteattr(suite), len(checks), failures))
        out.write("\n".join(cases) + "\n</testsuite>\n")


def suffixed(path, suffix):
    stem, ext = os.path.splitext(path)
    return stem + suffix + ext


def launch(root, folder, seconds, run, coverage, mode, suffix, port=JACOCO_PORT):
    """Starts the game (with --run) or watches one, once more if it crashes in native code before the patch started."""
    checks, lines, crashed = attempt(root, folder, seconds, run, coverage, mode, suffix, port)
    if not crashed:
        return checks, lines
    output = suffixed(run[1], suffix)
    os.replace(output, suffixed(output, "-crash"))
    checks, more, _ = attempt(root, folder, seconds, run, coverage, mode, suffix, port)
    return checks, ["Crashed before the patch started, started again:"] + ["  " + line for line in lines] + more


def attempt(root, folder, seconds, run, coverage, mode, suffix, port):
    """One launch, until its checks settle; returns them, its report lines and whether it crashed before the patch."""
    game = None
    start = log_start(folder)
    deadline = time.time() + seconds
    output = suffixed(run[1], suffix) if run else None
    if run:
        jvm = ["-D%s=%s" % (SELF_TEST, mode)] if mode else []
        game = start_game(run[0], output, root, jvm, port)
    try:
        while True:
            checks, problems = results(folder, start, mode)
            settled = all(ok for _, ok in checks) or bool(problems)
            if settled or time.time() > deadline or (game is not None and game.poll() is not None):
                break
            time.sleep(2)
    finally:
        exited = game is not None and game.poll() is not None
        if game is not None:
            if coverage and not exited:
                dump_coverage(coverage[0], suffixed(coverage[1], suffix), port)
            stop_game(game)

    lines = ["%s %s" % ("PASS" if ok else "FAIL", name) for name, ok in checks]
    if exited:
        lines.append("The game exited early, with code %s; the last causes in its output:" % game.returncode)
        causes = [line.strip() for line in read(output) if "Caused by" in line or "Exception" in line]
        lines += ["  " + line[:300] for line in causes[-5:]]
    lines += ["  " + line for line in problems[:20]]
    started = dict(checks)["the core started the patch"]
    crashed = exited and game.returncode & 0xFFFFFFFF == ACCESS_VIOLATION and not started
    return checks, lines, crashed


def main(argv):
    argv = list(argv)
    run = option(argv, "--run")
    junit = option(argv, "--junit")
    coverage = option(argv, "--coverage")
    self_test = "--self-test" in argv
    if self_test:
        argv.remove("--self-test")
    if len(argv) < 2 or (self_test and not run):
        raise SystemExit(__doc__ % JACOCO_PORT)
    root, folder = os.path.abspath(argv[0]), os.path.abspath(argv[1])
    seconds = float(argv[2]) if len(argv) > 2 else 300

    checks, lines = launch(root, folder, seconds, run, coverage, "write" if self_test else None, "")
    if self_test:
        relaunch, more = launch(root, folder, seconds, run, coverage, "read", "-relaunch", JACOCO_PORT + 1)
        checks += [("relaunch: " + name, ok) for name, ok in relaunch]
        lines += ["Relaunched:"] + ["  " + line for line in more]

    print("\n".join(lines))
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write("```\n" + "\n".join(lines) + "\n```\n")
    if junit:
        write_junit(junit[0], junit[1], checks, "\n".join(lines))
    return 0 if all(ok for _, ok in checks) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
