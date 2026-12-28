package se.sandr.killcam;

import lombok.RequiredArgsConstructor;
import net.runelite.api.gameval.SoundEffectID;
import net.runelite.client.config.*;

@ConfigGroup(KillCamRuntime.CONFIG_GROUP)
public interface KillCamConfig extends Config {
  String DISPLAY_KEY = "deathDisplay";
  String REPLAY_STYLE_KEY = "replayStyle";
  String NORMAL_WORLDS_KEY = "normalWorlds";
  String AUDIENCE_KEY = "deathAudience";
  String ANNOUNCEMENTS_KEY = "hcwAnnouncements";

  @ConfigItem(keyName = DISPLAY_KEY, name = "New deaths", position = 0,
      description = "Camera icon and Sound only alert you when a replay arrives. Automatic popup plays the sound when playback starts. "
          + "Hold Alt to move the camera icon. Nothing turns off popup, icon and sound. New replays always have a chat link.")
  default Display display() { return Display.CAMERA; }

  @RequiredArgsConstructor
  enum Display {
    POPUP("Automatic popup"), CAMERA("Camera icon"), SOUND("Sound only"), NONE("Nothing");

    private final String label;
    @Override public String toString() { return label; }

    static Display migrate(boolean auto, boolean paused, boolean camera) {
      return auto && !paused ? POPUP : camera ? CAMERA : NONE;
    }
  }

  @ConfigItem(keyName = REPLAY_STYLE_KEY, name = "Replay style", position = 1,
      description = "Both lets you switch between the recorded view and the free 3D camera. "
          + "With two shared recordings, Both and Real View only offer PK Cam, Death Cam and Split Screen. "
          + "Replays without a recorded camera always open in 3D.")
  default ReplayStyle replayStyle() { return ReplayStyle.BOTH; }

  @RequiredArgsConstructor
  enum ReplayStyle {
    BOTH("Both"), REAL_VIEW_ONLY("Real View only"), REPLAY_3D_ONLY("3D Replay only");

    private final String label;
    @Override public String toString() { return label; }
  }

  @ConfigSection(name = "Types of deaths", description = "Choose what you receive. These settings never enable sharing.",
      position = 2, closedByDefault = true)
  String SOURCES = "deathSources";
  @ConfigSection(name = "Recording & sharing", description = "Choose whether to share replays and public HCW announcements.",
      position = 3, closedByDefault = true)
  String SHARING = "recording";
  @ConfigSection(name = "Extra", description = "Filter by total level, customize sound and receive HCW announcements.",
      position = 4, closedByDefault = true)
  String EXTRA = "extra";

  @ConfigItem(keyName = AUDIENCE_KEY, name = "Show", section = SOURCES, position = 0,
      description = "Filter by the player who died. Friends / clan matches either group.")
  default Audience audience() { return Audience.ALL; }

  @RequiredArgsConstructor
  enum Audience {
    ALL("All deaths", false, false), FRIENDS("Friends only", true, false),
    CLAN("Clan only", false, true), BOTH("Friends/clan only", true, true);

    private final String label;
    final boolean friends, clan;
    @Override public String toString() { return label; }

    static Audience from(boolean friends, boolean clan) {
      return friends ? clan ? BOTH : FRIENDS : clan ? CLAN : ALL;
    }
  }

  @ConfigItem(keyName="watchHcw", name="Hardcore Worlds", description="Receive Hardcore World deaths and PKs.", section=SOURCES, position=1)
  default boolean watchHcw() { return true; }
  @ConfigItem(keyName=NORMAL_WORLDS_KEY, name="Normal Worlds", section=SOURCES, position=2,
      description="Choose Hardcore Ironman deaths (HCIM), Hardcore Group Ironman life losses (HCGIM) or both. "
          + "Ordinary deaths are excluded.")
  default NormalWorlds normalWorlds() { return NormalWorlds.OFF; }

  @RequiredArgsConstructor
  enum NormalWorlds {
    OFF("Off", 0), HCIM("HCIM", ReplayDetails.HCIM), HCGIM("HCGIM", ReplayDetails.HCGIM),
    BOTH("Both", ReplayDetails.HCIM | ReplayDetails.HCGIM);

    private final String label;
    final int sources;

    @Override public String toString() { return label; }

    static NormalWorlds from(boolean enabled, boolean hcim, boolean group) {
      if (!enabled) return OFF;
      if (hcim && group) return BOTH;
      return hcim ? HCIM : group ? HCGIM : OFF;
    }

    static void migrate(KillCamConfig config, java.util.function.Predicate<String> flag,
        java.util.function.BiConsumer<String, Object> save) {
      if (flag.test("normalWorldsMigrated20")) return;
      if (config.normalWorlds() == OFF) {
        NormalWorlds old = from(flag.test("watchNormal"), flag.test("watchHcim"), flag.test("watchHcgim"));
        if (old != OFF) save.accept(NORMAL_WORLDS_KEY, old);
      }
      save.accept("normalWorldsMigrated20", true);
    }
  }

