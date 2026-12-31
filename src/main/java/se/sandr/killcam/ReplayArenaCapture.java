package se.sandr.killcam;

import static se.sandr.killcam.ReplayArena.*;
import static se.sandr.killcam.ReplayGround.RADIUS;
import static se.sandr.killcam.ReplayGround.SIDE;
import static net.runelite.api.Perspective.LOCAL_TILE_SIZE;

import java.util.*;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;
import net.runelite.api.coords.*;

final class ReplayArenaCapture extends CaptureTiles{
 private List<Floor>floor;
 private int originX,originY;

 private final Map<Integer,Boolean>doorIds=new HashMap<>();
 private final Set<PropKey>tracked=new LinkedHashSet<>(),outside=new LinkedHashSet<>();
 private Map<PropKey,Part>nearby=Map.of();
 // Survey order is dynamic parts first, then the static models checked for animation changes.
 private final List<Part>survey=new ArrayList<>();
 private int visible;
 private WorldPoint center;
 private boolean rescan=true;

 private final List<Tornado>tornadoes=new ArrayList<>();
 private final List<Impact>impacts=new ArrayList<>();
 private final long[] priority=new long[MAX_IMPACTS];
 private Snapshot current=Snapshot.EMPTY;
 private int cycle;

 Snapshot current(){ return current; }

 @Override void reset(){
   super.reset();
   current=Snapshot.EMPTY;
   tornadoes.clear();
   impacts.clear();
 }

 @Override void clearTiles(){
   super.clearTiles();
   tracked.clear();
   outside.clear();
   survey.clear();
   visible=0;
   nearby=Map.of();
   center=null;
   floor=null;
   rescan=true;
 }

 void changed(TileObject object){
   if(dangerFloor(object.getId())){
     floor=null;
     return;
   }
   if(rescan) return;
   var where=object.getWorldLocation();
   if(where==null){ rescan=true; return; }
   if(where.getPlane()!=center.getPlane()) return;
   int x=where.getX(),y=where.getY();
   if(object instanceof GameObject){
     var origin=((GameObject) object).getSceneMinLocation();
     if(origin==null){ rescan=true; return; }
     x=baseX+origin.getX();
     y=baseY+origin.getY();
   }
   mark(x-center.getX()+RADIUS,y-center.getY()+RADIUS,SIDE);
 }

 private static int index(int dx,int dy){ return (dx+RADIUS)*SIDE+dy+RADIUS; }

 boolean sample(Client client,Player player,NPC opponent){
   var view=player.getWorldView();
   var point=player.getLocalLocation();
   if(view==null || point==null || view.getScene()==null) return false;
   int plane=player.getWorldLocation().getPlane();
   var position=WorldPoint.fromLocal(view,point.getX(),point.getY(),plane);
   boolean entered=enter(view,plane);
   if(entered){
     originX=baseX*LOCAL_TILE_SIZE;
     originY=baseY*LOCAL_TILE_SIZE;
   }
   refresh(client,view,point,position);
   var props=props(client,entered ? List.of() : current.props);
   tornadoes.clear();
   for(NPC npc : view.npcs()){
     int id=npc.getId();
     if(!tornado(id) || npc.getWorldLocation().distanceTo(position)>RADIUS) continue;
     var local=npc.getLocalLocation();
     if(local==null) continue;
     int seq=npc.getAnimation();
     int frame=seq>=0 ? npc.getAnimationFrame() : npc.getPoseAnimationFrame();
     tornadoes.add(new Tornado(npc.getIndex(),id,originX+local.getX(),originY+local.getY(),
         npc.getCurrentOrientation()&2047,seq<0 ? npc.getPoseAnimation() : seq,Math.max(0,frame)));
     if(tornadoes.size()==MAX_TORNADOES) break;
   }
   if(tornadoes.size()>1) tornadoes.sort(Comparator.comparingInt(t -> t.index));

   impacts.clear();
   cycle=client.getGameCycle();
   effects(player,point);
   if(opponent!=null && opponent.getWorldView()==view && opponent.getWorldLocation().getPlane()==plane)
     effects(opponent,opponent.getLocalLocation());
   int reserved=impacts.size();
   var graphics=view.getGraphicsObjects();
   if(graphics!=null) for(GraphicsObject effect : graphics){
     if(reserved==MAX_IMPACTS) break;
     if(effect.finished() || effect.getLevel()!=plane || effect.getStartCycle()>cycle) continue;
     int id=effect.getId(),frame=effect.getAnimationFrame();
     if(id<0 || frame<0) continue;
     var local=effect.getLocation();
     if(local==null || !near(local.getSceneX()-point.getSceneX(),local.getSceneY()-point.getSceneY())) continue;
     int dx=local.getX()-point.getX(),dy=local.getY()-point.getY();
     long rank=(long) distanceSquared(dx,dy)<<32|(long) local.getX()<<16|local.getY();
     int i=reserve(impacts,priority,reserved,MAX_IMPACTS,rank);
     if(i>=0) impact(i,local,id,Perspective.getTileHeight(client,local,plane)-effect.getZ(),frame);
   }
   if(floor.equals(current.floor) && props.equals(current.props)
       && tornadoes.equals(current.tornadoes) && impacts.equals(current.impacts)) return false;
   current=new Snapshot(floor,List.copyOf(tornadoes),List.copyOf(impacts),props);
   return true;
 }

