# HCW Kill Cam

HCW Kill Cam is a standalone RuneLite plugin that reconstructs your own Hardcore Worlds death from recorded gameplay events. It plays up to seven seconds before and seven seconds after the death, including a change to the respawn scene when those events are available.

**Install** · [HCW Kill Cam on the RuneLite Plugin Hub](https://runelite.net/plugin-hub/show/hcw-killcam).

## What's new in 1.1.3

- Downloaded replays stay on this device for up to 24 hours after the first download and can be replayed without fetching them again, even after restarting RuneLite.
- Star a replay to keep a separate permanent local copy. Favorites stay playable after both the shared replay and the temporary download expire, until you remove the star.

## What's new in 1.1.2

- Click the **backpack** or **equipment** icon next to the player card to see what the recording player carried at the time of the death or PK. Click again to close the panel. Scrubbing through the replay keeps that snapshot in place. Shared snapshots require support from both clients and the relay. Older replays can show visible gear only.
- If you previously enabled **Death Replay Sharing**, review the updated notice before automatic uploads resume. The snapshot can include item quantities. **Viewer only** still requires confirmation for each replay you share.
- New recordings capture more of Zulrah's projectiles, including attacks aimed at the ground and shots where the game initially omits the attacker.
- In combat the plugin checks the player and primary NPC for changes every client tick (about 20 ms). It records finer turns and movement between tiles. Low-memory safeguards and the 20 KiB upload limit still apply.

## What's new in 1.1.1

- Your confirmed HCW deaths are saved on this device in every mode. They survive a restart and stay until you remove the star.
- In **Viewer only**, your own announced PKs are also saved automatically. Click **Share** and confirm to upload one saved death or PK without your bank estimate. Future replays stay private. If an upload fails, use **Try again** in the sidebar.
- The plugin now recognizes more in-game death announcements and handles duplicate or out-of-order events, including announcements that arrive while the respawn area loads.

## What's new in 1.1.0

- **Death replays** shows whether your replay was shared. If the relay is temporarily unavailable, you can retry from the sidebar after the automatic attempts finish.
- A death just after login can still be replayed. The timeline shows how much of the opening seven seconds was available.
- Replays follow the player with a standard camera. Movement between tiles, attacks, equipment changes, boss transformations and arena effects use the recorded event timing.
- Busy fights and repeated playback use fewer temporary objects. The plugin reuses matching animation poses, loads the map in smaller steps and scales replay frames on a worker thread.

## Interactive demos

The three demos are available in the **Death replays** sidebar. Click **Play** beside a demo or select **Hide demos** to collapse that list. Alternatively, log in on any world and type `::killcamdemo` in RuneLite chat. Repeat the command to cycle through **Demo CG** (Corrupted Gauntlet), **Demo Doom** and **Demo Obor**. Add `cg`, `doom` or `obor` to play a specific clip. `::deathreplay` opens Demo CG if you have no recent replay. The clips stay local.

## Obor demo

![The Obor death replay in RuneLite with its timeline and playback controls visible.](docs/media/latest-replay.webp)

https://github.com/user-attachments/assets/cbd9e27e-0387-4878-8d7f-b6c16e8cd544

[Download the 26-second MP4](docs/media/obor-demo.mp4). This recording shows the development build, including the experimental boss and bank stats.

## Doom and Dragons replays

![Doom replay in RuneLite showing a projectile mid-flight.](docs/media/doom-replay.png)

![Dragons replay in RuneLite showing two dragons and hitsplats in a purple cave.](docs/media/dragons-replay.png)

## Playback

- Hover over the replay to pause, resume or drag the timeline. Close it with the top-right button.
- Drag inside the replay to rotate its camera, Shift-drag to pan and scroll to zoom. Double-click the middle mouse button to reset the replay camera.
- Hold Alt and drag to move the replay window. Drag the lower-right corner to resize it. Setting **Replay size** to zero restores automatic sizing.
- Right-click a matching game death broadcast and choose **Play Kill Cam**. Type `::deathreplay` to open your latest replay from the current RuneLite session.
- Choose a game sound or a local WAV, AIFF or AU file up to 2 MB in the settings. The default is Ice Barrage at 20%.

## How it works

### Capture and playback

HCW Kill Cam samples game state in a rolling in-memory buffer. A confirmed Hardcore Worlds death anchors a 14-second replay with seven seconds on either side. If you die soon after login or a scene change, playback starts at the first available sample. The timeline marks any missing lead-in. The replay stores positions, equipment, animation states, projectiles and other gameplay events as compact binary data compressed with raw DEFLATE.

Version 1.1 uses a standard starting camera that follows the player. Your camera movements stay on your device. The new format supports positions within a tile, simultaneous movement and attack animations, NPC transformations, changing scenery and arena effects. The viewer can still rotate, pan and zoom independently.

The plugin redraws the scene inside RuneLite using terrain, models, sprites and animation sequences from the local game cache. The event data supplies what happened and when. The cache supplies what it looks like. The replay timeline controls playback and the viewer can move the camera.

### Sharing and privacy

**Accept sharing** allows uploads after a confirmed loss of Hardcore status or a PK announced by the game on a Hardcore World. Uploads go through our HTTPS relay. Clients negotiate the replay format with the relay. If the relay has yet to reply, replays with a missing lead-in and killer-perspective replays wait up to 30 seconds for a compatible format. You can retry after a timeout. The new format has a **20 KiB** limit (20,480 compressed bytes). Older relays may cap uploads at 8 KiB. If a replay is too large, the plugin tries stronger compression, then reduces scenery detail, sample frequency and secondary actors as needed. If the relay rejects the size, the plugin tries one smaller upload. A replay that still exceeds the limit stays local when possible.

In a local test, a simulated death with a respawn used 994 bytes. A synthetic fight with ten NPCs and ten other players used 2,513 bytes. These measurements exclude HTTP overhead. The amount of movement, effects and equipment changes affects the size.

The **Death replays** sidebar shows the upload status for your own recordings. **Shared** means the relay acknowledged the upload with HTTP 204. It does not confirm that anyone watched the replay. A temporary connection failure or HTTP 408, 429 or 5xx triggers up to two retries at five-second intervals. If delivery fails, the sidebar shows **Failed**. Click **Try again** and confirm to resend a saved death or a PK recorded in **Viewer only**. The button is available after a restart when you log back in with the recorded character and connect in either online mode. Failed uploads never resume automatically after logout. For PKs recorded with **Death Replay Sharing** enabled, retries are available while the replay remains in session history and sharing stays on. Logging out or changing sharing mode cancels pending uploads.

The relay can serve a compatible version of a complete replay to older clients. A replay with a missing lead-in requires version 1.1. Older favorites and the three bundled demos still play locally.

The server sees the connecting IP and receives a randomly generated session ID. **Viewer only** requests shared replays and never uploads your replays automatically. A shared upload can include character names, location, inventory and equipment, including stack sizes. The author's own death replay can include their estimated bank value. Live autoplay uses a matching in-game death announcement on the viewer's client.

### Recent deaths

The live relay keeps shared uploads for up to 24 hours. This includes new uploads from older versions with **Death Replay Sharing** enabled. **Recent deaths** loads up to 40 entries of metadata per page and sorts them on the server. The plugin downloads the replay payload when you press **Play** or the star. Played clips are cached on your device for 24 hours from download (up to 512 clips, oldest removed first). They appear as Downloaded in the main replay list and play without fetching the clip again, even after a restart or after the relay expires the original. The star keeps a copy until you remove it.

## Recording and privacy

On a Hardcore World, the plugin keeps a rolling buffer in memory. In all modes, the plugin automatically saves your own confirmed HCW deaths on this device before trying to upload them. These local copies survive logout and restart. Remove the star beside a replay to delete its saved copy. Turning on sharing later does not upload previously saved replays.

To confirm your own death, the plugin checks for two of three signals on the same Hardcore World. It looks for a local death (`ActorDeath` or the game's own death message), the Hardcore Death Choice interface and a game announcement naming your character. These can arrive in any order. Repeated signals count once. A death announcement alone, player chat or a death on an ordinary world cannot trigger a recording.

The clip records the local player's appearance, movement and health. It can include up to 10 nearby NPCs and 10 other players, with their movements, attack animations and projectiles. RuneLite cache assets provide the scene, equipment, models, hitsplats and overhead icons. The camera and playback controls affect the replay window only.

The separate session history stays in memory for up to one hour. Session history and queued replays clear on logout or plugin shutdown. The star in the **Death replays** sidebar saves the selected clip on this device until you unstar it. Saved clips can contain the same details shown in the replay, including the estimated bank value.

## Death replay sharing

On first start, choose **Accept sharing** or **Viewer only** in the **Death Replay Sharing** dialog. **Accept sharing** covers live sharing and up to 24 hours in the replay history. Closing the dialog leaves both options off. You can turn either option on later in the plugin settings.

**Death Replay Sharing** and **Viewer only** are opt-in modes and are mutually exclusive. Sharing uploads a compact log of gameplay events when the game confirms the loss of Hardcore status or announces your PvP kill on a Hardcore World. A killer-perspective replay requires the plugin to have observed the announced victim in combat during the preceding seven seconds. A clip covers up to seven seconds before and seven seconds after the event. It includes the sender's character name, equipment, inventory, stack sizes, location and gameplay events. A clip from the killer's perspective also includes the victim's name. Only a clip of the sender's own death can include their estimated bank value. The plugin only shares other player tracks when it can match the PvP opponent to an observed fighter. A matched PvP replay can show gear, movement, animations and projectiles from up to ten other players involved in the fight. The opponent's track is prioritized within the replay size limit. The plugin uses observed targeting, combat activity and projectiles to select other fighters. These extra player tracks contain no character names. This selection is a best effort. Gear and location may still be recognizable. The demos and test replays stay local. The standard development launcher runs without a connection to the live relay.

After updating from a version that only shared visible gear, accept the updated sharing notice before automatic uploads resume. Only the recording character supplies inventory and equipment contents. For a PK replay these belong to the killer. The snapshot contains item IDs, slot positions and quantities. It omits the contents of the bank and any bags or pouches.

The plugin leaves the snapshot out of the upload if the relay does not advertise `HCW-Items` support or if adding the snapshot would exceed 20 KiB. Your local copy keeps the snapshot. Older viewers receive the existing replay format.

The client's estimate comes from the last bank it saw in that session. In sharing mode, the client can download a common price list from the VPS without sending bank item IDs or quantities. The bank field contains only the estimated total and a flag for missing prices. Everyone who receives it sees the same amount beside the coins icon. If the player hasn't opened their bank or the client can't estimate a value, the card displays `null`.

When playing a shared Hardcore Worlds death, clients look up the replay subject's public HCW Hiscores on the VPS. The response supplies total level, highest skill and best-ranked boss with kill count and rank. The lookup sends the replay subject's name. It excludes the viewer's own character in **Viewer only** and is disabled for local playback, demos and ordinary-world tests.

### Viewer only

**Viewer only** saves your confirmed HCW deaths and your own PKs on this device until you remove the star. A PK requires a game announcement naming you as the killer and a matching opponent observed in combat in the previous seven seconds. The sidebar lists the victim’s name followed by **PK**. Viewer only never uploads replays automatically or records your bank estimate.

- To share one replay, log in with the character who recorded it, open **Death replays** and click **Share**. Review the warning and choose **Share this replay** or **Cancel**. Our server can link your character name to your IP address. Other plugin users can see your name, equipment, inventory, stack sizes, location, total level when available and up to 14 seconds of gameplay. A PK shows both the killer’s and the victim’s names. Viewers can save their own copies.
- If an upload fails, click **Try again** and confirm. Viewer only excludes the bank estimate even when you retry a death originally captured with sharing enabled. The saved copy stays intact.
- Confirmation applies to one replay and its automatic delivery retries. Future replays stay private. A replay shared later can appear in **Recent deaths** for up to 24 hours after upload. Live playback still needs a matching in-game death announcement.

### Relay and history

Both online modes connect to our VPS over HTTPS, so it can see the connection's IP address. Viewers connect through the VPS and do not receive each other's addresses. Connected clients have 30 seconds to retrieve a replay from the live feed. The separate 24-hour archive caches up to 64 replays in memory and loads older entries from disk as needed.

Open **Recent deaths** in the **Death replays** sidebar to browse clips shared in the last 24 hours. Sort by newest, highest total level or highest estimated bank value. Replays with missing values appear after those with known values. It works in **Viewer only** and **Death Replay Sharing**. The list follows your death filters and downloads the replay when you click **Play** or the star. The replay can include the same details as the live clip, including the estimated bank value. The relay archives only clips sent with consent for 24-hour sharing. The archive stores up to 2,048 clips and removes expired clips automatically. It lists uploads received by the relay. Live autoplay still uses the death broadcast your client receives in game.

When enabled, automatic playback waits for the viewer's RuneLite client to receive a matching game broadcast. It matches the deceased player's name and, for a killer's perspective, the killer's name. It uses each announcement once.

**All deaths** is selected by default. Choose **Clan deaths**, **Friend deaths**, or both to show deaths of players in those lists. **Min Total level** filters by the deceased player's total level.

**Auto play deaths** is off by default. Right-click a matching death message and choose **Play Kill Cam**, or click **Play** in the **Death replays** sidebar. Use the star beside each replay to save or remove it. Enable **Auto play deaths** in the plugin settings to open new matching replays automatically. **Pause automatic replays** temporarily holds up to 64 matching clips for up to three hours while autoplay is enabled. Turning off autoplay clears that queue. Unstarred replays remain in the session history for up to one hour. The renderer budgets 32 MiB for scene assets. If playback runs out of memory before the first frame, the plugin waits five seconds and makes up to two more attempts before moving on. Death capture continues at a reduced sampling rate during that pause. If the player model cannot load, you can retry from the sidebar.

## Development

Build and run the automated tests with JDK 17.

```shell
./gradlew build
./gradlew run
```

Run `./gradlew --continuous publishDevBundle` in a second terminal to rebuild and reload the plugin after source changes. The development launcher watches the last successful build. To share builds between development clients, start them with the same `-PhcwDevBundle` path. `-PhcwDevHome` selects an existing development profile directory when launching a client.

The plugin targets Java 11 and uses the Plugin Hub standard build. The renderer compiles the map and definition readers it uses from [RuneLite cache source](src/main/java/se/sandr/killcam/cache). The tests cover death confirmation, respawn, ordinary-world and safe deaths, the replay codec, layered terrain, crowd playback, and one-hour expiry. The tests also cover short recordings, compatibility, privacy, upload retries and the first rendered frame.

For dev-client login, follow [Using Jagex Accounts](https://github.com/runelite/runelite/wiki/Using-Jagex-Accounts).

## Credits

- Thanks to the [Hardcore Death Cannon](https://github.com/Bitter-Coast/hardcore-death-cannon) team for inspiring the connection to Hardcore Worlds death broadcasts.
- [Tick Replay Logger](https://github.com/rstubbs94/tick-replay-logger) inspired logging game events tick by tick for compact replays.
- [Encounter Replay](https://github.com/mrgnomnom/encounter-replay) inspired reconstructing the scene in 3D from the local game cache.
- [Creators Kit](https://github.com/ScreteMonge/creators-kit) provided the colour palettes used to recreate the player's appearance.
- [RuneLite](https://github.com/runelite/runelite/tree/master/cache) provided the cache readers used to load terrain and game definitions.
- [Bank Memory](https://github.com/Lazyfaith/runelite-bank-memory-plugin) inspired remembering bank contents to estimate bank value in the early prototype.
