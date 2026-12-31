package se.sandr.killcam;

import java.util.regex.Pattern;
import net.runelite.api.*;
import net.runelite.api.events.ChatMessage;
import net.runelite.client.util.Text;

final class DeathBroadcast{
 private static final java.util.List<ChatMessageType>CHANNELS=java.util.Arrays.asList(ChatMessageType.BROADCAST,ChatMessageType.GAMEMESSAGE);
 private static final String VICTIM=HcwNotice.PLAYER+"\\s*"+HcwNotice.LEVEL;
 private static final Pattern DIGITS=Pattern.compile("[0-9]+");
 private static final Pattern NAMED_KILLER=Pattern.compile(
     "^(.{1,80}?) killed "+VICTIM+" with (?:a |an )?\\d+ damage hit in \\S[^\\r\\n]*$",
     Pattern.CASE_INSENSITIVE);
 private static final Pattern KILLED=Pattern.compile(
     "^"+VICTIM+" was killed(?:[ .!].*)?$",Pattern.CASE_INSENSITIVE);
 private static final Pattern PREFIX=Pattern.compile(
     "^(?:\\[?\\d{1,2}:\\d{2}(?::\\d{2})?\\]?\\s+)?(?:@mes_hl_ora@\\s*)?",Pattern.CASE_INSENSITIVE);

 static String stripTags(String line){ return Text.removeTags(line).replace('\u00a0',' ').strip(); }

 static String plain(String line){ return line==null ? "" : PREFIX.matcher(stripTags(line)).replaceFirst(""); }

 private static String player(String plainLine){
   Death death=parse(plainLine);
   return death==null ? null : death.player;
 }

 static Death parse(String plainLine){
   var named=NAMED_KILLER.matcher(plainLine);
   if(named.matches()){
     String killer=named.group(1).strip();
     return new Death(named.group(2).strip(),ReplayNames.valid(killer) ? killer : null,named.group(3));
   }
   var killed=KILLED.matcher(plainLine);
   return killed.matches() ? new Death(killed.group(1).strip(),null,killed.group(2)) : null;
 }

 static final class Death{
   final String player,killer;
   final int totalLevel;

   Death(String player,String killer,String total){
     this.player=player;
     this.killer=killer;
     totalLevel=DIGITS.matcher(total).matches() ? Integer.parseInt(total) : 0;
   }

   boolean killedBy(String playerName){
     return killer!=null && playerName!=null
         && RecentDeaths.playerKey(killer).equals(RecentDeaths.playerKey(playerName));
   }
 }

 static String announcement(ChatMessage event){
   String line=announcement(event,false);
   return line!=null && fresh(event,System.currentTimeMillis()) ? line : null;
 }

 private static String announcement(ChatMessage event,boolean publicOnly){
   if(event.getTimestamp()<=0) return null;
   var type=event.getType();
   if(!CHANNELS.contains(type)) return null;
   if(publicOnly || type==ChatMessageType.GAMEMESSAGE){
     String name=event.getName(),sender=event.getSender();
     if(name!=null && !name.isBlank() || sender!=null && !sender.isBlank()) return null;
   }
   String line=plain(event.getMessage());
   return line.startsWith("[HCW] ") || line.startsWith("New Kill Cam for ") ? null : line;
 }

 private static boolean fresh(ChatMessage event,long nowMillis){
   return Math.abs(nowMillis/1000-event.getTimestamp())<=15;
 }

 static HcwNotice publicNotice(ChatMessage event,long nowMillis){
   if(event==null || !fresh(event,nowMillis)) return null;
   String line=announcement(event,true);
   if(line==null) return null;
   int split=line.indexOf(" killed ");
   if(split>0 && split<=12 && line.indexOf('_')>=0)
     line=line.substring(0,split).replace('_',' ').strip()+line.substring(split);
   return HcwNotice.parse(line,event.getTimestamp());
 }

 static RecentDeaths.Death matching(Client client,String rendered,ReplayEngine engine){
   var chat=client.getChatLineMap();
   int revision=client.getRevision();
   String line=plain(rendered),name=player(line);
   if(name==null) return null;
   channels:
   for(var type : CHANNELS){
     var broadcasts=chat.get(type.getType());
     if(broadcasts==null) continue;
     MessageNode selected=null;
     var messages=broadcasts.getLines();
     for(MessageNode message : messages){
       if(message==null ||(!line.equals(plain(message.getValue()))
           && !line.equals(plain(message.getRuneLiteFormatMessage())))) continue;
       if(selected!=null) continue channels;
       selected=message;
     }
     if(selected==null || selected.getTimestamp()<=0) continue;
     var death=engine.findDeath(name,selected.getTimestamp()*1000L,revision);
     if(death==null) continue;
     for(MessageNode message : messages){
       if(message==null || message==selected) continue;
       String other=player(plain(message.getValue()));
       if(other!=null && death.matches(other,message.getTimestamp()*1000L)) continue channels;
     }
     return death;
   }
   return null;
 }
}
