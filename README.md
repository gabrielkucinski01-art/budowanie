# BuildBot — Fabric 1.21.4

Client-side BuildBot port prepared from the supplied source ZIP.

## Build with GitHub Actions
Upload the **contents** of this folder to the root of your GitHub repository. Keep `.github/workflows/build.yml` at that exact path.
Open **Actions** and run **Build BuildBot - Fabric 1.21.4**. Download the `BuildBot-Fabric-1.21.4` artifact after a successful run.

## Requirements
- Minecraft 1.21.4
- Java 21
- Fabric Loader 0.16.9 or newer
- Fabric API for Minecraft 1.21.4

## Controls
- `C` opens the BuildBot screen.
- `/set 1` through `/set 4` mark the build area.
- `/build start`, `/build stop`, `/build status`.

Do not install alongside another mod that registers the same `/set` client command unless you have checked for conflicts.

The source was adapted for the 1.21.4 keybinding API. GitHub Actions must still confirm that all source calls compile against 1.21.4.
