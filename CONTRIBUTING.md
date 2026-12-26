# Contributing

Want help contributing? Join the [Discord](https://discord.gg/BFDWmPfmXg)!

## Code Contributions

The patch has no loader entry points or mod metadata: the [Prometheus loader](https://github.com/prometheusreengineering/prometheus-minecraft) adds the jar to the game's class path, registers `prometheus.labyclient.mixins.json` and calls [`PrometheusLabyClient`](src/main/java/ing/prometheusreengineer/minecraft/labyclient/PrometheusLabyClient.java) (declared in `META-INF/services`). That runs before LabyMod's classes load, so it must never touch them. Everything else happens in the mixins, when LabyMod loads its catalogs, receives the player's items from LabyConnect, or is about to send a change back.

Please use [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/) in your pull request titles.

### Building and testing

You need JDK 25 and Maven (`nix develop` provides both), plus Python 3. LabyMod's classes are Java 25 bytecode, so
nothing older can read them; the code itself targets Java 8. Prometheus compiles against LabyMod's latest production
build at `lib/labymod.mock.jar`, with the Laby libraries it uses next to it. This downloads them, checking each
against the sha1 LabyMod publishes:

```bash
python3 .github/scripts/fetch_labymod.py lib
mvn -B package
```

`mvn package` builds `target/prometheus-*-labyclient.jar`, runs the unit tests, and writes a coverage report to
`target/site/jacoco`. Among the tests, `MixinTargetsTest` checks every mixin target against LabyMod's bytecode; LabyMod
ships one jar for every Minecraft version, so that covers them all.

On every pull request, CI also starts the patch in game, with the latest LabyMod, on every Minecraft version and loader
it ships, on Linux and Windows ([Verity](https://github.com/prometheusreengineering/verity)). The games play signed in
to a recorded session of LabyMod's real server
([minecraft-labyclient-data](https://github.com/prometheusreengineering/minecraft-labyclient-data)), so pull requests
from forks run it too. The Tests, Games and Coverage checks on the pull request show the results, and the Coverage check
marks the lines your change added that nothing ran.

### Running it in game

1. In the LabyMod launcher, give an instance a mod loader (Fabric, Forge or NeoForge) and start it once, so LabyMod
   creates its `mods` folder: `%APPDATA%\LabyMod\instances\<instance>\loader\<loader>\<version>\mods` on Windows.
2. Put the [Prometheus loader](https://github.com/prometheusreengineering/prometheus-minecraft/releases/latest) jar in
   that folder.
3. In the instance's settings, add this to its JVM arguments, so the loader takes your build instead of downloading the
   released patch:
   ```
   -Dprometheus.patch.minecraft-labyclient.path=<this repo>/target/prometheus-<version>-labyclient.jar
   ```
   Add `-Dprometheus.debug=true` for debug lines too.
4. Start the game. The patch logs to `logs/labyclient.log` in the Prometheus folder (`%APPDATA%\.minecraft\prometheus`
   on Windows, `~/Library/Application Support/prometheus` on macOS, `~/.local/share/prometheus` on Linux), and keeps
   its files in `labyclient/` next to it.

Remove the argument afterwards, or the loader keeps loading that jar.

### Mixins

[CLAUDE.md](CLAUDE.md) has the details; the rules that matter most:

- List every mixin in `src/main/resources/prometheus.labyclient.mixins.json`, in the package that mirrors its target's.
- LabyMod's class loader runs no transformer on `net.labymod.core.` (or `net.labymod.api.`) classes. The mixin
  plugin lifts the `net.labymod.core.` exclusion when the config loads; a target outside it gets no mixins.
- The jar's `Automatic-Module-Name` must have no dot: LabyMod's Forge and NeoForge addons use it as a mod id inside
  method names, and a dot there crashes the game.
- A LabyMod update must never crash the game. Wrap every handler body in
  `try { ... } catch (RuntimeException | LinkageError e) { Problems.report("what it does", e); }`. Mixins and
  injections that no longer fit are skipped and reported.

### Releasing

Write the release notes in `.github/release-notes/v<version>.md` (in [the pattern every release follows](https://github.com/prometheusreengineering/.github/blob/main/RELEASE_NOTES.md)), bump the version in `pom.xml` (`<version>-labyclient`),
commit, then push a tag like `v1.1.0`. The release workflow builds and tests that version (the tag sets it) and creates
the GitHub release with the jar and those notes (GitHub's generated ones if the file is missing). The loader takes the
first `.jar` of the latest release, so a release has exactly that one jar.

### AI

The use of AI-generated code is allowed so long as
 - It is used alongside human-generated code (fully vibe-coded PRs are not allowed)
 - You are the one creating and discussing the PR. We do not want to talk to your agent.
 - You are able to explain the code your agent has written as if you wrote it.
