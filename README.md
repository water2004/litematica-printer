# Litematica Printer 4th

[简体中文](README_zh.md)

[![GitHub release](https://img.shields.io/github/v/release/water2004/litematica-printer?include_prereleases)](https://github.com/water2004/litematica-printer/releases)
[![Minecraft](https://img.shields.io/badge/Minecraft-26.1.2%20%7C%2026.2%20%7C%2026.3%20%7C%2026.4-blue)](#download)
[![License](https://img.shields.io/badge/license-AGPL--3.0-green)](LICENSE.md)

> [!IMPORTANT]
> This is the fourth-revision fork of [BiliXWhite/litematica-printer](https://github.com/BiliXWhite/litematica-printer). This repository has its own releases, compatibility range, issue tracker, and documentation. Download this fork only from the [water2004/litematica-printer Releases page](https://github.com/water2004/litematica-printer/releases).

Litematica Printer 4th is a client-side Fabric extension for [Litematica](https://modrinth.com/mod/litematica). It continuously discovers unfinished schematic positions and processes them through a bounded, multithreaded producer-consumer scheduler. Printing, filling, spawn proofing, fluid removal, and bedrock breaking are independent modes.

## Star History

<a href="https://www.star-history.com/?repos=water2004%2Flitematica-printer&type=date&legend=top-left">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=water2004/litematica-printer&type=date&theme=dark&legend=top-left" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=water2004/litematica-printer&type=date&legend=top-left" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=water2004/litematica-printer&type=date&legend=top-left" />
 </picture>
</a>

## Download

Download the jar matching your Minecraft version from [GitHub Releases](https://github.com/water2004/litematica-printer/releases):

| Minecraft | Release artifact |
| --- | --- |
| 26.1.2 | `litematica-printer-<version>+26.1.2.jar` |
| 26.2 | `litematica-printer-<version>+26.2.jar` |
| 26.3 | `litematica-printer-<version>+26.3.jar` |
| 26.4 | `litematica-printer-<version>+26.4.jar` |

These four Minecraft versions are built and tested. The upstream project and this fork use the same mod id, `litematica-printer`, so do not install both at the same time.

Back up important worlds and inventories before using automated placement or breaking features.

## Requirements

Install these client-side dependencies for the same Minecraft version:

- [Fabric Loader](https://fabricmc.net/use/installer/)
- [Fabric API](https://modrinth.com/mod/fabric-api)
- [MaLiLib](https://modrinth.com/mod/malilib)
- [Litematica](https://modrinth.com/mod/litematica)

The tested baselines are MaLiLib `0.28.8` with Litematica `0.27.9` on Minecraft 26.1.2, MaLiLib `0.29.2` with Litematica `0.28.3` on 26.2, MaLiLib `0.30.1` with Litematica `0.29.0` on 26.3, and MaLiLib `0.31.0` with Litematica `0.30.0` on 26.4. Compatible newer Litematica releases may also work within the declared Minecraft range.

The optional integration tests on 26.4 use ChainVeinFabric `4.2.0` and Quick Shulker `4.0.1+26.4`.

## Optional integrations

The base placement, filling, and fluid-removal features do not require the integrations below.

| Integration | What it enables |
| --- | --- |
| [ChainVeinFabric](https://github.com/water2004/ChainVeinFabric) | Break wrong or extra blocks and perform ice-to-water jobs. A client installation is enough for basic breaking; server-only ChainVein features require server support. |
| [Quick Shulker](https://github.com/water2004/quickshulker) | Retrieve required materials from carried shulker boxes. The direct screen-independent protocol is used when supported; the legacy screen path remains isolated for compatible older releases. Use matching Quick Shulker client and server versions. |
| AxShulkers or TakeItOut | Alternative server-backed shulker material sources selectable in the printer settings. |
| [Servux](https://modrinth.com/mod/servux) | Litematica Easy Place protocol support and optional server-authoritative held-item confirmation. |
| [Fabric-Bedrock-Miner](https://modrinth.com/mod/fabric-bedrock-miner) (`bedrock-miner`), [Bedrock Miner](https://modrinth.com/mod/next-fabric-bedrock-miner) by bunnyi116 (`bedrockminer`), or [BlockMiner](https://github.com/z7087/blockminer) (`blockminer`) | Executes jobs produced by the bedrock-breaking mode. Use a build matching your Minecraft version. All three integrations are tested on 26.3, including bunnyi116's Bedrock Miner 1.6.2. On 26.4, use Fabric-Bedrock-Miner `2.0.12+26.4` with Fabric Loader `0.20.1` or later. |

All integrations are capability-detected. Features that depend on a missing integration stay disabled or are skipped; normal printing remains available.

## What changed in the fourth revision

### Continuous producer-consumer scheduling

- A producer continuously scans immutable world and schematic snapshots instead of alternating between a full search and a print pass.
- Search work is divided into small tasks and processed by a configurable worker pool without reading the live world from worker threads.
- A bounded job pool groups placement, state-adjustment, use, and breaking jobs by transaction kind.
- The consumer traverses job buckets fairly and batches compatible jobs, reducing item switching and preventing one skipped position from blocking unrelated work.
- Processed, failed, skipped, stale, and unavailable-material jobs are all consumed. If a position still needs work, a later producer scan discovers it again.
- Consumer actions validate the live world before execution, so an old snapshot cannot force an obsolete action.

### Lower scanning overhead

- Work-range shapes and schematic/selection workspaces are compiled into reusable spatial masks.
- GUI statistics and printer discovery reuse compatible search plans and shared snapshot pages.
- Search cursors read packed page data directly and create `BlockPos` objects only for positions that become jobs.
- The HUD publishes completed statistics rather than displaying a producer's partial in-flight pass.

In a fresh Minecraft 26.2 A/B benchmark using the same 531,441-position fixture, four search threads, two warm-up rounds, and seven measured rounds, median complete GUI + printer scan time fell from `457.45 ms` in 1.0.0 to `45.59 ms` in 1.1.0—about `10.0x` faster on the development system. See the [1.1.0 release notes](https://github.com/water2004/litematica-printer/releases/tag/v1.1.0) for methodology, correctness checks, and caveats.

### Predictable item and action handling

- Every inventory or hotbar item change waits for its configured confirmation path before printing continues.
- Remote shulker retrieval has explicit waiting states instead of allowing the consumer to race ahead of material arrival.
- Same-kind jobs can be processed in one tick up to the configured placement or breaking limits.
- Disabling the global work switch pauses work without clearing producer or consumer state.
- Cycling modes changes the selected mode but never turns on the global work switch automatically.

## Features

### Work modes

- **Print:** place missing blocks, adjust supported block states, and optionally break wrong or extra blocks.
- **Fill:** fill the active Litematica selection using configurable block and direction filters.
- **Spawn proofing:** use Filling's material-list / held-item selection to cover full top faces of supports inside the area selection. Covering blocks may extend one block above it. No schematic is needed; solid blocks and fluids are skipped, while replaceable vegetation can be replaced. Choose a spawn-proof material such as bottom slabs or rails.
- **Fluid removal:** remove configured still or flowing fluids inside the active Litematica area selection.
- **Bedrock breaking:** discover bedrock jobs and submit them to a supported bedrock-mining mod.

Fill, spawn proofing, and fluid removal use an area-selection scope control, separate from schematic printing: the entire selection, below the player, or above the player. Work radius and Litematica's global render-layer range always apply; none of these modes requires a loaded schematic.

The legacy general-purpose mining mode and the built-in remote warehouse were removed.

### Special print actions

Existing block-operation behavior remains available, including:

- place a log and then strip it when stripped logs are required;
- place ice and break it to produce water;
- direct water placement and waterlogged-block handling;
- directional and state-sensitive placement for observers, pistons, stairs, doors, trapdoors, signs, heads, banners, redstone components, and other supported blocks;
- note-block tuning, safe observer placement, coral replacement, crop bonemealing, and composter filling;
- configurable skip and replace lists;
- normal interaction placement and the alternate packet placement path.

### Feedback and controls

Safe observer placement uses construction dependencies: observed inputs (including observer
chains and falling-block supports) precede observers, and observers pointing their outputs
directly at a piston precede that piston. Connections caused by the candidate itself are
not prerequisites. The consumer checks live blocks; rejected jobs are consumed and can be
rediscovered later, without holding up other work. Cycles, unavailable dependency data and
over-budget checks are skipped, never force-placed after a timeout. The debug consumer panel
shows the reason and dependency position. This is conservative construction ordering, not
a simulation or a guarantee of safety for arbitrary redstone machines.

- Stable completion progress and missing-material HUD.
- Current consumer activity, wait reason, job position, and job-pool length.
- Producer scan progress for the current round.
- Configurable placement highlights for place, adjust, break, and failed actions.
- Work-range shape, traversal order, axis direction, search-thread count, and per-tick action limits.
- Litematica visible-layer filtering is respected by both discovery and execution.

## Getting started

1. Install the correct printer jar and required dependencies.
2. Load and place a schematic with Litematica.
3. Press `Z`, then `Y` by default to open the printer settings.
4. Enable the **Print** module, or another work mode you want to use.
5. Move within interaction range of the target blocks.
6. Press `Caps Lock` to enable the global **Work Switch**.

Both the global Work Switch and a specific work-mode switch must be enabled. The default work range of `0` automatically uses the available interaction distance.

## Important settings

- **Blocks per tick / work interval:** controls throughput. Servers with rate limits or anti-cheat may require lower values or a longer interval.
- **Place in air:** allows placement without an existing adjacent support block where the server accepts it.
- **Packet placement:** uses the alternate packet-sending placement path. It does not override server validation or network loss.
- **Servux held-item confirmation:** waits for the server-authoritative main-hand item after a switch. If enabled without a compatible Servux server, the printer intentionally pauses and reports that wait state.
- **Break wrong/extra blocks:** requires ChainVeinFabric. Without it, destructive print jobs are not enabled.
- **Quick Shulker source:** select Quick Shulker, AxShulkers, or TakeItOut to match the environment actually installed.

## Troubleshooting

### The printer is not doing anything

Check that:

- the jar matches the exact Minecraft version;
- Fabric API, MaLiLib, and Litematica are loaded;
- a schematic is placed and its relevant layer is visible;
- both the chosen mode and the global Work Switch are enabled;
- the player is within the configured work range;
- the required item is available and the HUD is not reporting a hand or shulker wait;
- server anti-cheat or placement limits are not rejecting the configured speed.

### Breaking jobs never run

Wrong-block, extra-block, and ice-breaking jobs require ChainVeinFabric. Bedrock jobs additionally require one of the supported bedrock-mining mods.

### The HUD says it is waiting for Servux

Server-authoritative held-item confirmation was enabled, but the current server did not expose a compatible Servux channel. Install/configure Servux on the server or disable that confirmation option.

### Quick Shulker retrieval is waiting or unavailable

Confirm that the selected shulker source matches the installed integration. For the direct Quick Shulker protocol, keep the client and server on the same compatible release. The HUD wait state identifies whether the printer is waiting for a container operation or an item switch.

For reproducible bugs, open an issue in [this repository](https://github.com/water2004/litematica-printer/issues) and attach both client and server logs, Minecraft/mod versions, relevant settings, and a minimal schematic when possible.

## Building from source

The project requires JDK 25 and includes the Gradle wrapper.

```bash
git clone https://github.com/water2004/litematica-printer.git
cd litematica-printer
./gradlew build
```

On Windows, use `gradlew.bat build`. Version-specific jars are written to:

- `versions/26.1.2/build/libs/`
- `versions/26.2/build/libs/`
- `versions/26.3/build/libs/`
- `versions/26.4/build/libs/`

Minecraft-independent scheduling code lives in `core/`; each directory under `versions/` contains its own Minecraft adapter. Tags matching `v*` on `main` run GameTests, build all four jars, and publish the corresponding GitHub Release. Targeted hotfix jars can be added manually to an existing Release after local verification.

## Code organization

The architecture remains a Minecraft-independent core plus explicit adapters per game version; there is no generated common source or mapping wrapper.

| Location within each version's Java sources | Responsibility |
| --- | --- |
| `handler/search/` | Scan geometry, immutable snapshot pages, worker rounds, and opt-in scan profiling. |
| `handler/Module` and `ModuleDiagnostics` | Consumer scheduling and separate HUD reporting state. |
| `handler/handlers/` | Work modes. Fill and SpawnProofing share material execution through `MaterialPlacementModule`, not inheritance from one mode to another. |
| `printer/placement/` | Classify blocks and build missing-block, state-adjustment, or replacement actions. Safety checks stay separate. |
| `printer/inventory/` | Material acquisition and hand-confirmation policy; `utils/InventoryUtils` retains low-level inventory operations. |
| `interfaces/compat/` | Optional-mod boundaries, including encapsulated direct/legacy shulker paths. |

Workers read captured snapshots, never live Minecraft worlds. Consumers revalidate jobs against the current world before acting. Skipped or stale jobs are consumed; later scans rediscover unfinished work. HUD state does not drive scheduling.

Run `./gradlew :core:test` for pure-core tests. Client GameTests are opt-in, for example:

```bash
./gradlew :26.4:runClientGameTest -PprinterGameTest=true -PprinterGameTestChainVein=true -PprinterGameTestQuickShulker=none
```

Use `direct` or `legacy` instead of `none` to exercise shulker integration with the release dependencies in that version's `gradle.properties`. The GameTest READMEs document opt-in stress diagnostics and known failure observations; these are not automatically promoted to passing regression expectations.

## License

This project is distributed under the [GNU Affero General Public License v3.0](LICENSE.md).
