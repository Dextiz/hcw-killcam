# HC Kill Cam 2.0

https://github.com/user-attachments/assets/a67d2f29-a850-4d43-a823-e9df238b9240

**Run It Back** · 57 seconds · Unmute for sound

Replay the last **10 seconds before** a hardcore death and up to **4 seconds after**. Follow the player's camera, move around the fight in 3D, or watch both sides of a Hardcore Worlds kill on one timeline.

[Plugin Hub](https://runelite.net/plugin-hub/show/hcw-killcam) · [Boss replays](#boss-replays) · [Try a replay](#try-a-replay) · [Controls](#watching-replays) · [How it works](#how-it-works) · [Sharing and privacy](#sharing-and-privacy)

[![Split Screen at the Entrana altar. Ash Scout has 1 HP and Birch Guard takes a 99. The shared timeline and volume slider are below both views.](docs/media/2.0/split-screen.png)](docs/media/2.0/entrana.mp4?raw=true)

**[Watch the duel · 29 seconds](docs/media/2.0/entrana.mp4?raw=true)** · A simulated Dharok fight at the Entrana altar. The video switches between **PK Cam**, **Death Cam** and **3D Replay**, then shows the finishing hit in **Split Screen**.

<details>
<summary>Watch the last hit here · 5-second loop</summary>

![The two recorded cameras show the final exchange at the same time.](docs/media/2.0/split-preview.webp)

</details>

## Supported modes

| Mode | What you can watch | Under **Types of deaths** |
| --- | --- | --- |
| **Hardcore Worlds (HCW)** | Confirmed deaths and announced player kills | **Hardcore Worlds** is on by default |
| **Hardcore Ironman (HCIM)** | Confirmed hardcore status losses on regular worlds | Choose **Normal Worlds → HCIM** |
| **Hardcore Group Ironman (HCGIM)** | Confirmed personal losses of a group life | Choose **Normal Worlds → HCGIM** |

Choose **Both** for HCIM and HCGIM. **Normal Worlds** starts **Off**. Ordinary deaths are excluded. Viewing filters never enable uploads.

## What's new in 2.0

- **Two sides of the same fight.** When both players share compatible Real View recordings of an HCW kill, switch perspectives or play them side by side. Pause or seek once for both.
- **Real View.** Follow the recorded camera, cursor, clicks, inventory and prayers. The replay adapts to supported Fixed and Resizable layouts, including the expanded viewport used by Fixed Mode Hide Chat. The plugin never records your screen or microphone.
- **3D Replay.** Rotate, pan and zoom. Check health bars, hitsplats, projectiles, equipment and skills. Right-click a player or NPC to inspect the recorded details.
- **More of the map.** Replays cover up to **59 × 59 tiles**. They can include visible ground items, heights, bridges and a **9 × 9** grid of chunks on all four available planes, including rotated instance chunks.
- **Find a death.** Search by player name, browse in either direction and spot unwatched clips by their gold **Play** button. Watched clips use gray **Replay** buttons.
- **Sharing is opt-in.** Version 2.0 asks for fresh approval before automatic sharing resumes. **Viewer only** lets you watch without automatic uploads.

## Boss replays

Watch the Corrupted Hunllef hit for **57**, or follow the yellow orb as Doom closes in on a player with **5 HP**. Select a screenshot to play the full 14 seconds. Each row shows the same instant in both views.

| Real View | 3D Replay |
| :---: | :---: |
| [<img src="docs/media/2.0/gauntlet-real-view.png" alt="The Corrupted Hunllef hits for 57 with the Prayer tab open." width="480">](docs/media/2.0/gauntlet-real-view.mp4?raw=true)<br>[Corrupted Gauntlet · Real View](docs/media/2.0/gauntlet-real-view.mp4?raw=true) | [<img src="docs/media/2.0/gauntlet-3d.png" alt="The same 57 hit from above the red floor tiles." width="480">](docs/media/2.0/gauntlet-3d.mp4?raw=true)<br>[Corrupted Gauntlet · 3D Replay](docs/media/2.0/gauntlet-3d.mp4?raw=true) |
| [<img src="docs/media/2.0/doom-real-view.png" alt="Doom of Mokhaiotl faces a player on 5 HP beside a yellow orb." width="480">](docs/media/2.0/doom-real-view.mp4?raw=true)<br>[Doom of Mokhaiotl · Real View](docs/media/2.0/doom-real-view.mp4?raw=true) | [<img src="docs/media/2.0/doom-3d.png" alt="The same yellow orb, player and boss from the free camera." width="480">](docs/media/2.0/doom-3d.mp4?raw=true)<br>[Doom of Mokhaiotl · 3D Replay](docs/media/2.0/doom-3d.mp4?raw=true) |

These silent videos use two test recordings with player names hidden. Real View follows the recorded camera and clicks. The 3D camera moves around the same fight.

## Try a replay

Open **Death replays → Local Deaths → Demo Entrana** or type `::killcamdemo entrana`. In this simulated Dharok duel, Ash Scout survives a 39, drinks a super combat potion at 1 HP and hits a 99. Set **Replay style** to **Both** to switch between all four views. Listen for the axe swings, blocks and potion in the interactive demo. The video above is silent.

Type `::killcamdemo` to cycle through all four offline demos. You can also pick a 3D boss replay with `::killcamdemo cg`, `::killcamdemo doom` or `::killcamdemo obor`. **Hide demos** collapses the list.

## Watching replays

Click the camera icon, choose **Play Kill Cam** on a matching broadcast, or type `::deathreplay` for the latest available death. If no recent replay is available, the command can open Demo CG.

| Control | Action |
| --- | --- |
| Hover over the replay | Show the playback controls |
| Play button or timeline | Pause, resume or seek |
| Speaker | Mute recorded effects or restore the last volume |
| Volume slider | Drag to adjust the level or scroll over it in 5% steps. **No audio** means the clip has no recorded effects. |
| **Real View** / **3D Replay** | Follow the recorded view or take control of the camera |
| **PK Cam** / **Death Cam** | Switch between the killer's and victim's perspectives |
| **Split Screen** | See PK Cam on the left and Death Cam on the right |
| Drag, Shift-drag or scroll in 3D | Rotate, pan or zoom |
| Double-click the middle mouse button in 3D | Reset the camera |
| Right-click a player, NPC or item | Examine it and see the combat level when available |
| Backpack, helmet or stats icon in 3D | Inspect inventory, equipment or skills |
| Hover over the profile card | Read **Highest Stat**, **Highest KC** or **Bank Value** |
| Alt-drag the window or camera icon | Move it. Hold Alt to reveal the icon even with no unread replays |
| Alt-right-click | Reset the position |
| Drag the bottom-right corner | Resize the window |

### When do both cameras appear?

| PK Cam · Ash Scout | Death Cam · Birch Guard |
| :---: | :---: |
| [![Ash Scout takes a 39 hit with the Skills tab open and drops to 1 HP.](docs/media/2.0/pk-cam.png)](docs/media/2.0/pk-cam.png) | [![Birch Guard deals the same hit while viewing the inventory at 99 HP.](docs/media/2.0/death-cam.png)](docs/media/2.0/death-cam.png) |

At **3.40 seconds** in the simulated duel, Birch Guard hits Ash Scout for 39 damage. Ash Scout drops from 40 HP to 1. Each camera shows the tab its player had open.

Both players must share usable Real View recordings of the same HCW fight. Installing the plugin alone does not share a camera. The two recordings must agree on the players, opposite roles, version, event time and location, including the relevant instance chunks. Pairing happens after the fight. There is no live camera feed.

A second view can appear while a replay is open. Switching views keeps your place and pause state. Split Screen aligns the two death markers and uses the time available in both recordings. Individual game ticks can differ. The last selected camera supplies the sound and starting angle for 3D. A missing second recording leaves the original replay available.

Each perspective keeps its own health bars. An opponent's bar can be rounded or absent. If the names, positions and scene agree, the other recording can fill in missing combat levels, skulls and overhead prayers. An observed combat level takes precedence.

### Find and save a replay

| Recent Deaths | Search results |
| :---: | :---: |
| ![Sample history with Play, Replay, Refresh, Prev page and Next page.](docs/media/2.0/history.png) | ![Searching for Ash_Scout finds three sample entries with spaces or underscores.](docs/media/2.0/search.png) |

**Recent Deaths** shows up to 40 entries per page. Use **Prev page** and **Next page** to browse. Sort by **Newest**, **Highest total** or **Highest bank value**. **Local Deaths** holds your own recordings, favorites, downloads and demos.

Search either tab by part of a name. Spaces and underscores match, and case does not matter. Your search text stays on your device. Recent Deaths checks older listings as needed without downloading the replays. Use **Show more** to expand results and **Esc** or **×** to clear the search.

Gold **Play** turns gray **Replay** when the first frame appears after the intro. Opening a menu or starring a clip leaves it unwatched. Split Screen marks both displayed clips as watched.

<details>
<summary>Downloads, favorites and viewing history</summary>

Playing or starring a replay fetches it if there is no usable local copy. Incoming live replays arrive separately. Cached recordings can play again after a restart, even if the relay is unavailable.

Opening an HCW kill from Recent Deaths can retrieve one matching perspective and check one nearby page of listings. A star saves only the selected recording. **Star both to keep both.** Local replays and chat links use cameras already on the device.

The plugin remembers up to 4,096 clip IDs in `saved-replays/viewed-v1.bin`. Clients using the same plugin folder share that history. Reopen the sidebar to see views from another client. Clips watched before this feature was installed start as unwatched.

The local and shared copies of a recording can have different IDs. While a confirmed upload remains on the device, the plugin can link the IDs if the public replay and camera track match exactly. Checking this never downloads a replay.

</details>

## Settings

- **New deaths** defaults to **Camera icon** for new users. Click to play the oldest unread replay or right-click to dismiss its alert. You can also choose **Automatic popup**, **Sound only** or **Nothing**.
- **Replay style** defaults to **Both**. **Real View only** hides the free camera when Real View is available. **3D Replay only** hides the camera tabs. Older clips fall back to 3D.
- **Types of deaths → Show** filters by everyone, friends, clan or either group. RuneLite checks membership locally.
- **Recording & sharing** lets you change modes. Turn both online options off to disconnect. Switching off automatic sharing cancels pending uploads and retries. Enabling it again requires approval.
- **Extra** sets the minimum total level, alert sound and alert volume. Ice Barrage starts at 20%. The speaker toggles **Recorded sounds**. The replay slider remembers its level per RuneLite profile. At 100% it follows your in-game effect volumes. Muted game channels stay silent.

### HCW on regular worlds

Enable **Extra → HCW on regular worlds** to see public Hardcore Worlds death announcements while playing on a regular world. This is off by default. **Viewer only** is enough. On a Hardcore World the game provides the announcement directly.

If a matching replay arrives within 90 seconds of an announcement, the plugin adds **Click to play** to the same line. Either can arrive first. You can open replays from chat with announcements off. A manual link alone does not trigger automatic playback.

The relay can select sharing clients on Hardcore Worlds to report recognized public death announcements. These may include other players' names, total levels, killers, damage, regions and event times. **Viewer only** never forwards announcements. Private, clan, friends and player chat stays out of these reports.

<details>
<summary>How the relay checks announcements</summary>

Up to eight sharing sessions can report at once. Two distinct sessions must report the same announcement within 15 seconds before the relay forwards it. A session does not prove a player's identity. Reports can be missed if too few players are reporting. Repeated reports are combined. An announcement alone never creates an archived replay.

Automatic HCW playback checks a matching game broadcast or, on regular worlds, a forwarded announcement. The client matches the victim and, for the PK perspective, the killer. This check cannot independently verify a reported death.

</details>

## How it works

The plugin keeps a rolling buffer of game state. A confirmed loss or an eligible HCW kill marks the event. When possible, the victim's death time anchors the PK even if the announcement arrives later. A recent login or scene change can shorten the recording. RuneLite supplies terrain artwork, models, sprites, animations and sound effects from its local game cache.

**Real View** reconstructs the recorded camera and supported interfaces. It omits private panels and replaces chat with the HC Kill Cam title. Positions, effects and controls can differ from what the player saw. **3D Replay** lets you move the camera freely, even on older recordings.

<details>
<summary>What the replay can reconstruct</summary>

- The recorder supports up to 50 nearby players and 50 NPCs. It records movement, attacks, changing models, health bars, hitsplats, projectiles, scene changes and visible drops. Shared player tracks are filtered to combat participants.
- Each recorded location covers up to 29 tiles in each direction. The viewer draws the current surface, bridges and visible lower floors. Missing cache assets or areas the game never loaded can still leave gaps.
- Inventory and equipment follow changes when available. A labeled snapshot shows items at the event when no timeline exists. Older clips may show only visible equipment. Unknown slots carry a question mark.
- The Skills panel uses recent HP and prayer readings when available. An unknown prayer state stays unknown. New recordings use the highest available ranked boss kill count, with better rank breaking a tie. Older recordings retain the saved boss.
- When a cast and impact match a single target, the viewer can reconstruct a missing elemental spell, Twinflame echo or trident shot. These visual estimates leave the saved damage unchanged.

</details>

<details>
<summary>Which details reach other viewers?</summary>

When the relay and viewer support extended scenes, the shared replay can carry the same map data and visible ground items as the local replay. Older viewers receive a compatible copy with a smaller instance map and fewer distant items when available. A cached older copy can be upgraded without extending its expiry.

An extended replay can use up to 807,507 bytes across its 3D track, optional Real View, map data and up to 4,096 ground item intervals. Actual size depends on the fight. Older relay formats allow 80,000 bytes for both views combined or 20,480 bytes for standard compatibility. After a size rejection the plugin can retry with a smaller copy, omit optional details or fall back to 3D. A clip that cannot fit stays local when possible.

</details>

## Sharing and privacy

**Choose what leaves your device.** Closing the initial prompt leaves the plugin offline. You can still watch demos and saved replays. Turning sharing off stops future uploads. It cannot recall copies already received by the relay or other viewers.

| Mode | What happens |
| --- | --- |
| **Accept sharing and start viewing** | Automatically share eligible personal deaths and announced HCW kills, including supported Real View data. Selected sharing clients also forward recognized public HCW notices. |
| **Viewer only** | Watch shared replays. Your own eligible deaths and HCW kills stay local in 3D. No automatic uploads, cursor or click recording, or forwarding of announcements. |
| **Both online modes off** | Disconnect from the relay. Demos and existing local replays remain available. |

**Viewer only** is available under **Recent Deaths** or **Settings → Recording & sharing**. To share a single 3D recording, log in as the character that recorded it, choose **Share** and confirm. This omits Real View and your bank estimate. The next recording stays private.

<details>
<summary>Preview the sharing choices in Settings</summary>

![The automatic sharing prompt explains data, retention, HCW notices and the relay.](docs/media/2.0/sharing.png)

![Viewer only confirmation with automatic uploads disabled.](docs/media/2.0/viewer-only.png)

</details>

### What can be included?

- Character names, combat levels, location, game mode, skills, total level, appearance, terrain, combat events and visible ground items with quantities. A PK can include both names and other recorded combat participants.
- Your inventory and equipment, including stack sizes. Automatic sharing can request your boss KC and rank from the relay using your character name. Your own death can include an estimated bank total. The bank item list stays private. PKs and one-time shares exclude the estimate.
- Real View can include camera movement, viewport, interface layout, in-game pointer positions, clicks, selected menu actions, active tabs, item changes, XP drops, timers and timed game sound IDs. The public track drops friend and clan minimap markers and player references from recorded menu options.
- The plugin captures no screen video, keystrokes, chat history or audio samples. Forwarded [public HCW announcements](#hcw-on-regular-worlds) are a separate feature.
- In either online mode the relay sees your IP address and a random session ID. An uploaded character name can be linked to the uploading connection. Replay recipients do not receive your IP address. RuneLite does not verify the relay.

### When does automatic sharing apply?

| Event | Required evidence |
| --- | --- |
| Hardcore Worlds death | Your own death and confirmation of HCW status loss |
| HCW player kill | A public game announcement naming you as the killer and evidence of the matching opponent |
| Hardcore Ironman death | Your own death and a transition out of hardcore status |
| Hardcore Group Ironman life loss | Your own death, a personal loss message and a group life or status change |

A change to the group counter alone is insufficient. Viewing filters do not restrict who can see your shared replay.

### Storage and delivery

- Shared recordings and included player names can appear in **Recent Deaths** for up to seven days. Downloads also expire after up to seven days. Watching again never extends expiry. Older copies can expire sooner.
- Your saved deaths and starred copies remain on the device until unstarred. Other viewers can keep their own copies. If you unstar a copy at least seven days old, the plugin asks before deleting it immediately.
- **Shared** means the relay acknowledged the upload. It gives no viewer count. Temporary failures can trigger retries five seconds apart. Use **Try again** and confirm for a failed saved upload. Logging out or changing modes cancels pending uploads.

## Development

Use JDK 17. The plugin targets Java 11 and uses the Plugin Hub standard build.

```shell
./gradlew build verifyDevJar
./gradlew run
```

The public JAR uses `src/main`. The offline JAR adds `src/dev` for `::killcamtest`, capture tools, an upload preview and a synthetic battle. It omits the live relay marker. Accepting local testing on a profile shared with a live client clears previous live approval. See the [third-party notices](src/main/resources/META-INF/THIRD-PARTY-NOTICES.txt) for bundled code and palette credits.

<details>
<summary>Build checks and development clients</summary>

`./gradlew verifyReleaseJar verifyDevJar` checks packaged classes, the Java target, notices, markers, palette and demos without launching a client. The release check also runs during `build`. Tests cover death confirmation, pairing and fallback, scene data, playback, privacy, compatibility, delivery and expiry. The renderer compiles the [cache readers](src/main/java/se/sandr/killcam/cache) it uses from RuneLite source.

To estimate production Java size without comments, run `node src/test/review-size.cjs` with `js-tiktoken` available or pass a local directory containing `tikTokenizerWorker.js` and both encoding tables. This is a local estimate.

Run `./gradlew --continuous publishDevBundle` in a second terminal to rebuild and reload the plugin after source changes. The development launcher watches the last successful build. Use the same `-PhcwDevBundle` path to share builds between development clients. `-PhcwDevHome` selects an existing development profile directory.

For development client login, see [Using Jagex Accounts](https://github.com/runelite/runelite/wiki/Using-Jagex-Accounts).

</details>

## Credits

- Thanks to the [Hardcore Death Cannon](https://github.com/Bitter-Coast/hardcore-death-cannon) team for inspiring the connection to Hardcore Worlds death broadcasts.
- [Tick Replay Logger](https://github.com/rstubbs94/tick-replay-logger) inspired logging game events tick by tick for compact replays.
- [Encounter Replay](https://github.com/mrgnomnom/encounter-replay) inspired reconstructing the scene in 3D from the local game cache.
- [Creators Kit](https://github.com/ScreteMonge/creators-kit) provided the colour palettes used to recreate the player's appearance.
- [RuneLite](https://github.com/runelite/runelite/tree/master/cache) provided the cache readers used to load terrain and game definitions.
- [Bank Memory](https://github.com/Lazyfaith/runelite-bank-memory-plugin) inspired remembering bank contents to estimate bank value in the early prototype.