 // Keep the prefix intact and preserve encounter order for equal ranks.
 static int reserve(List<?>rows,long[] ranks,int start,int end,long rank){
   int i=rows.size();
   while(i>start && ranks[i-1]>rank) i--;
   if(i==end) return -1;
   if(rows.size()==end) rows.remove(end-1);
   System.arraycopy(ranks,i,ranks,i+1,rows.size()-i);
   ranks[i]=rank;
   return i;
 }

 private void effects(Actor actor,LocalPoint position){
   var effects=position==null ? null : actor.getSpotAnims();
   if(effects==null) return;
   for(ActorSpotAnim anim : effects){
     if(impacts.size()>=MAX_IMPACTS) break;
     int id=anim.getId(),frame=anim.getFrame();
     if(id>=0 && frame>=0 && anim.getStartCycle()<=cycle) impact(impacts.size(),position,id,anim.getHeight(),frame);
   }
 }

 private void impact(int i,LocalPoint point,int id,int height,int frame){
   impacts.add(i,new Impact(id,originX+point.getX(),originY+point.getY(),height,frame));
 }

 private List<Prop>props(Client client,List<Prop>previous){
   boolean added=false;
   for(int i=visible; i<survey.size(); i++){
     Part part=survey.get(i);
     if(part.renderable() instanceof DynamicObject) added|=tracked.add(part.key);
   }
   if(added) indexParts();

   Prop[] changed=visible==previous.size() ? null : new Prop[visible];
   for(int i=0; i<visible; i++){
     var old=i<previous.size() ? previous.get(i) : null;
     var prop=survey.get(i).state(client,originX,originY,old);
     if(changed==null && prop!=old) changed=previous.toArray(new Prop[visible]);
     if(changed!=null) changed[i]=prop;
   }
   return changed==null ? previous : List.of(changed);
 }

 private void indexParts(){
   survey.clear();
   for(PropKey key : tracked){
     var part=nearby.get(key);
     if(part==null) part=new Part(key,null,0,0);
     part.appendTo(survey);
   }
   if(survey.size()>MAX_PROPS) prioritize();
   visible=survey.size();
   for(Part part : nearby.values()) if(!tracked.contains(part.key)) part.appendTo(survey);
 }

 private void prioritize(){
   survey.sort(Comparator.comparingInt((Part part) -> distanceSquared(center.getX()-part.key.x,center.getY()-part.key.y))
       .thenComparingInt(part -> part.key.tile()).thenComparingInt(part -> part.object==null ? 1 : 0));
   int count=0,missing=0;
   for(int start=0; start<survey.size();){
     int tile=survey.get(start).key.tile(),end=start+1;
     while(end<survey.size() && tile==survey.get(end).key.tile()) end++;
     boolean fits=count+Math.min(end-start,MAX_PROPS)<=MAX_PROPS;
     for(int i=start; i<end; i++){
       Part part=survey.get(i);
       if(part.object==null &&(i-start>=MAX_PROPS || ++missing>2*MAX_PROPS))
         tracked.remove(part.key);
       else if(fits && count<MAX_PROPS) survey.set(count++,part);
     }
     start=end;
   }
   survey.subList(count,survey.size()).clear();
 }

