package se.sandr.killcam;

import se.sandr.killcam.ReplayLevels.*;
import java.util.Arrays;
import java.util.List;
import net.runelite.api.*;
import net.runelite.client.hiscore.HiscoreSkill;

final class SkillTab{
 static final List<HiscoreSkill>ORDER=Arrays.stream(PovLabels.load("skills",24))
     .map(HiscoreSkill::valueOf).collect(java.util.stream.Collectors.toUnmodifiableList());
 private static final Skill[] SKILLS=ORDER.stream()
     .map(entry -> Skill.valueOf(entry.name())).toArray(Skill[]::new);

 static State capture(Client c,State previous,boolean death){
   int total=c.getTotalLevel();
   if(total<=0 || total>3000) return previous;
   byte[] values=previous==null ? new byte[2*SKILLS.length] : previous.levels;
   for(int i=0; i<SKILLS.length; i++){
     Skill skill=SKILLS[i];
     int base=c.getRealSkillLevel(skill);
     int current=death && skill==Skill.HITPOINTS ? 0 : c.getBoostedSkillLevel(skill);
     if(base<1 || base>99 || current<0 || current>255) return previous;
     int offset=2*i;
     if(base==values[offset] && current==(values[offset+1]&255)) continue;
     if(previous!=null && values==previous.levels) values=values.clone();
     values[offset]=(byte) base;
     values[offset+1]=(byte) current;
   }
   return previous!=null && values==previous.levels && total==previous.total
       ? previous : new State(values,total);
 }
}
