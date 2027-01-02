package se.sandr.killcam;

import java.util.*;
import net.runelite.api.*;
import net.runelite.api.gameval.*;
import net.runelite.client.events.PlayerLootReceived;
import net.runelite.client.game.ItemManager;
import static net.runelite.api.gameval.VarbitID.*;
import static se.sandr.killcam.RecentDeaths.playerKey;

final class LocalPk{
@lombok.RequiredArgsConstructor
private enum Mode{
 WILD(KillCamConfig::pkWild),PVP(KillCamConfig::pkPvp),BH(KillCamConfig::pkBh),
 ARENA(KillCamConfig::pkArena),CASTLE(KillCamConfig::pkCastle),LMS(KillCamConfig::pkLms),
 SOUL(KillCamConfig::pkSoul),CLAN(KillCamConfig::pkClan),PITS(KillCamConfig::pkPits),
 DEADMAN(KillCamConfig::pkDeadman);
 final java.util.function.Predicate<KillCamConfig> enabled;
}
private final Map<String,Pending>pending=new HashMap<>();
private final Map<String,Long>named=new HashMap<>();
private int kills=-1;
private Mode last;
private long credit,lossAt;
private ReplayClip.Score loss;
private Items worn;

@lombok.RequiredArgsConstructor
private static class Pending{
 final Mode mode;
 final long at;
 final ReplayClip.Score score=new ReplayClip.Score();
}

private static boolean visible(Client c,int group){
 var root=c.getWidget(group,0);
 return root!=null&&!root.isHidden();
}

private static Mode mode(Client c){
 if(c.getVarbitValue(BR_INGAME)!=0||visible(c,InterfaceID.BR_OVERLAY)) return Mode.LMS;
 if(visible(c,InterfaceID.CASTLEWARS_STATUS_OVERLAY_SARADOMIN)
    ||visible(c,InterfaceID.CASTLEWARS_STATUS_OVERLAY_ZAMORAK)) return Mode.CASTLE;
 if(visible(c,InterfaceID.TZHAAR_FIGHTPIT_ORB)) return null;
 if(visible(c,InterfaceID.TZHAAR_FIGHTPIT)) return Mode.PITS;
 if(visible(c,InterfaceID.SOUL_WARS_GAME)) return Mode.SOUL;
 if(visible(c,InterfaceID.CLANWARS_HUD)||visible(c,InterfaceID.CLANWARS_FFA)) return Mode.CLAN;
 if(visible(c,InterfaceID.PVP_ARENA_HUD)||c.getWorldType().contains(WorldType.PVP_ARENA)
    ||c.getVarbitValue(THIS_IS_A_PVP_ARENA_WORLD)!=0) return Mode.ARENA;
 if(c.getVarbitValue(BH_IN_BH)!=0) return Mode.BH;
 if(c.getWorldType().contains(WorldType.DEADMAN)) return visible(c,InterfaceID.DEADMAN_TOURNAMENT_VIEWER)?null:Mode.DEADMAN;
 if(c.getWorldType().contains(WorldType.PVP)) return Mode.PVP;
 return c.getVarbitValue(INSIDE_WILDERNESS)!=0?Mode.WILD:null;
}

void clear(){
 pending.clear(); named.clear();
 last=null; credit=0;
 kills=-1; loss=null;
 worn=null;
}

ReplayClip.Score fallen(Client c,KillCamConfig cfg,Player target,long t){
 Mode m=mode(c);
 if(m==null || !m.enabled.test(cfg) || pending.size()>=16 || m==Mode.ARENA && visible(c,InterfaceID.PVP_ARENA_SPECTATOR)) return null;
 String name=playerKey(target.getName());
 var p=new Pending(m,t);
 if(pending.putIfAbsent(name,p)!=null) return null;
 p.score.credited=named.getOrDefault(name,0L)>t ||
     m==Mode.ARENA && (visible(c,InterfaceID.PVP_ARENA_HUD) || c.getLocalPlayer().getInteracting()==target);
 return p.score;
}

void message(String text,long t){
 int start=text.startsWith("You have killed ")?16:text.startsWith("You have defeated ")?18:0;
 if(start==0) return;
 String name=playerKey(text.substring(start).replaceFirst("[.!]$",""));
 if(!ReplayNames.valid(name)) return;
 named.put(name,t+1800);
 var p=pending.get(name);
 if(p!=null) p.score.credited=true;
}

void loot(PlayerLootReceived event,ItemManager prices){
 var name=event.getPlayer().getName();
 var p=name==null?null:pending.get(playerKey(name));
 if(p==null||!risk(p.mode)) return;
 long gp=0;
 for(var item:event.getItems()){
   long price=prices.getItemPrice(item.getId());
   if(price<=0||item.getQuantity()<=0||price>(Long.MAX_VALUE-gp)/item.getQuantity()) return;
   gp+=price*item.getQuantity();
 }
 if(gp>0) p.score.gp=gp;
}

private static boolean risk(Mode m){ return m==Mode.WILD||m==Mode.PVP||m==Mode.BH||m==Mode.DEADMAN;}
boolean minigame(){ return last!=null&&!risk(last);}

void dying(Client c,KillCamRuntime.Sample sample){
 if(!risk(mode(c))||sample.items==null) return;
 loss=sample.score=new ReplayClip.Score();
 worn=sample.items; lossAt=sample.time;
}

private static boolean subtract(Map<Integer,Integer> diff,Items items,int sign){
 if(items==null||items.inventory==null||items.equipment==null) return false;
 for(int[] slots:new int[][]{items.inventory,items.equipment})
   for(int i=0;i<slots.length;i+=2) if(slots[i+1]>0) diff.merge(slots[i],sign*slots[i+1],Integer::sum);
 return true;
}

void tick(Client c,ItemManager items,long t){
 if(loss!=null&&t-lossAt>=ReplayClip.AFTER) loss=null;
 if(loss!=null&&c.getBoostedSkillLevel(Skill.HITPOINTS)>0&&!c.getLocalPlayer().isDead()){
   var diff=new HashMap<Integer,Integer>();
   if(subtract(diff,worn,1)&&subtract(diff,KillCamRuntime.captureItems(c),-1)){
     long gp=0;
     for(var e:diff.entrySet()) if(e.getValue()>0){
       long price=items.getItemPrice(e.getKey());
       if(price<=0||price>(Long.MAX_VALUE-gp)/e.getValue()){ gp=-1; break;}
       gp+=price*e.getValue();
     }
     if(gp>0) loss.gp=gp;
   }
 }
 pending.values().removeIf(p->t-p.at>=ReplayClip.AFTER);
 named.values().removeIf(expiry->expiry<=t);
 Mode m=mode(c);
 int n=m==Mode.CASTLE?c.getVarbitValue(CASTLEWARS_KILLS):m==Mode.LMS?c.getVarbitValue(BR_KILLCOUNT)
    :m==Mode.SOUL?c.getVarpValue(VarPlayerID.SOUL_WARS_TOTAL_KILLS)
    :m==Mode.BH?c.getVarpValue(VarPlayerID.BH_2023_TARGET_KILL)+c.getVarpValue(VarPlayerID.BH_2023_ROGUE_KILL)
    :c.getVarbitValue(KDR_TRANSMIT_KILLS);
 if(m!=last) credit=0;
 else if(kills>=0&&n==kills+1) credit=t+1200;
 last=m; kills=n;
 if(credit>t){
   Pending match=null;
   for(var p:pending.values()) if(p.mode==m&&t-p.at<=1800){
     if(match!=null){ credit=0; return;}
     match=p;
   }
   if(match!=null){ match.score.credited=true; credit=0;}
 }
}
}
