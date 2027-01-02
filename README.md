# HC Kill Cam

https://github.com/user-attachments/assets/a67d2f29-a850-4d43-a823-e9df238b9240

**Run It Back** · [HC Kill Cam 2.0 preview](https://github.com/Dextiz/hcw-killcam/pull/4) · 57 seconds · Unmute for sound

**Version 2.1**

Watch the last **10 seconds before** a Hardcore death and up to **4 seconds after**. Follow the player's camera, fly around the scene in 3D or watch both sides of a Hardcore Worlds fight on one timeline.

[Plugin Hub](https://runelite.net/plugin-hub/show/hcw-killcam) · [Boss replays](#boss-replays) · [Controls](#watching-replays) · [How it works](#how-it-works) · [Sharing and privacy](#sharing-and-privacy)

## What's new in 2.1

- **Full Replay** adds up to an hour of local history. Trim either end and save a separate replay to share by code.
- **Private groups** let you choose which of your deaths to share with friends. Public Hardcore sharing stays independent.
- **Local PKs** save automatically in selected PvP activities. Sort by biggest PK, hit or loss.
- **Replay codes** let you share a local clip on demand. Import a code in Local or right-click it in chat.
- **Recent Deaths** loads public thumbnails in batches and caches them locally. Choose Previews or Compact, sort by time, total level or bank value, and click the crossed swords to start with PK Cam.
- **Right-click** to open chat replays by default. You can switch back to left-click in settings.
- **Playback** improves NPC movement, click placement in Modern Resizable and item stacks. New recordings capture short NPC attacks, the start of camera turns and more points along projectile paths. Toggle ground item labels with quantities and value colours.
- **Nearby players** appear in new shared replays, including teammates and spectators. Up to 50 other players can appear at once. Visible outfits and movements are included. Names and combat levels remain limited to the recorder and combat participants.
- **Storage** keeps uploads on the server indefinitely. Public listings last up to seven days. Code shares stay available to anyone with the code.

[![Split Screen shows Ash Scout on 1 HP and Birch Guard on 0 HP at the same instant.](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/split-screen.png)](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/entrana.mp4)

**[Watch the Entrana duel · 29 seconds](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/entrana.mp4)** · A simulated Dharok fight. The two cameras share the same clock. The video is silent.

## Supported modes

| World | Event |
| --- | --- |
| Hardcore Worlds (HCW) | Your death or an announced player kill |
| Regular worlds · Hardcore Ironman (HCIM) | Confirmed loss of Hardcore status |
| Regular worlds · Hardcore Group Ironman (HCGIM) | Confirmed loss of a group life |

Unconfirmed Hardcore losses stay local. Under **Types of deaths**, choose which replays to receive. **Normal Worlds** offers **HCIM**, **HCGIM** or **Both** and defaults to **Off**. You can also filter by friends, clan or minimum total level. Viewing filters never enable sharing.

## Local replays

Ordinary deaths and credited PKs on regular worlds are saved in **Local**. Play them offline, even if you have automatic Hardcore sharing enabled. **PK Kill Cam** defaults to Wilderness, PvP Worlds, Bounty Hunter and PvP Arena. Castle Wars, LMS, Soul Wars, Clan Wars, Fight Pits and Deadman are optional.

**Save buffer** in Local saves the available buffer as a playable clip without waiting for a death. Recording continues. With the buffer off, select a duration first. Manual clips stay local unless you share them by code.

Right-click a saved replay in Local or Local Downloads and choose **Delete**. **Delete forever** removes that local replay, including any attached full recording. Separately saved edits and shared copies remain.

Use the clock in **Local** to choose how much history to keep before your next death. The default is **Off**. Choose 15, 30 or 60 seconds, or 5, 15, 30 or 60 minutes. The plugin buffers gameplay data on disk. A short session, an interruption or limited storage can shorten the available history. Play, chat and autoplay still open the standard 10 + 4 seconds.

Open a saved buffer clip or your own edit to trim it again. The clock beside a death opens **Full Replay**. Switch back with **Death Replay**, or choose **Edit** and drag either end of the timeline. Scroll over a handle to adjust it in 0.1 second steps. Select at least one second and click **Save as new replay**. Your original stays intact.

Share an edit by code after confirmation. Only the chosen interval and the state needed to render it are included. Edits require a compatible client and can be up to 192 MiB. Unconfirmed losses stay local.

Choose **Share** and confirm to upload an ordinary replay to `hcw.sandr.se/api/killcam/codes`. Anyone with the code can watch, save or forward it indefinitely. The clip never appears in **Recent Deaths**. Shared copies exclude your bank estimate. The server sees your IP address.

In **Local**, select the download icon and choose **Import Replay**. You can also right-click a chat message containing one replay code such as `HCKC-XXXX-XXXX` and choose **Import Replay**. Codes ignore capitalization. Older eight- and ten-character codes still work. These unverified recordings stay in **Downloads** for offline playback. Select the download icon again to return to your clips.

## Private groups

Select the people icon to create a group or enter a private invite code (`HCG-XXXX-XXXX`). Use the group dropdown to switch views, join or create another group. All groups with matching filters receive new deaths regardless of which one is visible. Joining opts this character into automatic group sharing, including in Viewer only or Local mode. The group receives new, eligible standard deaths. Your buffer, edits, PK wins, bank estimate and chat history are excluded. Your usual public Hardcore preferences still apply.

**Group settings** lets the owner set rules, lock invitations and manage membership. **My sharing** lets you narrow the allowed account types and activities, pause uploads and control notifications. Both sets of filters must match. Activity is inferred from recorded gameplay and can be ambiguous. A group membership does not prove a player's Jagex identity.

The private service at `hcw.sandr.se/api/killcam/groups` receives your player name and IP address. Membership is saved on this device. Group recordings are retained indefinitely. Play downloads a copy to **Local Downloads**. Leaving stops future sharing and access to the group. Members keep copies they already downloaded.

GP values estimate the loot RuneLite observed or the items missing after respawn. A dash means no value was available. Older recordings may lack scores.

## Try a replay

1. **HC Kill Cam** is enabled by default. If you previously turned it off, enable it in RuneLite's plugin settings. Open the sidebar and choose **Viewer only** under **Recent Deaths** to watch shared clips without automatic uploads.
2. Select **Play** for a new clip or **Replay** for one you've watched.
3. Choose **Real View** to follow the recorded camera or **3D Replay** to control the camera yourself. An older recording without a camera opens in 3D.

Select the magnifying glass to search across pages by player name. Press **Esc** to close the search. Use the arrows below the list to browse up to 40 entries per page. Sort the shared archive by time, total level or bank value. Star a clip to keep it under **★**.

## Watching replays

Right-click a replay link or matching HCW death message and choose **Play Kill Cam**. To open replays with a left-click instead, turn off **Chat > Require right-click** in HC Kill Cam settings. **New deaths** defaults to **Sound only**. If you choose **Camera icon**, drag it to move it or click to play.

Turn off **Chat > Replay links** to hide new chat links. The camera icon and sound work even with **HCW on regular worlds** turned off. New profiles use **You Are Dead!** at 30% volume.

When both players share matching, verified HCW recordings, **PK Cam** and **Death Cam** switch perspectives at the current time, even in 3D. **Real View** is available for each player who shared camera data. **Split Screen** requires both cameras. Choose **Real Play First** or **3D Replay First** under **Replay style**. Clips without a recorded camera always open in 3D.

| PK Cam | Death Cam |
| --- | --- |
| ![Ash Scout lands the last hit at 1 HP.](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/pk-cam.png) | ![Birch Guard takes a 99.](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/death-cam.png) |

| Action | Control |
| --- | --- |
| Pause or seek | Click the picture or Play to pause or resume. Drag the timeline to seek. |
| Adjust replay audio | Click the speaker to mute. Drag or scroll over the volume slider |
| Turn, pan or zoom in 3D | Drag, **Shift + drag** or use the mouse wheel. Double middle-click to reset |
| Inspect an actor or a pile of items | Right-click in the replay. Scroll through long lists |
| View inventory, equipment or skills | Click **HC Kill Cam**. Use **−** or **+** by the name to collapse or restore the card |
| Check a profile value | Hover over the highest skill, highest boss kill count or bank estimate |
| Move or resize the window | **Alt + drag** to move. Drag the lower-right corner to resize |
| See the controls | Right-click the title bar |

![A read-only replay menu lists 62 dragon bones and 3,400 coins.](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/inspect-loot.png)

The inspection menu reads recorded data. It cannot issue game actions. New replay alerts and recorded game effects have separate sound settings.

## Boss replays

[![The Corrupted Hunllef on the tiled arena floor.](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/gauntlet-smoothing.png)](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/gauntlet-smoothing.mp4)

**[Corrupted Gauntlet · 14 seconds](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/gauntlet-smoothing.mp4)** · Rendered from a replay in 2.0 with RuneLite's Animation Smoothing enabled. The floor stays visible beneath overlapping effects.

<details>
<summary>Earlier 2.0 clips from the Gauntlet and Doom of Mokhaiotl</summary>

Choose a screenshot to watch that camera angle. Each row shows the same moment from two views. The controls have changed since these clips were made.

| Real View | 3D Replay |
| :---: | :---: |
| [<img src="https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/gauntlet-real-view.png" alt="The Corrupted Hunllef hits for 57 with the Prayer tab open." width="480">](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/gauntlet-real-view.mp4)<br>[Corrupted Gauntlet · Real View](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/gauntlet-real-view.mp4) | [<img src="https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/gauntlet-3d.png" alt="The same 57 hit from above the red floor tiles." width="480">](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/gauntlet-3d.mp4)<br>[Corrupted Gauntlet · 3D Replay](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/gauntlet-3d.mp4) |
| [<img src="https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/doom-real-view.png" alt="Doom of Mokhaiotl faces a player on 5 HP beside a yellow orb." width="480">](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/doom-real-view.mp4)<br>[Doom of Mokhaiotl · Real View](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/doom-real-view.mp4) | [<img src="https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/doom-3d.png" alt="The same yellow orb, player and boss from the free camera." width="480">](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/doom-3d.mp4)<br>[Doom of Mokhaiotl · 3D Replay](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/doom-3d.mp4) |

</details>

## How it works

The plugin keeps a short rolling record of gameplay events. It uses RuneLite's local game cache to recreate models, animations, terrain, icons and item stacks. **Real View** also reconstructs supported interface panels, the recorded camera, cursor and game sound effects when available. The chat area displays the HC Kill Cam title.

- A scene can include visible ground items across **59 × 59 tiles** and **9 × 9 chunks per plane** with rotations, heights and bridges across four planes.
- Health bars, hitsplats, projectiles and effects use recorded positions and timing where available. Overheads and interface graphics scale separately from the 3D scene.
- With **Animation Smoothing** enabled, the viewer interpolates compatible poses between recorded changes. Toggling it also works while paused. The replay clock and damage timings stay the same.
- Replay graphics use RuneLite's game cache. The viewer renders the scene independently of your in-game GPU or 117 HD settings.

Playback depends on the game revision, data captured, available assets and memory. Some map decorations and interfaces are simplified. Older recordings may open in 3D without the camera or extended scene. Uploading requires a relay that supports the 80,000-byte format with player health bars. The hosted relay also serves compatible versions to older viewers. The plugin cannot recover events missing from a recording.

## Sharing and privacy

Where the relay enables streaming, the plugin keeps one connection open for new replays. If the stream is unavailable or interrupted, the plugin resumes regular requests from the last complete event. With every death type turned off, the plugin can still check upload support without subscribing to replays. Your sharing choice stays the same.

Open **Recording & sharing** to review your choice. Closing the initial sharing prompt keeps the plugin offline.

| Mode | What happens |
| --- | --- |
| Viewer only | Watch shared replays. Your own 3D replays omit cursor and clicks. No automatic public uploads or announcement forwarding. Private groups require separate opt-in. |
| Death Replay Sharing | After consent, eligible replays are shared automatically. Selected HCW clients can also forward the game's public death announcements |
| Both settings off | No public feed or public uploads. Private groups and manual codes work separately. |

A shared replay may show your name and other combatants' names, combat and skill levels, location, game mode, visible items and quantities, inventory, gear, terrain, boss KC, rank and a bank estimate. Bank contents stay local. Real View can include in-game cursor movement, clicks, interface actions and sound effect IDs. There is no screen capture, keystroke logging, microphone recording or chat history.

Public HCW notices may include names, total levels, damage, killers and regions. **HCW on regular worlds** defaults to on. Turn it off under **Extra** to hide these notices. This setting only controls what you receive. Private, friends and clan chat are excluded.

The community relay at `hcw.sandr.se/api/killcam/events` sees your IP address and a random session ID. RuneLite does not operate or verify the relay. The plugin can fetch prices from `/api/prices` to estimate value locally. With automatic sharing enabled it can send your player name to `/api/killcam/hiscores` for boss KC and rank.

The server keeps uploaded recordings indefinitely, including recordings already in the archive when this change took effect on 1 January 2027. Public listings and public downloads expire after **up to seven days**. Unstarred copies from the public feed expire locally after seven days. Viewers can keep starred copies. Public replays may be recorded and featured in livestreams, YouTube videos and other community content.

Your own saved recordings and favorites stay on your device. This build uses `history-v1` and does not migrate older storage formats. Keep a backup before changing versions.

## Development

Use JDK 17 with the Gradle wrapper. The client targets Java 11.

```sh
./gradlew clean build offlineJar
```

On Windows use `gradlew.bat clean build offlineJar`. Under `build/libs`, `hcw-killcam.jar` is the standard build. `hcw-killcam-offline.jar` omits the live relay marker. Load only one build at a time. Neither JAR includes the recordings or preview videos.

[License](https://github.com/Dextiz/hcw-killcam/blob/c3536135af8fa36b9a89603965a97af375c1ad1c/LICENSE) · [Third-party notices](https://github.com/Dextiz/hcw-killcam/blob/c3536135af8fa36b9a89603965a97af375c1ad1c/src/main/resources/META-INF/THIRD-PARTY-NOTICES.txt)

## Credits

*Created using intellectual property belonging to Jagex Limited under the terms of [Jagex's Fan Content Policy](https://legal.jagex.com/docs/policies/fan-content-policy). This content isn't endorsed by or affiliated with Jagex.*

- Thanks to the [Hardcore Death Cannon](https://github.com/Bitter-Coast/hardcore-death-cannon) team for inspiring the connection to Hardcore Worlds death broadcasts.
- [Tick Replay Logger](https://github.com/rstubbs94/tick-replay-logger) inspired logging game events tick by tick for compact replays.
- [Encounter Replay](https://github.com/mrgnomnom/encounter-replay) inspired reconstructing the scene in 3D from the local game cache.
- [Creators Kit](https://github.com/ScreteMonge/creators-kit) provided the colour palettes used to recreate the player's appearance.
- [RuneLite](https://github.com/runelite/runelite/tree/master/cache) provided the cache readers used to load terrain and game definitions.
- [Bank Memory](https://github.com/Lazyfaith/runelite-bank-memory-plugin) inspired remembering bank contents to estimate bank value in the early prototype.
