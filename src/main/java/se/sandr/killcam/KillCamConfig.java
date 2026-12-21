package se.sandr.killcam;

import net.runelite.api.gameval.SoundEffectID;
import net.runelite.client.config.*;

@ConfigGroup("hcwkillcam")
public interface KillCamConfig extends Config {
  String DISPLAY_KEY = "deathDisplay";
  String AUDIENCE_KEY = "deathAudience";
  String ANNOUNCEMENTS_KEY = "hcwAnnouncements";

  @ConfigItem(keyName = DISPLAY_KEY, name = "New deaths", position = 0,
      description = "Camera icon and Sound only alert you when a replay arrives. Automatic popup plays the sound when playback starts. "
          + "Hold Alt to move the camera icon. Nothing turns off popup, icon and sound. New replays always have a chat link.")
  default Display display() { return Display.CAMERA; }

  enum Display {
    POPUP("Automatic popup"), CAMERA("Camera icon"), SOUND("Sound only"), NONE("Nothing");

    private final String label;
    Display(String label) { this.label = label; }
    @Override public String toString() { return label; }

    static Display migrate(boolean auto, boolean paused, boolean camera) {
      return auto && !paused ? POPUP : camera ? CAMERA : NONE;
    }
  }

  @ConfigSection(name = "Types of deaths", description = "Choose what you receive. These settings never enable sharing.",
      position = 1, closedByDefault = true)
  String SOURCES = "deathSources";
  @ConfigSection(name = "Recording & sharing", description = "Choose whether to share replays and public HCW announcements.",
      position = 2, closedByDefault = true)
  String SHARING = "recording";
  @ConfigSection(name = "Extra", description = "Filter by total level, customize sound and receive HCW announcements.",
      position = 3, closedByDefault = true)
  String EXTRA = "extra";

  @ConfigItem(keyName = AUDIENCE_KEY, name = "Show", section = SOURCES, position = 0,
      description = "Filter by the player who died. Friends / clan matches either group.")
  default Audience audience() { return Audience.ALL; }

  enum Audience {
    ALL("All deaths", false, false), FRIENDS("Friends only", true, false),
    CLAN("Clan only", false, true), BOTH("Friends/clan only", true, true);

    final boolean friends, clan;
    private final String label;
    Audience(String label, boolean friends, boolean clan) {
      this.label = label;
      this.friends = friends;
      this.clan = clan;
    }
    @Override public String toString() { return label; }

    static Audience from(boolean friends, boolean clan) {
      return friends ? clan ? BOTH : FRIENDS : clan ? CLAN : ALL;
    }
  }

  @ConfigItem(keyName="watchHcw", name="Hardcore Worlds", description="Receive Hardcore World deaths and PKs.", section=SOURCES, position=1)
  default boolean watchHcw() { return true; }
  @ConfigItem(keyName="watchNormal", name="Normal Worlds", section=SOURCES, position=2,
      description="Expand to choose Hardcore Ironman or Hardcore Group Ironman. Ordinary deaths are excluded.")
  default boolean watchNormal() { return false; }
  @ConfigItem(keyName="watchHcim", name="Hardcore Ironman", description="Show lost hardcore status on Normal Worlds.", section=SOURCES, position=3)
  default boolean watchHcim() { return false; }
  @ConfigItem(keyName="watchHcgim", name="Hardcore Group Ironman", description="Show confirmed group lives lost on Normal Worlds.", section=SOURCES, position=4)
  default boolean watchHcgim() { return false; }

  String REPLAY_AREA_KEY = "replayArea";
  String REPLAY_SOUND_KEY = "replaySound";
  String SOUND_VOLUME_KEY = "soundVolume";
  String SHARING_KEY = "automaticDeathSharingAccepted";
  String VIEWER_ONLY_KEY = "viewerOnly";
  String MINIMUM_TOTAL_LEVEL_KEY = "minimumTotalLevel";
  String RELAY_WARNING =
      "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers";

  @ConfigItem(
      keyName = SHARING_KEY,
      name = "Death Replay Sharing",
      description = "Keep your hardcore deaths locally and share them and your announced PKs automatically. "
          + "Replays can include names, location, skills, inventory, gear and bank estimate. On HCW this can also "
          + "relay the game's public death announcements with names, damage and location. No other chat.",
      warning = RELAY_WARNING,
      section = SHARING, position = 0)
  default boolean shareDeathReplays() {
    return false;
  }

  @ConfigItem(
      keyName = VIEWER_ONLY_KEY,
      name = "Viewer only",
      description = "Watch shared replays. Your HCW deaths and announced PKs stay on this device until you remove them. "
          + "No announcements are forwarded. Sharing one replay requires confirmation.",
      warning = RELAY_WARNING,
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
      description = "Volume for game sounds and custom replay audio. Set 0 to mute.",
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

    final int id;
    private final String label;

    ReplaySound(String label, int id) {
      this.label = label;
      this.id = id;
    }

    @Override public String toString() {
      return label;
    }
  }
}
