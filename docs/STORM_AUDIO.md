# Storm flashes and audio

AuramAtmos picks cloud flashes from the server's weather field. A flash carries its dimension, server game tick, horizontal block position, and strength. Its identity is the dimension, tick, and storm cell. All clients with overlapping weather views receive the same event. The shader draws the pulse on arrival and still applies the local cloud shape and weather mask. The default weather radius is 1,024 blocks. Generating a flash does not load chunks.

Use the updated AuramAtmos on the server and client and the updated AuramBliss on the client. A peer without the flash channel can still exchange the existing weather packets.

## Subscribe to flashes

- Listen for `StormFlash.Started` on the Forge event bus for server-side actions. It fires once for a flash even when several players can see it. For a future ground strike, consult the loaded or entity-ticking chunk at `blockX()`, `blockZ()` before reading its height or spawning anything. Vanilla's existing lightning remains unchanged; coordinate with it before adding strike entities or thunder.
- Listen for `StormFlash.Received` on the client Forge event bus for thunder. It fires on the main thread even without shaders. Schedule playback using the flash position and distance to the listener, not the shader's pulse. Cancel pending sounds on world unload. The shader's cloud height is local to each player's shader settings; the event does not claim a physical Y coordinate.
- For rain, use `RainAudio.context()` to read the current camera location, interpolated local precipitation, and the configured cloud ceiling. It is absent outside local weather or before the camera is ready. The existing rain suppression uses the same context. Handle sound selection and indoor filtering separately so thunder and rain can use different policies.

## Playback and assets

The pack's KubeJS client assets provide the recordings and their `sounds.json`. AuramAtmos uses the Weather slider for thunder, rain, and wind and the Ambient slider for biome beds. Without the pack sound definitions, the vanilla rain fallback remains available.

The flash supplies thunder's bearing and a horizontal distance. The client plays the near recordings below 360 blocks and the distant recordings up to 1,000 blocks, after `distance / 343` seconds. The distant recordings get a 20% gain boost before the weather volume slider. The most audible three active reports take priority if storms are dense. Vanilla strike entities and their audio are unchanged.

Thunder and both storm beds play from the correct bearing with an OpenAL source no more than 24 blocks away. The real horizontal distance still controls delay, gain, low-pass, and reverb. Sound Physics uses those settings without adding its own air absorption or raytracing. Its ordinary processing still handles unrelated sounds.

All ambient streams start at a random position, fade in when ready, and loop. The source files stay stereo and unmodified; only the directional playback downmixes to mono.

Outside, subtle rain fades out by five blocks above the surface. Heavy rain uses the half-gain custom recording near the ground and crossfades into Minecraft's normal rain recording between five and eight blocks up. Both are silent above the cloud rain ceiling. Near a roof edge, Auram blends the outside and indoor recordings over three blocks. Moving under cover dims and muffles outside rain and brings the indoor recording forward. Fully covered areas use only the indoor recording, which fades out by seven blocks below the surface. Thunder can still reach 50 blocks below the surface.

Rain fades in as precipitation rises from 0.20 to 0.24. Light and heavy recordings crossfade from 0.50 to 0.55, and the rain loops stay available through brief drops in intensity. Airborne rain loops the steady middle of the vanilla recording with a short overlap at the seam.

Forest, coast, Nether, Midnight, and wind beds replace the corresponding Dynamic Surroundings beds when active without disabling its unrelated effects.

Use `/auramaudio` to list the active recordings and estimated roof cover. `/auramaudio mute` and `/auramaudio unmute` turn only the custom atmosphere layers off and back on for troubleshooting.

To check for decoder artifacts, compile `validation/AtmosphereStreamSmoke.java` against the development classes, Forge jar, and LWJGL core/STB jars. Run it with the matching LWJGL natives on the classpath, passing the storm bed and subtle-rain OGG paths. It compares six one-second playback buffers with one contiguous decode, including after randomized seeks and a loop wrap. The native Vorbis short downmix produced different samples at buffer boundaries; the stream now reads native-channel floats and averages stereo explicitly for directional playback.
