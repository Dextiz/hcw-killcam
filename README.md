# HCW Kill Cam

HCW Kill Cam is a standalone RuneLite plugin that reconstructs your own Hardcore Worlds death from recorded gameplay events. It plays seven seconds before and seven seconds after the death, including a change to the respawn scene when those events are available.

**Install** · [HCW Kill Cam on the RuneLite Plugin Hub](https://runelite.net/plugin-hub/show/hcw-killcam).

## Obor demo

![The Obor death replay in RuneLite with its timeline and playback controls visible.](docs/media/latest-replay.webp)

https://github.com/user-attachments/assets/cbd9e27e-0387-4878-8d7f-b6c16e8cd544

[Download the 26-second MP4](docs/media/obor-demo.mp4). This recording shows the development build, including the experimental boss and bank stats.

To try the interactive demo after installation, log in on any world and type `::killcamdemo` in RuneLite chat. `::deathreplay` also opens the demo if you have no recent replay. The built-in 639-byte clip contains fourteen seconds of genuine event data from the same fight. It uses a generic player label and contains no bank value.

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

HCW Kill Cam samples game state in a rolling in-memory buffer. A confirmed Hardcore Worlds death anchors a 14-second replay with seven seconds on either side. The replay stores positions, equipment, animation states, projectiles and other gameplay events as compact binary data compressed with raw DEFLATE.

The plugin redraws the scene inside RuneLite using terrain, models, sprites and animation sequences from the local game cache. The event data supplies what happened and when. The cache supplies what it looks like. The replay timeline controls playback and the viewer can move the camera.

### Sharing and privacy

In sharing-enabled builds, **Accept sharing** allows uploads after a confirmed loss of Hardcore status or a PK announced by the game on a Hardcore World. Uploads go through our HTTPS relay. Updated clients and relays support up to 20 KiB (20,480 bytes) of compressed replay data. Compatibility with older releases uses an 8 KiB limit. In local relay tests, a synthetic death replay used 911 bytes, a synthetic PK replay used 956 bytes and a dense ten-fighter replay used 15,836 bytes. These sizes exclude HTTP overhead.

The server sees the connecting IP and receives a randomly generated session ID. **Viewer only** requests shared replays. A shared upload can include character names, gear and location. The author's own death replay can include their estimated bank value. Live autoplay uses a matching in-game death announcement on the viewer's client.

### Recent deaths

The live relay keeps shared uploads for up to 24 hours. This includes new uploads from older versions with **Death Replay Sharing** enabled. **Recent deaths** loads up to 40 entries of metadata per page and sorts them on the server. The plugin downloads the replay payload when you press **Play** or the star. The star saves a copy on your device.

## Recording and privacy

The recorder runs when the plugin is enabled and you play on a Hardcore World. A local `ActorDeath` marks the event and the game's Hardcore Death Choice interface confirms that the death counts. A safe death or a death on an ordinary world produces no replay.

The clip records the local player's appearance, movement, camera and health. It can include up to 10 nearby NPCs and 10 other players, with their movements, attack animations and projectiles. RuneLite cache assets provide the scene, equipment, models, hitsplats and overhead icons. The camera and playback controls affect the replay window only.

In the current Plugin Hub release, recent replays stay in client memory for up to one hour and clear on logout or plugin shutdown. With **Death Replay Sharing** off, your gameplay stays on your device. The plugin reads total level and highest skill from the local client.

## Development

Build and run the automated tests with JDK 17.

```shell
./gradlew build
./gradlew run
```

Run `./gradlew --continuous publishDevBundle` in a second terminal to rebuild and reload the plugin after source changes. The development launcher watches the last successful build. To share builds between development clients, start them with the same `-PhcwDevBundle` path. `-PhcwDevHome` selects an existing development profile directory when launching a client.

The plugin targets Java 11 and uses the Plugin Hub standard build. The renderer compiles the map and definition readers it uses from [RuneLite cache source](src/main/java/se/sandr/killcam/cache). The tests cover death confirmation, respawn, ordinary-world and safe deaths, the replay codec, layered terrain, crowd playback, and one-hour expiry. The synthetic 14-second clip used in the retention test is 909 bytes in memory.

For dev-client login, follow [Using Jagex Accounts](https://github.com/runelite/runelite/wiki/Using-Jagex-Accounts).

## Credits

- Thanks to the [Hardcore Death Cannon](https://github.com/Bitter-Coast/hardcore-death-cannon) team for inspiring the connection to Hardcore Worlds death broadcasts.
- [Tick Replay Logger](https://github.com/rstubbs94/tick-replay-logger) inspired logging game events tick by tick for compact replays.
- [Encounter Replay](https://github.com/mrgnomnom/encounter-replay) inspired reconstructing the scene in 3D from the local game cache.
- [Creators Kit](https://github.com/ScreteMonge/creators-kit) provided the colour palettes used to recreate the player's appearance.
- [RuneLite](https://github.com/runelite/runelite/tree/master/cache) provided the cache readers used to load terrain and game definitions.
- [Bank Memory](https://github.com/Lazyfaith/runelite-bank-memory-plugin) inspired remembering bank contents to estimate bank value in the early prototype.
