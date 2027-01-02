package se.sandr.killcam;

import lombok.*;
import static net.runelite.api.gameval.SoundEffectID.*;
import net.runelite.client.config.*;

@ConfigGroup(KillCamRuntime.CONFIG_GROUP)
public interface KillCamConfig extends Config{
String DISPLAY_KEY="deathDisplay",STYLE_KEY="replayStyle",WORLDS_KEY="normalWorlds";
String AUDIENCE_KEY="deathAudience",ANNOUNCEMENTS_KEY="regularWorldNotices";

@ConfigItem(keyName=DISPLAY_KEY,name="New deaths",position=0,
   description="Automatic popup sounds on playback. Other alerts sound on arrival. "
       +"Drag the camera icon to move it. Alt + right-click resets it. Select Nothing for no alerts.")
default Display display(){ return Display.SOUND;}

@RequiredArgsConstructor
enum Display{
 POPUP("Automatic popup"),CAMERA("Camera icon"),SOUND("Sound only"),NONE("Nothing");

 private final String label;
 @Override public String toString(){ return label;}
}

@ConfigItem(keyName=STYLE_KEY,name="Replay style",position=1,
   description="Choose the starting view. Without camera data, replays open in 3D.")
default ReplayStyle replayStyle(){ return ReplayStyle.REAL_FIRST;}

@ConfigItem(keyName="replayAnnouncements",name="Replay links",section=CHAT,position=0,
   description="Show replay links in chat.")
default boolean replayAnnouncements(){ return true;}

String RIGHT_CLICK_CHAT="rightClickChatReplays";
@ConfigItem(keyName=RIGHT_CLICK_CHAT,name="Require right-click",section=CHAT,position=1,
   description="Open chat links via right-click → Play Kill Cam.")
default boolean rightClickChat(){ return true;}

@RequiredArgsConstructor
enum ReplayStyle{
 REAL_FIRST("Real Play First"),REPLAY_3D_FIRST("3D Replay First");

 private final String label;
 @Override public String toString(){ return label;}
}

@ConfigSection(name="Death filters",description="Filter incoming replays.",
   position=4,closedByDefault=true)
String SOURCES="deathSources";
@ConfigSection(name="Chat",description="Replay links and public HCW notices.",position=3,closedByDefault=true)
String CHAT="chat";
@ConfigSection(name="Recording & sharing",description="Control public sharing.",
   position=5,closedByDefault=true)
String SHARING="recording";
@ConfigSection(name="Playback & sound",description="Replay and alert options.",
   position=6,closedByDefault=true)
String EXTRA="extra";
@ConfigSection(name="PK Kill Cam",description="Save your kills locally. Only Share uploads a private copy.",
   position=7,closedByDefault=true)
String PK="pkKillCam",SAVE_PK="Save kills here in Local.";

@ConfigItem(keyName="pkWild",name="Wilderness",section=PK,position=0,description=SAVE_PK)
default boolean pkWild(){ return true;}
@ConfigItem(keyName="pkPvp",name="PvP Worlds",section=PK,position=1,description=SAVE_PK)
default boolean pkPvp(){ return true;}
@ConfigItem(keyName="pkBh",name="Bounty Hunter",section=PK,position=2,description=SAVE_PK)
default boolean pkBh(){ return true;}
@ConfigItem(keyName="pkArena",name="PvP Arena",section=PK,position=3,description=SAVE_PK)
default boolean pkArena(){ return true;}
@ConfigItem(keyName="pkCastle",name="Castle Wars",section=PK,position=4,description=SAVE_PK)
default boolean pkCastle(){ return false;}
@ConfigItem(keyName="pkLms",name="LMS",section=PK,position=5,description=SAVE_PK)
default boolean pkLms(){ return false;}
@ConfigItem(keyName="pkSoul",name="Soul Wars",section=PK,position=6,description=SAVE_PK)
default boolean pkSoul(){ return false;}
@ConfigItem(keyName="pkClan",name="Clan Wars",section=PK,position=7,description=SAVE_PK)
default boolean pkClan(){ return false;}
@ConfigItem(keyName="pkPits",name="Fight Pits",section=PK,position=8,description=SAVE_PK)
default boolean pkPits(){ return false;}
@ConfigItem(keyName="pkDeadman",name="Deadman",section=PK,position=9,description=SAVE_PK)
default boolean pkDeadman(){ return false;}

@ConfigItem(keyName=AUDIENCE_KEY,name="Show",section=SOURCES,position=0,
   description="Filter by friends or clan.")
default Audience audience(){ return Audience.ALL;}

@RequiredArgsConstructor
enum Audience{
 ALL("All deaths",false,false),FRIENDS("Friends only",true,false),
 CLAN("Clan only",false,true),BOTH("Friends/clan only",true,true);

 private final String label;
 final boolean friends,clan;
 @Override public String toString(){ return label;}

