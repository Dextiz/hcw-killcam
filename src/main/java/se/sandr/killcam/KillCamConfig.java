package se.sandr.killcam;

import net.runelite.api.gameval.SoundEffectID;
import net.runelite.client.config.*;

@ConfigGroup("hcwkillcam")
public interface KillCamConfig extends Config {
  String REPLAY_AREA_KEY = "replayArea";
  String REPLAY_SOUND_KEY = "replaySound";
  String SOUND_VOLUME_KEY = "soundVolume";
  String SHARING_KEY = "automaticDeathSharingAccepted";
  String VIEWER_ONLY_KEY = "viewerOnly";
  String MINIMUM_TOTAL_LEVEL_KEY = "minimumTotalLevel";
  String ALL_DEATHS_KEY = "allDeaths";
  String FRIENDS_DEATHS_KEY = "friendsDeaths";
  String CLAN_DEATHS_KEY = "clanDeaths";
  String PAUSE_REPLAYS_KEY = "pauseAutomaticReplays";
  String AUTO_PLAY_DEATHS_KEY = "autoPlayDeathsOptIn";
  String HIDE_HELP_KEY = "hideHelp";
  String RELAY_WARNING =
      "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers";

  @ConfigItem(
      keyName = SHARING_KEY,
      name = "Death Replay Sharing",
      description = "Keep your HCW deaths locally and share them and your announced PKs automatically. "
          + "Replays include names from the announcement, gear, location and gameplay. Your death can include a bank estimate.",
      warning = RELAY_WARNING,
      position = 3)
  default boolean shareDeathReplays() {
    return false;
  }

  @ConfigItem(
      keyName = VIEWER_ONLY_KEY,
      name = "Viewer only",
      description = "Watch shared replays. Your HCW deaths and announced PKs stay on this device until you remove them. "
          + "Sharing requires confirmation.",
      warning = RELAY_WARNING,
      position = 4)
  default boolean viewerOnly() {
    return false;
  }

  @Range(min = 0, max = 100)
  @ConfigItem(
      keyName = REPLAY_AREA_KEY,
      name = "Replay size (% of game area)",
      position = 10,
      description =
          "0 uses automatic sizing, capped at 20% of the visible game canvas. Set 1–100 to choose"
              + " your own size.")
  default int replayArea() {
    return 0;
  }

  @ConfigItem(
      keyName = REPLAY_SOUND_KEY,
      name = "Replay sound",
      description = "Choose a game sound or a local WAV, AIFF or AU file to play when your death replay is ready.",
      position = 1)
  default ReplaySound replaySound() {
    return ReplaySound.ICE_BARRAGE;
  }

  @Range(min = 0, max = 100)
  @ConfigItem(
      keyName = SOUND_VOLUME_KEY,
      name = "Sound volume",
      description = "Volume for game sounds and custom replay audio. Set 0 to mute.",
      position = 2)
  default int soundVolume() {
    return 20;
  }

  @Range(min = 0, max = 3000)
  @ConfigItem(keyName = MINIMUM_TOTAL_LEVEL_KEY, name = "Min Total level",
      description = "Minimum total level of the player who died. 0 shows every level.", position = 0)
  default int minimumTotalLevel() { return 0; }

  @ConfigItem(keyName = ALL_DEATHS_KEY, name = "All deaths",
      description = "Show deaths regardless of friends or clan membership.", position = 5)
  default boolean allDeaths() { return true; }

  @ConfigItem(keyName = CLAN_DEATHS_KEY, name = "Clan deaths",
      description = "Show deaths of members of your clan.", position = 6)
  default boolean clanDeaths() { return false; }

  @ConfigItem(keyName = FRIENDS_DEATHS_KEY, name = "Friend deaths",
      description = "Show deaths of players on your friends list.", position = 7)
  default boolean friendsDeaths() { return false; }

  @ConfigItem(keyName = PAUSE_REPLAYS_KEY, name = "Pause automatic replays",
      description = "Queue new killcams for up to three hours while automatic playback is paused.", position = 9)
  default boolean pauseAutomaticReplays() { return false; }

  @ConfigItem(keyName = AUTO_PLAY_DEATHS_KEY, name = "Auto play deaths",
      description = "Enable automatic playback of matching killcams. Replays can also be opened from chat or the sidebar.",
      position = 8)
  default boolean autoPlayDeaths() { return false; }

  @ConfigItem(keyName = HIDE_HELP_KEY, name = "Hide help",
      description = "Hide the replay controls guide.", position = 11)
  default boolean hideHelp() { return false; }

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
