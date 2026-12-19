# minecraft-labyclient

A [Prometheus](https://github.com/prometheusreengineering/prometheus-minecraft) patch for LabyMod (Laby Client) that
unlocks every cosmetic and emote in your game.

[![Download Count](https://img.shields.io/github/downloads/prometheusreengineering/minecraft-labyclient/total?style=for-the-badge)](https://github.com/prometheusreengineering/minecraft-labyclient/releases/)
[![Discord](https://img.shields.io/discord/1197794960985043034?style=for-the-badge&label=Discord&color=rgb(88%2C%20101%2C%20242)%20)](https://discord.gg/BFDWmPfmXg)
[![Unit tests](https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2Fprometheusreengineering%2Fminecraft-labyclient%2Fbadges%2Funit-tests.json&style=for-the-badge)](https://github.com/prometheusreengineering/minecraft-labyclient/actions/workflows/in-game.yml)
[![In game](https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2Fprometheusreengineering%2Fminecraft-labyclient%2Fbadges%2Fgames.json&style=for-the-badge)](https://github.com/prometheusreengineering/minecraft-labyclient/actions/workflows/in-game.yml)
[![Coverage](https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2Fprometheusreengineering%2Fminecraft-labyclient%2Fbadges%2Fcoverage.json&style=for-the-badge)](https://github.com/prometheusreengineering/minecraft-labyclient/actions/workflows/in-game.yml)

## Compatibility

LabyMod 4, on the Minecraft versions it runs with **Fabric, Forge or NeoForge** (set the mod loader in the LabyMod
launcher's instance settings). The Prometheus loader is a mod, so a Laby Client instance without a mod loader can't
load it.

> [!IMPORTANT]
> This repo's releases aren't for you to download: they're for the
> [Prometheus loader](https://github.com/prometheusreengineering/prometheus-minecraft/releases/latest), which installs
> them for you.

## Features

- **Every cosmetic and emote unlocked**: everything in LabyMod's shop shows in your wardrobe and emote screens, ready to
  wear, customize and put on your emote wheel.
- **LabyMod+ in your game**: every page of the emote wheel, and the gold LabyMod+ badge by your name and in the tab
  list (a staff, partner or VIP rank you have stays the one shown). Only you see the badge. Features LabyMod's servers
  enforce (world sharing slots, party seats) stay as your account has them.
- **What you wear is saved**: the unlocked cosmetics you wear, their options and your emote wheel stay on this computer
  across restarts, since LabyMod's servers only save items you own. Items you own keep syncing as usual.
- **Safe across LabyMod updates**: if an update changes something Prometheus hooks into, that part is skipped instead
  of crashing your game.

> [!NOTE]
> Everything is unlocked in your game only. LabyMod's servers never hear about the unlocked items you wear or the
> emotes you play, so other players don't see them. LabyMod needs you signed in to LabyConnect (with a Microsoft
> account) to show your items at all.

## Files

Prometheus keeps its files in one folder, shared by every instance and launcher:

| OS      | Folder                                                 |
|:--------|--------------------------------------------------------|
| Windows | `%APPDATA%\.minecraft\prometheus`                      |
| macOS   | `~/Library/Application Support/prometheus`             |
| Linux   | `~/.local/share/prometheus`, or under `$XDG_DATA_HOME` |

To use another folder, set the `PROMETHEUS_FOLDER` environment variable. Inside it:

| File                       | What it holds                                                                  |
|:---------------------------|--------------------------------------------------------------------------------|
| `labyclient/wardrobe.json` | The unlocked cosmetics you wear, their options, and your emote wheel.          |
| `logs/labyclient.log`      | What Prometheus did, and anything it had to skip. Attach it to bug reports.    |

## Disclaimer

This project is intended for educational purposes only. We are not responsible for any damage caused by this project.

Prometheus is not affiliated with or endorsed by LabyMedia GmbH or LabyMod's developers. LabyMod and its cosmetics
belong to their owners. Using Prometheus may go against LabyMod's terms of service: you use it at your own risk,
including to your LabyMod account.

## License

AGPL-3.0-or-later © Prometheus Reengineering