 static Audience from(boolean friends,boolean clan){
   return friends?clan?BOTH:FRIENDS:clan?CLAN:ALL;
 }
}

@ConfigItem(keyName="watchHcw",name="Hardcore Worlds",description="Receive Hardcore World deaths and PKs.",section=SOURCES,position=1)
default boolean watchHcw(){ return true;}
@ConfigItem(keyName=WORLDS_KEY,name="Normal Worlds",section=SOURCES,position=2,
   description="HCIM deaths, HCGIM life losses or both.")
default NormalWorlds normalWorlds(){ return NormalWorlds.OFF;}

@RequiredArgsConstructor
enum NormalWorlds{
 OFF("Off",0),HCIM("HCIM",ReplayDetails.HCIM),HCGIM("HCGIM",ReplayDetails.HCGIM),
 BOTH("Both",ReplayDetails.HCIM|ReplayDetails.HCGIM);

 private final String label;
 final int sources;

 @Override public String toString(){ return label;}
}

String AREA_KEY="replayArea",SOUND_KEY="replaySound",SOUND_VOLUME_KEY="soundVolume";
String GAME_SOUNDS="replayGameSounds",VOLUME_KEY="replayVolume";
String SHARING_KEY="automaticDeathSharingAccepted",VIEWER_ONLY_KEY="viewerOnly";
String MIN_TOTAL="minimumTotalLevel";

@ConfigItem(keyName=SHARING_KEY,name="Death Replay Sharing",
   description="Automatically share confirmed Hardcore losses and announced HCW kills. Private groups and replay codes are separate choices. "
       +"Real View includes camera, HUD, in-game cursor, clicks, actions and game sound IDs. "
       +"Replays can include names, location, skills, inventory, gear and bank estimate. On HCW this can also "
       +"relay the game's public death announcements with names, damage and location. No other chat.",
   section=SHARING,position=0)
default boolean shareDeathReplays(){ return false;}

@ConfigItem(keyName=VIEWER_ONLY_KEY,name="Viewer only",
   description="Watch both views. All your deaths and HCW kills are saved locally in 3D without cursor or clicks. "
       +"No announcements are forwarded. Private group sharing is a separate choice.",
   section=SHARING,position=1)
default boolean viewerOnly(){ return false;}

@Range(max=100)
@ConfigItem(keyName=AREA_KEY,name="Window area",hidden=true,
   description="Saved replay size.")
default int replayArea(){ return 0;}

@ConfigItem(keyName=SOUND_KEY,name="Alert sound",
   description="Death alert, including your own. Custom formats include WAV, AIFF and AU.",
   section=EXTRA,position=1)
default ReplaySound replaySound(){ return ReplaySound.YOU_ARE_DEAD;}

@Range(max=100)
@ConfigItem(keyName=SOUND_VOLUME_KEY,name="Alert volume",
   description="Death alert volume.",
   section=EXTRA,position=2)
default int soundVolume(){ return 30;}

@Range(max=3000)
@ConfigItem(keyName=MIN_TOTAL,name="Min total level",
   description="Minimum level of the deceased. 0 shows all.",position=2)
default int minimumTotalLevel(){ return 0;}

@ConfigItem(keyName=ANNOUNCEMENTS_KEY,name="HCW on regular worlds",section=CHAT,position=2,
   description="Receive public HCW deaths even without a replay. Your chat stays private.")
default boolean hcwAnnouncements(){ return true;}

@ConfigItem(keyName=GAME_SOUNDS,name="Recorded sounds",section=EXTRA,position=4,
   description="Play recorded effects up to game volume. Adjust with the replay speaker.")
default boolean replayGameSounds(){ return true;}

@ConfigItem(keyName="loopReplays",name="Loop replays",section=EXTRA,position=0,
   description="Repeat the replay unless another one is queued.")
default boolean loopReplays(){ return true;}

@Range(min=1,max=100)
@ConfigItem(keyName=VOLUME_KEY,name="Replay volume",hidden=true,
   description="Last non-zero volume on the replay bar.")
default int replayVolume(){ return 100;}

@RequiredArgsConstructor
enum ReplaySound{
 YOU_ARE_DEAD("You Are Dead!",-1),
 ICE_BARRAGE("Ice Barrage",ICE_BARRAGE_IMPACT),
 COW_MOO("Cow Moo",COW_ATMOSPHERIC),
 EVIL_CHICKEN("Evil Chicken",EVIL_CHICKEN_ATTACK),
 DEATH("Death sound",HUMAN_DEATH),
 RUBBER_CHICKEN("Rubber chicken",RUBBER_CHICKEN_CLUCK),
 TELEPORT("Teleport",TELEPORT_ALL),
 PRAYER_RECHARGE("Prayer recharge",net.runelite.api.gameval.SoundEffectID.PRAYER_RECHARGE),
 CREAKY_DOOR("Creaky door",CREAKYDOOR_OPEN),
 CUSTOM_FILE("Custom file…",-1),
 OFF("Off",-1);

 private final String label;
 final int id;

 @Override public String toString(){ return label;}
}
}
