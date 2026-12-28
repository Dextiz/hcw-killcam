package se.sandr.killcam;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.file.*;
import javax.imageio.ImageIO;
import javax.swing.JPanel;
import net.runelite.api.gameval.InterfaceID;
public class UiPaintParity {
  static final JPanel source = new JPanel();
  static Path out;
  static ReplayWindow window(Dimension size){return new ReplayWindow(()->size,null,p->{},a->{},(id,op,a,b)->{}, ReplayWindowFadeTest.settledClock());}
  static void render(ReplayWindow w, Dimension size, String name) throws Exception {
    var image=new BufferedImage(size.width,size.height,BufferedImage.TYPE_INT_RGB);
    var g=image.createGraphics();
    g.translate(w.getBounds().x,w.getBounds().y);
    Dimension drawn=w.render(g);
    if(drawn!=null)w.getBounds().setSize(drawn);
    g.dispose();
    ImageIO.write(image,"png",out.resolve(name+".png").toFile());
  }
  static void move(ReplayWindow w,int x,int y){w.mouseMoved(new MouseEvent(source,MouseEvent.MOUSE_MOVED,0,0,x,y,0,false,0));}
  static void click(ReplayWindow w,int x,int y,int button){
    w.mousePressed(new MouseEvent(source,MouseEvent.MOUSE_PRESSED,0,0,x,y,1,false,button));
    w.mouseReleased(new MouseEvent(source,MouseEvent.MOUSE_RELEASED,0,0,x,y,1,false,button));
    w.mouseClicked(new MouseEvent(source,MouseEvent.MOUSE_CLICKED,0,0,x,y,1,false,button));
  }
  static ReplayClip clip(){var c=ReplayFixture.clip(243);c.levels.observe(0,Replay12Test.stats(0,115,1920));return c;}
  static byte[] frame(){var frame=ByteBuffer.allocate(12+ReplayWindow.WIDTH*ReplayWindow.HEIGHT*3);frame.putInt(1).put((byte)1).put((byte)0).putShort((short)1000).putInt(0);for(int i=0;frame.hasRemaining();i++)frame.put((byte)(i*13));return frame.array();}
  static void free() throws Exception {
    for(var size:new Dimension[]{new Dimension(765,503),new Dimension(1274,964),new Dimension(1920,1080)}){
      var w=window(size);w.open(1,clip());w.setReplayArea(65);render(w,size,"free"+size.width+"-init");PackedFrames.display(w,frame());render(w,size,"free"+size.width+"-plain");
      var r=w.getBounds();move(w,r.x+r.width/2,r.y+r.height/2);render(w,size,"free"+size.width+"-controls");
      for(int i=0;i<3;i++){click(w,r.x+162,r.y+49+i*(ReplayItemPanel.TAB_SIZE+2),1);render(w,size,"free"+size.width+"-tab"+i);}
      click(w,r.x+r.width-49,r.y+14,1);render(w,size,"free"+size.width+"-help");
    }
  }
  static void recorded(boolean fixed) throws Exception {
    var size=fixed?new Dimension(765,503):new Dimension(1274,964);var w=window(size);var c=clip();
    if(fixed)c.pov=PovFixedTest.tape();else {var b=new PovTrack.Buffer();b.put(PovTrack.CAM,0,PovResizableTest.eye(1274,964));b.put(PovTrack.PANEL,0,InterfaceID.INVENTORY,1077,660,190,261,1);c.pov=b.take(0,0);}
    w.open(1,c);w.setReplayArea(100);var r=new ReplayRaster(c.pov,true);
    for(int t:new int[]{0,7100,7990,8200,8500}){
      r.sizeFor(c.pov.at(PovTrack.CAM,t));r.reset(0,0,0,0,0,1000);r.header.clear().putInt(1).put((byte)5).put((byte)0).putShort((short)t).putInt(0);r.targets.actor(-1,"Pilot",10,10);r.dot(new float[]{260,171,1},8,0xff00);w.frame(r.header.array(),r);
      move(w,-5,-5);render(w,size,"recorded"+size.width+"-"+t+"-plain");move(w,260,171);render(w,size,"recorded"+size.width+"-"+t+"-controls");
    }
    click(w,260,171,3);render(w,size,"recorded"+size.width+"-menu");
  }
  public static void main(String[] args) throws Exception {out=Path.of(args[0]);Files.createDirectories(out);free();recorded(true);recorded(false);}
}