  String REPLAY_AREA_KEY = "replayArea";
  String REPLAY_SOUND_KEY = "replaySound";
  String SOUND_VOLUME_KEY = "soundVolume";
  String REPLAY_GAME_SOUNDS_KEY = "replayGameSounds";
  String REPLAY_VOLUME_KEY = "replayVolume";
  String SHARING_KEY = "automaticDeathSharingAccepted";
  String VIEWER_ONLY_KEY = "viewerOnly";
  String MINIMUM_TOTAL_LEVEL_KEY = "minimumTotalLevel";

  @ConfigItem(
      keyName = SHARING_KEY,
      name = "Death Replay Sharing",
      description = "Keep your hardcore deaths locally and share them and your announced PKs automatically. "
          + "Real View includes camera, HUD, in-game cursor, clicks, actions and game sound IDs. "
          + "Replays can include names, location, skills, inventory, gear and bank estimate. On HCW this can also "
          + "relay the game's public death announcements with names, damage and location. No other chat.",
      section = SHARING, position = 0)
  default boolean shareDeathReplays() {
    return false;
  }

  @ConfigItem(
      keyName = VIEWER_ONLY_KEY,
      name = "Viewer only",
      description = "Watch both views. Your own hardcore deaths and HCW kills are saved locally in 3D without cursor or clicks. "
          + "No announcements are forwarded. Sharing one replay requires confirmation.",
      section = SHARING, position = 1)
  default boolean viewerOnly() {
    return false;
  }

  @Range(min = 0, max = 100)
  @ConfigItem(keyName = REPLAY_AREA_KEY, name = "Window area", hidden = true,
      description = "Remember the size chosen by dragging the replay corner.")
  default int replayArea() { return 0; }

  @ConfigItem(
      keyName = REPLAY_SOUND_KEY,
      name = "Replay sound",
      description = "Alert for new deaths, including your own, in Camera icon, Automatic popup and Sound only. "
          + "Choose Off to mute. Custom files can be WAV, AIFF or AU.",
      section = EXTRA, position = 1)
  default ReplaySound replaySound() {
    return ReplaySound.ICE_BARRAGE;
  }

  @Range(min = 0, max = 100)
  @ConfigItem(
      keyName = SOUND_VOLUME_KEY,
      name = "Sound volume",
      description = "Volume of the new death alert. Recorded game effects follow your in-game sound settings.",
      section = EXTRA, position = 2)
  default int soundVolume() {
    return 20;
  }

  @Range(min = 0, max = 3000)
  @ConfigItem(keyName = MINIMUM_TOTAL_LEVEL_KEY, name = "Min total level", section = EXTRA,
      description = "Minimum total level of the player who died. 0 shows every level.", position = 0)
  default int minimumTotalLevel() { return 0; }

  @ConfigItem(keyName = ANNOUNCEMENTS_KEY, name = "HCW on regular worlds", section = EXTRA, position = 3,
      description = "Show Hardcore World death announcements in chat on regular worlds, even when there is no Kill Cam. "
          + "This only receives public announcements. It does not share your chat or change recording settings.")
  default boolean hcwAnnouncements() { return false; }

  @ConfigItem(keyName = REPLAY_GAME_SOUNDS_KEY, name = "Recorded sounds", section = EXTRA, position = 4,
      description = "Play recorded effects at up to your in-game volume. Use the speaker and slider on the "
          + "replay bar to mute or adjust them. This does not change death alerts.")
  default boolean replayGameSounds() { return true; }

  @Range(min = 1, max = 100)
  @ConfigItem(keyName = REPLAY_VOLUME_KEY, name = "Replay volume", hidden = true,
      description = "Last non-zero volume on the replay bar.")
  default int replayVolume() { return 100; }

  @RequiredArgsConstructor
  enum ReplaySound {
    ICE_BARRAGE("Ice Barrage", SoundEffectID.ICE_BARRAGE_IMPACT),
    COW_MOO("Cow Moo", SoundEffectID.COW_ATMOSPHERIC),
    EVIL_CHICKEN("Evil Chicken", SoundEffectID.EVIL_CHICKEN_ATTACK),
    DEATH("Death sound", SoundEffectID.HUMAN_DEATH),
    RUBBER_CHICKEN("Rubber chicken", SoundEffectID.RUBBER_CHICKEN_CLUCK),
    TELEPORT("Teleport", SoundEffectID.TELEPORT_ALL),
    PRAYER_RECHARGE("Prayer recharge", SoundEffectID.PRAYER_RECHARGE),
    CREAKY_DOOR("Creaky door", SoundEffectID.CREAKYDOOR_OPEN),
    CUSTOM_FILE("Custom file…", -1),
    OFF("Off", -1);

    private final String label;
    final int id;

    @Override public String toString() {
      return label;
    }
  }
}
