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
  String RELAY_WARNING =
      "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers";

  @ConfigItem(
      keyName = SHARING_KEY,
      name = "Death Replay Sharing",
      description = "Share your confirmed HCW death replay, name, gear, location and estimated bank value. "
          + "PvP replays can also show gear, movement, animations and projectiles for up to ten combatants.",
      warning = RELAY_WARNING,
      position = 2)
  default boolean shareDeathReplays() {
    return false;
  }

  @ConfigItem(
      keyName = VIEWER_ONLY_KEY,
      name = "Viewer only",
      description = "Watch other players’ replays from the relay without capturing or sharing your own gameplay.",
      warning = RELAY_WARNING,
      position = 3)
  default boolean viewerOnly() {
    return false;
  }

  @Range(min = 0, max = 100)
  @ConfigItem(
      keyName = REPLAY_AREA_KEY,
      name = "Replay size (% of game area)",
      position = 4,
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
      position = 0)
  default ReplaySound replaySound() {
    return ReplaySound.ICE_BARRAGE;
  }

  @Range(min = 0, max = 100)
  @ConfigItem(
      keyName = SOUND_VOLUME_KEY,
      name = "Sound volume",
      description = "Volume for game sounds and custom replay audio. Set 0 to mute.",
      position = 1)
  default int soundVolume() {
    return 20;
  }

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
