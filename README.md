# HCW Kill Cam

HCW Kill Cam is a standalone RuneLite plugin that reconstructs your own Hardcore Worlds death from recorded gameplay events. It plays seven seconds before and seven seconds after the death, including a change to the respawn scene when those events are available.

**Install** · [HCW Kill Cam on the RuneLite Plugin Hub](https://runelite.net/plugin-hub/show/hcw-killcam).

## Obor demo

![The Obor death replay in RuneLite with its timeline and playback controls visible.](docs/media/latest-replay.webp)

https://github.com/user-attachments/assets/cbd9e27e-0387-4878-8d7f-b6c16e8cd544

[Download the 26-second MP4](docs/media/obor-demo.mp4). This recording shows the development build, including the experimental boss and bank stats.

To try the interactive demos after installation, log in on any world and type `::killcamdemo` in RuneLite chat. Repeat the command to cycle through Dextiz's recorded deaths at Obor, Doom, and the dragons. Add `obor`, `doom`, or `dragon` to play a specific clip. `::deathreplay` opens the Obor demo if you have no recent replay. The clips use generic names and stay local.

## Doom and Dragons replays

![Doom replay in RuneLite showing a projectile mid-flight.](docs/media/doom-replay.png)

![Dragons replay in RuneLite showing two dragons and hitsplats in a purple cave.](docs/media/dragons-replay.png)

## Playback

- Hover over the replay to pause, resume or drag the timeline. Close it with the top-right button.
- Drag inside the replay to rotate its camera, Shift-drag to pan and scroll to zoom. Double-click the middle mouse button to reset the replay camera.
- Hold Alt and drag to move the replay window. Drag the lower-right corner to resize it. Setting **Replay size** to zero restores automatic sizing.
- Right-click a matching game death broadcast and choose **Play Kill Cam**. Type `::deathreplay` to open your latest replay from the current RuneLite session.
- Choose a game sound or a local WAV, AIFF or AU file up to 2 MB in the settings. The default is Ice Barrage at 20%.

## Recording and privacy

The recorder runs when the plugin is enabled and you play on a Hardcore World. A local `ActorDeath` marks the event and the game's Hardcore Death Choice interface confirms that the death counts. A safe death or a death on an ordinary world produces no replay.

The clip records the local player's appearance, movement, camera and health. It can include up to 10 nearby NPCs and 10 other players, with their movements, attack animations and projectiles. RuneLite cache assets provide the scene, equipment, models, hitsplats and overhead icons. The camera and playback controls affect the replay window only.

Replay history stays in memory for up to one hour. History and queued replays clear on logout or plugin shutdown. The star in the **Death replays** sidebar saves the selected clip on this device until you unstar it. Saved clips can contain the same details shown in the replay, including the estimated bank value.

## Death replay sharing

On first start, choose **Accept sharing** or **Viewer only** in the **Death Replay Sharing** dialog. Closing the dialog leaves both options off. You can turn either option on later in the plugin settings.

**Death Replay Sharing** and **Viewer only** are opt-in modes and are mutually exclusive. Sharing uploads a compact clip when the game confirms the loss of Hardcore status or announces your PvP kill on a Hardcore World. A clip covers seven seconds before and seven seconds after the event. It includes the sender's character name, equipment, location and gameplay events. A clip from the killer's perspective also includes the victim's name. Only a clip of the sender's own death includes their estimated bank value. Shared PvP clips can show gear, movement, animations and projectiles from up to ten other players involved in the fight. The opponent's track is prioritized within the replay size limit. Other combatant names and bystander tracks stay local. The demo and development test replays never upload, and development builds do not connect to the live relay.

The client's estimate comes from the last bank it saw in that session. In sharing mode, the client can download a common price list from the VPS without sending item IDs or quantities. The replay contains only the estimated total and a flag for missing prices. Everyone who receives it sees the same amount beside the coins icon. If the player hasn't opened their bank or the client can't estimate a value, the card displays `null`.

When playing a shared Hardcore Worlds death, clients look up the replay subject's public HCW Hiscores on the VPS. The response supplies total level, highest skill and best-ranked boss with kill count and rank. The lookup sends the replay subject's name. It excludes the viewer's own character in **Viewer only** and is disabled for local playback, demos and ordinary-world tests.

**Viewer only** lets RuneLite open incoming clips without recording your gameplay or sending your character name. Both online modes connect to our VPS over HTTPS, so it can see the connection's IP address. Viewers connect through the VPS and do not receive each other's addresses. The relay holds a replay in memory for 30 seconds for connected clients to retrieve.

When enabled, automatic playback waits for the viewer's RuneLite client to receive a matching game broadcast. It matches the deceased player's name and, for a killer's perspective, the killer's name. It uses each announcement once.

**All deaths** is selected by default. Choose **Clan deaths**, **Friend deaths**, or both to show deaths of players in those lists. **Min Total level** filters by the deceased player's total level.

**Auto play deaths** is off by default. Click the death message in chat or click **Play** beside a replay in the **Death replays** sidebar. Use the star beside each replay to save or remove it. Enable **Auto play deaths** in the plugin settings to open new matching replays automatically. **Pause automatic replays** temporarily holds up to 64 matching clips for up to three hours while autoplay is enabled. Turning off autoplay clears that queue. Recent replays remain available in the sidebar for one hour.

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
