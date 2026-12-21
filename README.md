# AuramAtmos

Forge mod `auramatmos` for Minecraft 1.20.1, Forge 47.4.10 and Java 17. It owns the local weather simulation, wind power, storm and rain audio, weather radar inputs, vapor, light, RF and portal fields, including the machine, ship and shader integrations.

## Build and install

Run `./gradlew clean build` for the headless tests and reobfuscated `build/libs/AuramAtmos-<version>.jar` with MixinExtras. Install that jar on both sides. The `-slim` and `-smoke-test` jars are not releases. Neither the build nor the runtime needs AuramCore. The Auram pack supplies the Bliss shader and KubeJS recordings.

For the pack, pair Atmos 1.0.1 with AuramCore 1.0.427 or a compatible successor. Never install it alongside Core 1.0.426 or earlier: those jars already contain these classes and channels. Update both sides together.

## Integration

The `auram` resource, packet and save identifiers and public field packages stay unchanged. The selected layer remains in `auram-client.toml`. Atmos defines the weather settings; Core includes them in the existing `auram-server.toml` alongside economy and map settings. Without Core, the server reads `auramatmos-server.toml`.

Atlas 1.0.2 draws Fallout Survey on the map and minimap. Atmos supplies local and wind-carried radiation separately from Flux. A blank or stale sample is unknown, not a safe route. Use a Geiger counter for a local reading.

On the server, `OverworldWeather.blowingSand(level, position)` returns the displayed dust level and the X and Z wind components. A zero dust reading still gives the wind for native Atum storms. A null result means there is no sample. Use `Vapor.smoky` for smoke, not for sand or radiation.

Core provides client callbacks via `AtmosClient.install` and the EnderIO observer via `RfInterop.setEnderObserver`. Integrations can address Forge IMC to `auramatmos` directly. Core forwards messages addressed to `auram` for the field APIs, RF routes and Cubism frames. Send to one address only.

See [Vapor](docs/VAPOR_API.md), [wind](docs/WIND_API.md), [light](docs/LIGHT_API.md), [storm audio](docs/STORM_AUDIO.md) and the [field network benchmark](docs/field-network-benchmark.md). The benchmark uses a separate `./gradlew smokeTestJar` probe and launches disposable game processes; it is not part of the headless build.