 private static int distanceSquared(int x,int y){ return x*x+y*y; }

 private void refresh(Client client,WorldView view,LocalPoint point,WorldPoint world){
   int plane=world.getPlane();
   boolean moved=!world.equals(center);
   boolean hazards=floor==null || moved;
   boolean changed=moved || rescan || dirty();
   if(!changed && !hazards) return;
   boolean partial=!rescan &&(!moved || !dirty() && center.distanceTo(world)<=4);
   if(moved){
     outside.removeIf(key -> near(world,key) && tracked.add(key));
     tracked.removeIf(key -> !near(world,key) && outside.add(key));
     while(outside.size()>2*MAX_PROPS) outside.remove(outside.iterator().next());
     if(partial){
       nearby.keySet().removeIf(key -> !near(world,key));
       markEntering(world.getX()-center.getX(),world.getY()-center.getY());
     }
   }

   // Moving may expose an unannounced hazard anywhere. Only changed or entering
   // tiles need wall and decoration lookups during the same traversal.
   var fresh=new LinkedHashMap<PropKey,Part>();
   var tiles=hazards ? new LinkedHashMap<Integer,Floor>() : null;
   int sx=point.getSceneX(),sy=point.getSceneY();
   visit(level(view,plane),sx-RADIUS,sy-RADIUS,sx+RADIUS,sy+RADIUS,
       SIDE,partial && !hazards ? changedTiles : null,(x,y,tile) ->{
         if(tile==null) return;
         boolean readProps=!partial || changedTiles.get(index(x-sx,y-sy));
         int wx=baseX+x,wy=baseY+y;
         if(readProps){
           var wall=tile.getWallObject();
           if(wall!=null) put(fresh,null,wx,wy,wall,wall.getConfig(),wall.getRenderable2()!=null);
           var decor=tile.getDecorativeObject();
           if(decor!=null) put(fresh,null,wx,wy,decor,decor.getConfig(),decor.getRenderable2()!=null);
         }
         var ground=tile.getGroundObject();
         if(ground!=null) put(readProps ? fresh : null,tiles,wx,wy,ground,ground.getConfig(),false);
         var objects=tile.getGameObjects();
         if(objects==null) return;
         for(var object : objects){
           if(object==null) continue;
           var origin=readProps ? object.getSceneMinLocation() : null;
           boolean rooted=origin!=null && origin.getX()==x && origin.getY()==y;
           if(rooted || hazards) put(rooted ? fresh : null,tiles,wx,wy,object,object.getConfig(),false);
         }
       });
   if(hazards) floor=nearest(tiles,world.getX(),world.getY());
   if(!changed) return;

   if(center!=null &&(!partial || !moved)){
     nearby.keySet().removeIf(key ->{
       if(partial && !changedTiles.get(index(key.x-world.getX(),key.y-world.getY()))) return false;
       if(fresh.containsKey(key)) return false;
       if(near(world,key)) tracked.add(key);
       return true;
     });
     fresh.forEach((key,part) ->{
       Part old=nearby.get(key);
       if(near(center,key) &&(old==null || old.yaw!=part.yaw
           ||(old.second==null)!=(part.second==null))) tracked.add(key);
     });
   }
   for(PropKey key : fresh.keySet())
     if((key.type<=3 || key.type==10 || key.type==11)
         && doorIds.computeIfAbsent(key.id,id -> isDoor(client.getObjectDefinition(id)))) tracked.add(key);
   if(partial) nearby.putAll(fresh);
   else nearby=fresh;
   center=world;
   changedTiles.clear();
   rescan=false;
   indexParts();
 }

 private static boolean near(WorldPoint center,PropKey key){
   return near(center.getX()-key.x,center.getY()-key.y);
 }

 private static boolean near(int dx,int dy){
   return Math.max(Math.abs(dx),Math.abs(dy))<=RADIUS;
 }

