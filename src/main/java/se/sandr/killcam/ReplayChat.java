package se.sandr.killcam;

import java.util.*;
import java.util.regex.Pattern;
import net.runelite.api.*;

final class ReplayChat{
static final Map<Integer,IconID> BADGES=Map.of(ReplayDetails.HCW,IconID.HARDCORE_MAIN,
   ReplayDetails.HCIM,IconID.HARDCORE_IRONMAN,ReplayDetails.HCGIM,IconID.HARDCORE_GROUP_IRONMAN);
static final int SWORDS=31;
private String gap="";
private static final long MATCH_WINDOW=90_000;
private static final int CAP=100;
boolean rightClick=true;
private static final Pattern DISPLAY_TIME=Pattern.compile(
   "^\\[?(?:\\d{1,4}[-./]\\d{1,2}[-./]\\d{1,4} )?\\d{1,2}:\\d{2}(?::\\d{2})?(?: ?[ap]m)?\\]? +",
   Pattern.CASE_INSENSITIVE);
private final ArrayDeque<Row>rows=new ArrayDeque<>();

private String play(){ return " <col=0088cc>"+(rightClick?"Right-click":"Click")+" to play</col>";}

void rightClick(Client client,boolean enabled){
 if(rightClick==enabled) return;
 String old=play();
 rightClick=enabled;
 for(Row row:rows) if(row.id!=null) row.update(client,row.message.replace(old,play()));
}

private static final class Row{
 final String player;
 final MessageNode node;
 final int nodeId;
 String message,plain,announcement;
 long broadcast,received,expires;
 UUID id;
 int kind=ReplayDetails.HCW;
 String pkKiller;

 Row(String player,MessageNode node,String message){
   this.player=player; this.node=node;
   this.nodeId=node.getId(); this.message=message;
   this.plain=DeathBroadcast.plain(message);
 }

 boolean present(){ return node.getId()==nodeId&&message.equals(node.getValue());}

 void update(Client client,String replacement){
   if(message.equals(replacement)||!present()) return;
   if(message.equals(node.getRuneLiteFormatMessage())) node.setRuneLiteFormatMessage(replacement);
   node.setValue(replacement);
   message=replacement;
   plain=DeathBroadcast.plain(replacement);
   client.refreshChat();
 }

 static boolean sameEvent(long receivedAt,long broadcastAt){
   long delay=receivedAt-broadcastAt;
   return delay>=-15_000&&delay<=MATCH_WINDOW;
 }

 void attach(RecentDeaths.Death entry){
   id=entry.id; received=entry.receivedAt;
   expires=entry.expiresAt; kind=entry.kind;
   pkKiller=entry.pkKiller;
 }
}

private Row add(Client client,String player,String message){
 MessageNode node=client.addChatMessage(ChatMessageType.GAMEMESSAGE,"",message,null,false);
 if(node==null) return null;
 var row=new Row(player,node,message);
 if(rows.size()>=CAP) rows.removeFirst();
 rows.addLast(row);
 return row;
}

void announcement(Client client,HcwNotice notice,long now){
 String key=RecentDeaths.playerKey(notice.victim);
 long broadcast=notice.timestamp*1000L;
 var parsed=DeathBroadcast.parse(notice.text);
 String killer=parsed==null||parsed.killer==null?null:RecentDeaths.playerKey(parsed.killer);
 Row row=null;
 for(Row candidate:rows){
   if(candidate.kind!=ReplayDetails.HCW||!candidate.player.equals(key)) continue;
   if(candidate.announcement!=null){
     if(Math.abs(broadcast-candidate.broadcast)<=MATCH_WINDOW) return;
   } else if(Row.sameEvent(candidate.received,broadcast)){
     row=candidate;
   }
 }
 String message="<col=803400>[HCW] "+notice.text+"</col>";
 if(row==null) row=add(client,key,message);
 if(row==null) return;
 row.announcement=message; row.broadcast=broadcast;
 if(row.id!=null &&(row.pkKiller==null || row.pkKiller.equals(killer))){
   row.update(client,message+"<br>"+row.message);
 } else {
   row.id=null; row.pkKiller=killer;
   row.expires=now+MATCH_WINDOW+1;
   row.update(client,message);
 }
}

void ready(Client client,RecentDeaths.Death entry,int spacer){
 String name=ReplayNames.player(entry.displayName);
 if(name==null) return;
 int count=1;
 Row pending=null;
 for(Row row:rows){
   if(entry.id.equals(row.id)) return;
   if(!row.player.equals(entry.player)) continue;
   if(row.kind==ReplayDetails.HCW&&entry.kind==row.kind){
     if(row.id!=null&&Math.abs(entry.receivedAt-row.received)<=MATCH_WINDOW) return;
     if(row.id==null&&Row.sameEvent(entry.receivedAt,row.broadcast)){
       if(entry.pkKiller!=null&&!entry.pkKiller.equals(row.pkKiller)) return;
       pending=row;
     }
   }
   if(row.id!=null) count++;
 }
 String suffix=count>1?" #"+count:"";
 gap=spacer<0?"":"<img="+spacer+">";
 String icons=BADGES.get(entry.kind)+(entry.pk?gap+IconID.SKULL:"");
 String message="<col=ef6b15>Kill Cam</col> for "+icons+gap+name+suffix+" -"+play();
 if(pending==null||!pending.present()) pending=add(client,entry.player,message);
 else pending.update(client,pending.announcement+"<br>"+message);
 if(pending!=null) pending.attach(entry);
}

void dual(Client client,UUID first,UUID second){
 for(Row row:rows) if(first.equals(row.id)||second.equals(row.id)){
   String type=IconID.HARDCORE_MAIN.toString();
   String pk=gap+IconID.SKULL,dual=pk+gap+"<img="+SWORDS+">";
   if(!row.message.contains(dual))
     row.update(client,row.message.replace(type+(row.pkKiller==null?"":pk),type+dual));
   return;
 }
}

UUID match(String rendered,long now){
 if(rows.isEmpty()||rendered==null||!rendered.contains("to play")) return null;
 String plain=DISPLAY_TIME.matcher(DeathBroadcast.stripTags(rendered)).replaceFirst("");
 if(plain.startsWith("@")) plain=DeathBroadcast.plain(plain);
 for(Row row:rows){
   if(row.id==null||row.expires<=now||!row.plain.equals(plain)||row.node.getId()!=row.nodeId) continue;
   String value=row.node.getValue();
   if(row.message.equals(value)||plain.equals(DeathBroadcast.plain(value))) return row.id;
 }
 return null;
}

void expire(long now){
 rows.removeIf(row->row.expires<=now);
}

void stopAnnouncements(){ rows.removeIf(row->row.id==null);}
void clear(){ rows.clear();}
}
