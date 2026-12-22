# HC Kill Cam

Formerly **HCW Kill Cam**. Version 1.2 adds optional Hardcore Ironman and Hardcore Group Ironman replays. Your settings and saved replays stay in place.

Replay the last **10 seconds before** a hardcore death and **4 seconds after**. See the fight from the player’s perspective, move the camera and inspect the scene. The plugin records game events and reconstructs the fight in RuneLite using your local game cache. It never records your screen or microphone.

[Install HC Kill Cam from the RuneLite Plugin Hub](https://runelite.net/plugin-hub/show/hcw-killcam) · [How it works](#how-it-works) · [Sharing and privacy](#sharing-and-privacy)

## Try a replay

Open **Death replays → Local Deaths** and press **Play** beside a demo. Or type `::killcamdemo` in game to cycle through Corrupted Gauntlet, Doom and Obor. Pick a specific one with `::killcamdemo cg`, `::killcamdemo doom` or `::killcamdemo obor`. The three bundled demos play locally. **Hide demos** collapses the list.

## What's new in 1.2.1

- **PvP replays** now show the opponent’s health bar automatically whenever it was visible in the fight. Older recordings lack this data.
- **Recording** keeps the lead-up to a death or PK across a map reload when the same character returns to the same world and area within three seconds of the last recorded frame.
- **Hardcore Worlds** keeps the original fight when a second death notice arrives late. If the character has already respawned after a short map load, the replay can still start in the fight and show the respawn separately.
- **Recent Deaths** keeps the list visible while checking for new replays. If the connection drops, the open tab retries automatically. Downloaded copies remain playable.
- **Replay controls** let you press **−** beside the player's name to hide the profile, Inventory, Equipment and Stats. Press **+** to bring them back.
- **HCW chat announcements** use a darker orange for better contrast on light chat backgrounds.

## What's new in 1.2.0

- **Death and PK replays** use the new 10 + 4 second timeline. A PK can show damage on the opponent, including the final hit. Existing recordings keep their original timing.
- **Recent Deaths** opens first. Browse up to seven days of shared replays. Switch to **Local Deaths** for your recordings, downloads, favorites and demos.
- Enable **Types of deaths → Normal Worlds** to choose **Hardcore Ironman** or **Hardcore Group Ironman**. Turning Normal Worlds off hides both options and remembers your choices. Ordinary deaths are excluded.
- **New Kill Cam** adds a clickable chat line. Choose a camera icon, automatic playback, sound only or no extra alert.
- **Replay details** include recorded skill levels, inventory, equipment, ground items, NPCs and players. New recordings can include larger fights and more projectile paths.
- **Sharing requires your choice.** If you previously enabled automatic uploads, review the new notice before they resume. Open **What's shared?** to see the details without accepting.

**Upgrading from 1.1.3?** Open **Local Deaths** to find your favorites, even before you choose a sharing mode. They stay in the same RuneLite data folder until you unstar them. Unstarred downloads from 1.1.3 keep their original 24-hour limit. If you use another computer or a separate RuneLite data folder, your favorites stay in the original folder.

## Obor demo

![The Obor death replay in RuneLite with its timeline and playback controls visible.](docs/media/latest-replay.webp)

https://github.com/user-attachments/assets/cbd9e27e-0387-4878-8d7f-b6c16e8cd544

[Download the 26-second MP4](docs/media/obor-demo.mp4). This recording shows the development build, including the experimental boss and bank stats.

## Doom and Dragons replays

![Doom replay in RuneLite showing a projectile mid-flight.](docs/media/doom-replay.png)

![Dragons replay in RuneLite showing two dragons and hitsplats in a purple cave.](docs/media/dragons-replay.png)

## Watching replays

Click **New Kill Cam → Click to play**, choose **Play Kill Cam** on a matching game broadcast or type `::deathreplay` to replay the latest available death. The chat action works while the replay is available in your session. If no recent replay is available, the command can fall back to Demo CG.

| Control | Action |
| --- | --- |
| Hover and use the play button or timeline | Pause, resume or seek |
| Drag, Shift-drag or scroll | Rotate, pan or zoom |
| Double-click the middle mouse button | Reset the replay camera |
| Alt-drag the window or camera icon | Move it. Hold Alt to reveal the icon even with no unread replays |
| Alt-right-click | Reset the position |
| Drag the bottom-right corner | Resize the window |
| Click the backpack, helmet or stats icon | Show recorded items, gear or skills where available |
| Right-click a player or NPC | Inspect its name and combat level where recorded. Playback continues |

**Recent Deaths** lists up to 40 entries per page. Sort by **Newest**, **Highest total** or **Highest bank value**. Browsing asks for a small list of metadata. **Play** and the star fetch a replay if there is no usable local copy. Incoming live replays arrive separately. Cached replays can play again after a restart, including when the relay is unavailable.

## Settings

- **New deaths** defaults to **Camera icon** for new users. Click the icon to play the oldest unread replay or right-click to dismiss its alert. **Automatic popup** is opt-in. **Sound only** and **Nothing** keep the chat link for eligible replays.
- **Types of deaths** starts with **Hardcore Worlds**. Expand **Normal Worlds** to opt into either ironman mode. **Show** filters by all deaths, friends, clan or either group. The client checks friends and clan membership locally.
- **Recording & sharing** lets you stop sharing at any time. Choose **Viewer only** to keep watching or turn both settings off to disconnect. Switching off automatic sharing cancels pending uploads and retries. Switching it back on requires fresh approval. Replays already received by the server or saved by other users cannot be recalled from this menu.
- **Extra** sets the minimum total level, sound and volume. Ice Barrage starts at 20%. You can select a local WAV, AIFF or AU file. **HCW on regular worlds** is off by default.

### HCW on regular worlds

Turn on **Extra → HCW on regular worlds** to see public Hardcore Worlds death announcements while playing on a regular world. **Viewer only** is enough. The option is off by default. On a Hardcore World the game already shows the announcement, so the plugin stops requesting copies when you switch there.

An announcement stays on its own unless a matching replay arrives. A match within 90 seconds adds **Click to play** to the same line, whichever arrives first. You can still open received replays from chat with announcements off. A manual link alone does not trigger an automatic popup.

When you **Accept sharing** and play on a Hardcore World, the relay can select your client to forward the game's public death announcements. These can include other players' names, total levels, killers, damage, regions and the time of the announcement. The plugin accepts only recognized public game messages. It does not forward private, clan, friends or player chat. **Viewer only** never forwards announcements.

The relay selects up to eight sharing sessions at a time. Two distinct sessions must report the same announcement within 15 seconds before the relay forwards it. A session does not prove a player's identity. Announcements can be missed if too few players are reporting. Repeated reports are combined and standalone announcements do not create replay archive entries.

## How it works

The plugin keeps a rolling buffer of game state. A confirmed loss or an eligible HCW PK marks the event. When possible, the victim's death time anchors the PK even if the announcement arrives later. A recording after login or a scene change can have a shorter lead-in. Playback uses a standard starting camera and local terrain, models, sprites and animations. The viewer controls the replay camera independently.

The recorder supports up to 50 nearby players and 50 NPCs. It records movement, attacks, changing models, hitsplats, projectiles, scene changes and visible drops. Skills and item snapshots come from the recording. Available boss statistics are captured at the event. Older replays, missing assets and size limits can reduce detail.

If a projectile is missing, playback can reconstruct an elemental spell or trident shot from a recorded cast and a matching impact on a single target. For Twinflame staff casts, two matching hits on that target can restore the missing Bolt, Blast or Wave echo. A matching trident impact can also reveal the end of a flight that was underway when recording began. These visual estimates leave the saved replay and damage unchanged.

New clients and a compatible relay support up to **80,000 bytes** per compressed replay. The standard compatibility limit is **20,480 bytes**. The plugin tries stronger compression and can reduce detail to fit. A smaller upload can be attempted after a size rejection. If the replay still cannot fit, it stays local when possible. A synthetic 50-player, 50-NPC test with 700 projectiles used 70,014 bytes before HTTP overhead. Actual size depends on the fight.

The relay returns a compatible timeline to older clients when possible. On HCW, automatic playback checks the game's own death broadcast. On a regular world, an HCW replay needs a matching forwarded announcement for automatic playback. The client matches the victim and, for the PK perspective, the killer. This checks the playback match. It cannot independently verify a reported death.

## Sharing and privacy

Select **Accept sharing** to upload eligible recordings automatically and help forward public HCW death announcements. An earlier replay-only agreement does not enable this. The plugin asks again on startup if neither online mode is active. Closing the prompt leaves the plugin offline. You can still play local demos and saved replays.

To watch without automatic uploads, choose **Viewer only** in **Recent Deaths** or **Settings → Recording & sharing**. Your viewing filters do not limit who can see a replay you choose to share.

| Event | Automatic upload requires |
| --- | --- |
| Hardcore Worlds death | Evidence of your own death and confirmation of HCW status loss |
| HCW player kill | A game announcement naming you as the killer and evidence of the matching opponent |
| Hardcore Ironman death | Your own death and a transition out of hardcore status |
| Hardcore Group Ironman death | Your own death, a personal loss message and a group life or status change |

Ordinary deaths and unconfirmed losses are ineligible for automatic sharing. A change to a group counter alone is insufficient.

### What can be included?

- Character names, combat levels, location, game mode, skills, total level, appearance, combat events and visible ground items with quantities. Shared player tracks are filtered to combat participants. A PK can include both character names and the names of other recorded combat participants.
- The recording player's inventory and equipment, including stack sizes, at the event. When automatically sharing, the plugin can request boss KC and rank from the relay using the recording player's name.
- An estimated bank total for the recording player's own death if available. The replay contains no bank item list. A missing estimate appears as `null`. PKs and one-time shares in Viewer only exclude the bank estimate.
- Our relay sees your connection IP address and a random session ID in either online mode. Replay recipients do not receive your IP address. An uploaded character name can be linked to the uploading connection.

### Viewer only

**Viewer only never uploads replays automatically or forwards announcements.** Your confirmed deaths and your announced HCW PKs are saved on this device. Choose **Share** and confirm to send one recording without your bank estimate. The next recording stays private. You must be logged in as the character that recorded it.

### Storage and delivery

- Shared recordings and included player names can appear in **Recent Deaths** for up to seven days after publication. Older uploads can expire earlier. Viewing a replay again does not restart its expiry period.
- Downloads are temporary. Starred copies and your saved deaths remain on the device until unstarred. Removing a star from a replay at least seven days old deletes the local copy immediately. The plugin asks before removing it. Other viewers can keep starred copies after the shared replay expires.
- **Shared** means the relay acknowledged the upload. It does not count how many people watched. Temporary failures can trigger retries five seconds apart. If a saved upload fails, use **Try again** and confirm. Logging out or changing modes cancels pending uploads.

## Development

Build and run the automated tests with JDK 17.

```shell
./gradlew build
./gradlew run
```

The public JAR uses only `src/main`. The offline JAR adds `src/dev` for `::killcamtest`, local capture tools and the upload preview. It includes a synthetic battle alongside the three public demos and omits the live relay marker. **Enable local test** only saves replays on this device. If a development profile is shared with a live client, accepting local testing clears previous live approval.

Run `./gradlew verifyReleaseJar verifyDevJar` to check the packaged classes, Java 11 target, notices, markers, palette and demos without launching a client. The release check also runs during `build`. Use `node src/test/review-size.cjs` with `js-tiktoken` available, or pass a local directory containing `tikTokenizerWorker.js` and both encoding tables. This optional estimate covers production Java without comments. The Plugin Hub bot determines eligibility.

Run `./gradlew --continuous publishDevBundle` in a second terminal to rebuild and reload the plugin after source changes. The development launcher watches the last successful build. To share builds between development clients, start them with the same `-PhcwDevBundle` path. `-PhcwDevHome` selects an existing development profile directory when launching a client.

The plugin targets Java 11 and uses the Plugin Hub standard build. The renderer compiles the map and definition readers it uses from [RuneLite cache source](src/main/java/se/sandr/killcam/cache). The tests cover death confirmation, respawn, ordinary-world and safe deaths, the replay codec, layered terrain, crowd playback, and session and seven-day expiry. The tests also cover short recordings, compatibility, privacy, upload retries and the first rendered frame.

For dev-client login, follow [Using Jagex Accounts](https://github.com/runelite/runelite/wiki/Using-Jagex-Accounts).

## Credits

- Thanks to the [Hardcore Death Cannon](https://github.com/Bitter-Coast/hardcore-death-cannon) team for inspiring the connection to Hardcore Worlds death broadcasts.
- [Tick Replay Logger](https://github.com/rstubbs94/tick-replay-logger) inspired logging game events tick by tick for compact replays.
- [Encounter Replay](https://github.com/mrgnomnom/encounter-replay) inspired reconstructing the scene in 3D from the local game cache.
- [Creators Kit](https://github.com/ScreteMonge/creators-kit) provided the colour palettes used to recreate the player's appearance.
- [RuneLite](https://github.com/runelite/runelite/tree/master/cache) provided the cache readers used to load terrain and game definitions.
- [Bank Memory](https://github.com/Lazyfaith/runelite-bank-memory-plugin) inspired remembering bank contents to estimate bank value in the early prototype.
