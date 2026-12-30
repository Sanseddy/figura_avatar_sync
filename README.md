# Figura Avatar Sync 0.1.1

By Sanseddy and RingoWay

Optional integrations include Sable, Sable Ragdolls, Dwarf’s Tyranny, Cosmetic Armor Reworked or Cosmetic Armor Reworked Forked, Simple Voice Chat, FiguraSVC, LuckPerms and FTB Ranks.

Minecraft 1.21.1 / NeoForge 21.1.268 / Java 21.

## Installation

- Put the same add-on JAR in the server and each participating client's `mods` folder.
- Clients require Figura 0.1.6+1.21.1. For ragdolls, install Sable 2.0.6 and Sable Ragdolls 0.8.1 as required by those mods.
- Remove older versions of this add-on and the previous separate Figura Local Relay and Figura Sable Compat add-ons.
- Start Minecraft normally. The relay is enabled automatically on the server in both online and offline mode.

Choose a local avatar in Figura's Wardrobe and press Upload to share it with players on the current server. Delete withdraws the publication. Players joining later also receive currently published avatars. A new selection remains local until Upload is pressed. `/figuralocal publish` explicitly publishes the selected avatar, `/figuralocal clear` withdraws the current publication, and `/figuralocal off` / `/figuralocal on` pause and resume the client relay for the session.

The client remembers each profile's selected local avatar by a path relative to Figura's local avatars directory; the path is resolved strictly inside that directory with real-path checks (symlinks/junctions cannot escape it). The selection is restored once after login. Explicit unselect clears it, and legacy v1 selection files remain readable. Explicit publications are saved only after the server acknowledges `PUBLISHED`, bound to the world/server scope, profile, avatar path and a SHA-256 fingerprint of the avatar NBT. After a restart, auto-republication happens only after the relay handshake is `READY`, when the same selected avatar is loaded, stays inside the avatars directory and matches the stored fingerprint. An unpublished local avatar is never auto-published, and records never carry across worlds, servers or profiles. Delete, `/figuralocal clear`, and selecting a different local avatar or unselecting stop restoration for that context; reloading the same selected avatar keeps its publication. Legacy `O` state records are safely ignored on load and are never written again.

The relay uses Minecraft session UUIDs and the gameplay connection. Published avatars persist in the world folder (`figura_avatar_sync/published/`). A single worker writes avatar and denylist snapshots, including ordered deletions. A normal shutdown waits for outstanding writes. A crash can lose recent changes. Startup loads stored publications into memory. The 96 MiB quota includes offline avatars and pending uploads. Administrators must clear old publications if it fills up.

Joining players receive public avatars of online owners. Offline publications remain available for private admin previews. The server sends at most two avatar streams per tick, with up to eight 24,000-byte chunks per stream. Large resends can take time. Lua permissions follow Figura Trust settings. Complexity defaults to 100,000 for DEFAULT, HIGH and MAX. LOW and BLOCKED keep their defaults. Explicit lower limits are respected. Player complexity is capped at 100,000 even when set to infinity. This is a geometry and render task budget, not a triangle count. Relay transfers accept avatars up to 8 MiB with up to 256 textures of at most 2048×2048 and 16,777,216 total pixels; network packet and relay memory limits apply on top of that. On offline servers, Minecraft does not authenticate player names. Recipients receive a copy of the avatar data.

Sable Ragdolls support uses the loaded Figura avatar for each physical body part. All limbs of an avatar share a separate complexity allowance per frame, bounded by the player's effective limit. Rendering the regular model first cannot exhaust this allowance. A render-frame event resets the list of rendered avatars. Global render/post-render Lua events fire once per avatar per frame during limb draws, so render-driven animations (including FiguraSVC microphone movement) keep working while ragdolled. Visual joints are anchored to the torso while retaining independent limb rotations. Detached parts keep their native placement. Corpses can use an already loaded avatar; if it is unavailable, the original Sable skin is used. Models without a usable parent type (`ParentType.None`) are not specially mapped; the existing Figura behavior is left unchanged rather than guessed.