 private void markEntering(int dx,int dy){
   for(int x=0; x<SIDE; x++){
     int row=x*SIDE;
     if(x+dx<0 || x+dx>=SIDE) changedTiles.set(row,row+SIDE);
     else if(dy<0) changedTiles.set(row,row-dy);
     else if(dy>0) changedTiles.set(row+SIDE-dy,row+SIDE);
   }
 }

 private static boolean isDoor(ObjectComposition definition){
   String id=definition==null ? null : definition.getName();
   if(id==null) return false;
   String name=id.toLowerCase(Locale.ROOT);
   return name.endsWith("door") || name.endsWith("gate") || name.endsWith("portcullis");
 }

 private static List<Floor>nearest(Map<Integer,Floor>floor,int wx,int wy){
   if(floor.size()<=MAX_FLOORS) return List.copyOf(floor.values());
   var closest=new ArrayList<>(floor.values());
   closest.sort(Comparator.comparingInt(f -> distanceSquared(f.x-wx,f.y-wy)));
   return List.copyOf(closest.subList(0,MAX_FLOORS));
 }

 private static void put(Map<PropKey,Part>result,Map<Integer,Floor>floor,
     int x,int y,TileObject object,int config,boolean twoParts){
   int id=object.getId(),type=config&31,yaw=(config>>6&3)*512;
   if(floor!=null && dangerFloor(id)){
     var p=object.getWorldLocation();
     if(p!=null) floor.put(p.getX()<<14|p.getY(),new Floor(p.getX(),p.getY(),id,type,yaw));
   }
   if(result==null || gauntletFloor(id) || type>=12 && type<=17) return;
   var key=new PropKey(x,y,id,type);
   if(type==11) yaw+=256;
   Part first=new Part(key,object,0,yaw);
   if(twoParts) first.second=new Part(key,object,1,(yaw+512)&2047);
   result.put(key,first);
 }

 @RequiredArgsConstructor
 private static final class Part{
   final PropKey key;
   final TileObject object;
   final int part,yaw;

   private Part second;

   void appendTo(List<Part>parts){
     parts.add(this);
     if(second!=null) parts.add(second);
   }

   Renderable renderable(){
     if(object instanceof GameObject) return ((GameObject) object).getRenderable();
     if(object instanceof GroundObject) return ((GroundObject) object).getRenderable();
     if(object instanceof WallObject){
       var wall=(WallObject) object;
       return part==0 ? wall.getRenderable1() : wall.getRenderable2();
     }
     var decor=(DecorativeObject) object;
     return part==0 ? decor.getRenderable() : decor.getRenderable2();
   }

   private Prop absent(Prop old){
     return old!=null && old.model==-1 && key.equals(old.key) ? old : Prop.absent(key);
   }

   Prop state(Client client,int originX,int originY,Prop old){
     var model=object==null ? null : renderable();
     var position=model==null ? null : object.getLocalLocation();
     if(position==null) return absent(old);
     int sequence=-1,frame=0,id=key.id;
     if(model instanceof DynamicObject){
       var dynamic=(DynamicObject) model;
       var current=dynamic.getRecordedObjectComposition();
       if(current==null){
         var base=client.getObjectDefinition(key.id);
         if(base!=null && base.getImpostorIds()!=null){
           current=base.getImpostor();
           if(current==null) return absent(old);
         }
       }
       if(current!=null) id=current.getId();
       var animation=dynamic.getAnimation();
       if(animation!=null){
         sequence=animation.getId();
         frame=Math.max(0,dynamic.getAnimFrame());
       }
     }
     int x=originX+position.getX(),y=originY+position.getY();
     if(object instanceof DecorativeObject){
       var decor=(DecorativeObject) object;
       x+=part==0 ? decor.getXOffset() : decor.getXOffset2();
       y+=part==0 ? decor.getYOffset() : decor.getYOffset2();
     }
     int height=-object.getZ();
     if(old!=null && old.model==id && old.x==x && old.y==y && old.height==height
         && old.yaw==yaw && old.sequence==sequence && old.frame==frame && key.equals(old.key)) return old;
     return new Prop(key,id,x,y,height,yaw,sequence,frame);
   }
 }
}
