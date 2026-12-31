# HC Kill Cam

https://github.com/user-attachments/assets/a67d2f29-a850-4d43-a823-e9df238b9240

**Run It Back** · [HC Kill Cam 2.0 preview](https://github.com/Dextiz/hcw-killcam/pull/4) · 57 seconds · Unmute for sound

**2.0.1** is [in review on the RuneLite Plugin Hub](https://github.com/runelite/plugin-hub/pull/23438). [Browse the 2.0.1 source](https://github.com/Dextiz/hcw-killcam/tree/c3536135af8fa36b9a89603965a97af375c1ad1c).

Watch the last **10 seconds before** a Hardcore death and up to **4 seconds after**. Follow the player's camera, fly around the scene in 3D or watch both sides of a Hardcore Worlds fight on one timeline.

[Plugin Hub](https://runelite.net/plugin-hub/show/hcw-killcam) · [Boss replays](#boss-replays) · [Controls](#watching-replays) · [How it works](#how-it-works) · [Sharing and privacy](#sharing-and-privacy)

## What's new in 2.0.1

- Replays loop by default unless another replay is queued. Turn off **Extra → Loop replays** to play each clip once.
- Hide replay links in chat and choose which view opens first.
- Switch between PK Cam and Death Cam in 3D when both players share an HCW fight.
- See more accurate projectiles, hitsplats and boss effects.
- Find ordinary deaths on regular worlds in Local Deaths. These stay on your device.

[![Split Screen shows Ash Scout on 1 HP and Birch Guard on 0 HP at the same instant.](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/split-screen.png)](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/entrana.mp4)

**[Watch the Entrana duel · 29 seconds](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/entrana.mp4)** · A simulated Dharok fight. The two cameras share the same clock. The video is silent.

## Supported modes

| World | Event |
| --- | --- |
| Hardcore Worlds (HCW) | Your death or an announced player kill |
| Regular worlds · Hardcore Ironman (HCIM) | Confirmed loss of Hardcore status |
| Regular worlds · Hardcore Group Ironman (HCGIM) | Confirmed loss of a group life |

Ordinary deaths on regular worlds stay in **Local Deaths** and cannot be shared. Unconfirmed Hardcore losses also stay local. Under **Types of deaths**, choose which replays to receive. **Normal Worlds** offers **HCIM**, **HCGIM** or **Both** and defaults to **Off**. You can also filter by friends, clan or minimum total level. Viewing filters never enable sharing.

## Try a replay

1. Open **HC Kill Cam** in the RuneLite sidebar. Choose **Viewer only** under **Recent Deaths** to watch shared clips without automatic uploads.
2. Select **Play** on a gold entry. Watched clips turn gray and show **Replay**.
3. Choose **Real View** to follow the recorded camera or **3D Replay** to control the camera yourself. An older recording without a camera opens in 3D.

Search by player name across pages. Press **Esc** to clear the search. Use **Prev page** and **Next page** to browse up to 40 entries at a time. Sort the shared archive by time, total level or bank value. **Local Deaths** holds your own recordings. Star a clip to keep it under **★**.

## Watching replays

Turn off **Replay announcements** to hide new **Click to play** chat links. The camera icon and sound work even with **HCW on regular worlds** turned off. New profiles use **You Are Dead!** at 30% volume.

When both players share matching, verified HCW recordings, **PK Cam** and **Death Cam** switch perspectives at the current time, even in 3D. **Real View** is available for each player who shared camera data. **Split Screen** requires both cameras. Choose **Real Play First** or **3D Replay First** under **Replay style**. Clips without a recorded camera always open in 3D.

| PK Cam | Death Cam |
| --- | --- |
| ![Ash Scout lands the last hit at 1 HP.](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/pk-cam.png) | ![Birch Guard takes a 99.](https://raw.githubusercontent.com/Dextiz/hcw-killcam/c3536135af8fa36b9a89603965a97af375c1ad1c/docs/media/2.0/death-cam.png) |

| Action | Control |
| --- | --- |
| Pause or seek | Click play or drag the timeline |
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

Open **Recording & sharing** to review your choice. Closing the initial sharing prompt keeps the plugin offline.

| Mode | What happens |
| --- | --- |
| Viewer only | Watch shared replays. Your eligible deaths and HCW kills stay local in 3D without cursor or clicks. A one-time share requires confirmation and leaves out the bank estimate. No automatic uploads or announcement forwarding |
| Death Replay Sharing | After consent, eligible replays are shared automatically. Selected HCW clients can also forward the game's public death announcements |
| Both settings off | Stay disconnected from the replay relay |

A shared replay may show your name and other combatants' names, combat and skill levels, location, game mode, visible items and quantities, inventory, gear, terrain, boss KC, rank and a bank estimate. Bank contents stay local. Real View can include in-game cursor movement, clicks, interface actions and sound effect IDs. There is no screen capture, keystroke logging, microphone recording or chat history.

Public HCW notices may include names, total levels, damage, killers and regions. Starting with 2.0.1, **HCW on regular worlds** defaults to on for new and existing profiles. Turn it off under **Extra** to hide these notices. This setting only controls what you receive. Private, friends and clan chat are excluded.

The community relay at `hcw.sandr.se/api/killcam/events` sees your IP address and a random session ID. RuneLite does not operate or verify the relay. The plugin can fetch prices from `/api/prices` to estimate value locally. With automatic sharing enabled it can send your player name to `/api/killcam/hiscores` for boss KC and rank.

Public recordings and downloaded copies expire after **up to seven days**. Viewers can keep starred copies. Public replays may be recorded and featured in livestreams, YouTube videos and other community content.

Your own saved recordings and favorites stay on your device. This build uses `history-v1` and does not migrate older storage formats. Keep a backup before changing versions.

## Development

To build 2.0.1, check out [the submitted commit](https://github.com/Dextiz/hcw-killcam/tree/c3536135af8fa36b9a89603965a97af375c1ad1c) and use JDK 17 with the Gradle wrapper. The client targets Java 11 and compiles against RuneLite 1.13.10.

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