On relay servers the Wardrobe Upload/Delete buttons stay scoped to this server, and two additional Figura Cloud buttons appear next to them: they bypass relay interception for that one press and use the original Figura backend (upload/delete), so cloud sharing remains available as a separate action. Avatar transfers are gzip-compressed and identical avatars share one in-memory server blob. Players with vanilla permission level 2+, the `figura_avatar_sync.admin` permission node (through NeoForge PermissionAPI, e.g. LuckPerms), or the same node in FTB Ranks also see an Admin menu tab immediately before Help. Selecting a row previews a matching loaded avatar on a neutral player. When unavailable, the server sends a private copy only to the requesting administrator. The client verifies its fingerprint and omits scripts and sounds from this temporary model. Blocking clears that avatar for viewers. Unblocking automatically resends the stored avatar without an extra button press. Both deletion and clearing all publications require a second click within five seconds. Client messages and Wardrobe tooltips are localized in English and Russian through `assets/figura_avatar_sync/lang/en_us.json` and `ru_ru.json`.

## Simple Voice Chat and FiguraSVC

Voice chat support is optional. For voice transport, install Simple Voice Chat on the server and on every participating client; install FiguraSVC (`figurasvc`, client-side) on clients that use voice-driven Lua avatars. The add-on declares both as optional dependencies and does not require them when voice is unused.

Relayed avatars are ordinary Figura session avatars, so own and foreign avatars keep the FiguraSVC `svc` API, `events.host_microphone` and `events.microphone` callbacks. Looking up a speaking player who already has a relay avatar never starts a cloud backend request; players without one keep Figura's normal cloud fallback. FiguraSVC 2.0.1 registers its receive handler on the base `ClientReceiveSoundEvent` interface, but Simple Voice Chat dispatches player voice as `ClientReceiveSoundEvent.EntitySound` by exact class; this add-on therefore also registers that handler for the entity subclass when both voice mods are present. Received samples are copied before dispatch to the game thread. The handler uses the speaker entity UUID and checks the current level and loaded avatar. Each voice callback gets its own instruction counter. Host audio filtering stays synchronous. Legacy SVC fallback pings still travel through the relay with its normal ping limits; real-time audio itself is handled by Simple Voice Chat's UDP port and is not relayed by this add-on. The extra voice bridge is enabled for FiguraSVC 2.0.1 only.

## Build

Use Java 21. With the compile-time dependency JARs in `deps/`, run `java -cp gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain build` (or `./gradlew build`). The resulting JAR is in `build/libs/`.

Run `java -cp gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain runClient` (or `./gradlew runClient`) to start the development client with Figura, Sable and Sable Ragdolls. The game directory is `run/`.

### Equipment and scale in 0.1.1

Live ragdolls use the player�s effective scale. For a corpse or an absent player, the renderer applies the scale modifiers of the stored equipment, including enchantments. Temporary effects and custom base attributes cannot be recovered from equipment. The skin, avatar, equipment and first-person camera use a shared visual correction based on torso orientation. This approximates the ground plane for a neutral pose. Bent limbs and enlarged figures can still intersect terrain. Sable retains its original collision bodies and constraints.

Cosmetic Armor Reworked (1.21.1-v1 NeoForge) and its Forked variant (0.0.4) are optional alternatives. Hidden slots and cosmetic replacements apply to live ragdolls. Forked's stacked mode retains its own armor pass. Corpses retain the equipment stored by Sable to avoid borrowing a respawned player's new outfit. No additional inventory data is sent.

The server checks the denylist before public transfers, including late joins and administrator resends. A block removes the avatar on the owner's client too. Further selections require confirmation for local display only. The server rejects uploads, deletions, reloads and pings from blocked owners. Admin permissions are checked separately so a moderator can undo a self-block. Install 0.1.1 on both ends for block notifications and private previews.
