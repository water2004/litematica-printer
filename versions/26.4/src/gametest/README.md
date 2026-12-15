# Minecraft 26.4 client GameTests

Run from the repository root with Java 25. The release matrix is in
[client-gametest.sh](../../../../.github/scripts/client-gametest.sh).
Dependency versions and download URLs are in [gradle.properties](../../gradle.properties).

```sh
./gradlew :26.4:runClientGameTest -PprinterGameTest=true -PprinterGameTestChainVein=true
./gradlew :26.4:runClientGameTest -PprinterGameTest=true -PprinterGameTestQuickShulker=direct -PprinterGameTestQuickShulkerPacketLoss=true
./gradlew :26.4:runClientGameTest -PprinterGameTest=true -PprinterGameTestQuickShulker=direct-fallback
./gradlew :26.4:runClientGameTest -PprinterGameTest=true -PprinterGameTestBedrockMiner=fabric-bedrock-miner
```

Both Quick Shulker configurations load the released 4.0.1+26.4 jar.
The test-only capability mixin makes Direct unavailable at join in
`direct-fallback`, exercising the legacy screen transport and its bounded
retries. A timed-out Direct request never switches transports. No Quick
Shulker 3.x binary is used for this Minecraft version.

The Servux scenario uses a test implementation of the hand-confirmation
protocol. It does not install the Servux mod.
