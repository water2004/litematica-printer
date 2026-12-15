#!/usr/bin/env bash
# Each invocation uses a fresh game directory (Loom clearRunDirectory), but
# scenarios in a suite share the Gradle daemon and dependency downloads.
set -euo pipefail

mc=${1:?Minecraft version required}
suite=${2:?Test suite required}

run() {
  echo "::group::MC $mc / $*"
  timeout --signal=TERM 600s xvfb-run -a ./gradlew ":$mc:runClientGameTest" \
    -PprinterGameTest=true --stacktrace "$@"
  echo "::endgroup::"
}

case "$suite" in
  printer)
    run -PprinterGameTestChainVein=false
    run -PprinterGameTestChainVein=true
    if [[ "$mc" != 26.1.2 ]]; then
      run -PprinterGameTestServux=true
      run -PprinterGameTestQuickShulker=direct -PprinterGameTestQuickShulkerPacketLoss=true
    fi
    ;;
  shulker)
    legacy=legacy
    # No v3 jar for 26.4: exercise the screen path with the v4 capability disabled.
    if [[ "$mc" == 26.4 ]]; then legacy=direct-fallback; fi
    for mode in direct "$legacy"; do
      for chain in false true; do
        run -PprinterGameTestQuickShulker="$mode" -PprinterGameTestChainVein="$chain"
      done
    done
    ;;
  compatibility)
    run -PprinterGameTestBedrockMiner=fabric-bedrock-miner
    if [[ "$mc" != 26.4 ]]; then
      run -PprinterGameTestBedrockMiner=bedrockminer
      run -PprinterGameTestBedrockMiner=blockminer
    fi
    case "$mc" in
      26.1.2)
        run -PprinterGameTestLitematica=0.27.9 -PprinterGameTestMalilib=0.28.8
        run -PprinterGameTestLitematica=0.27.10 -PprinterGameTestMalilib=0.28.8
        run -PprinterGameTestLitematica=0.27.11 -PprinterGameTestMalilib=0.28.10
        ;;
      26.2)
        run -PprinterGameTestLitematica=0.28.3 -PprinterGameTestMalilib=0.29.2
        run -PprinterGameTestLitematica=0.28.4 -PprinterGameTestMalilib=0.29.2
        run -PprinterGameTestLitematica=0.28.5 -PprinterGameTestMalilib=0.29.4
        ;;
    esac
    ;;
  *) echo "Unknown suite: $suite" >&2; exit 2 ;;
esac
