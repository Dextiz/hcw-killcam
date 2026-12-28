package se.sandr.killcam;

import okhttp3.*;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;
import java.nio.charset.StandardCharsets;

public final class UploadMatrixProbe {
  static byte[] payload(ReplayUpload upload) throws Exception {
    var f=ReplayUpload.class.getDeclaredField("bytes");f.setAccessible(true);return (byte[])f.get(upload);
  }
  static ReplayRelay.Capabilities caps(int n) {
    var b=new Response.Builder().request(new Request.Builder().url("https://relay.example.test/events").build())
        .protocol(Protocol.HTTP_1_1).code(204).message("OK");
    if(n!=0 && n!=8)b.header("HCW-PvP","1");
    if(n>=2 && n!=8)b.header("HCW-PK","1");
    if(n>=3)b.header(ReplayRelay.RICH,"1").header(ReplayRelay.MAX_PAYLOAD,"20480");
    if(n>=4)b.header(ReplayRelay.ITEMS,"1").header(ReplayNames.HEADER,ReplayNames.WEEK);
    if(n>=5)b.header(ReplayDetails.HEADER,"7").header(ReplayPrecision.HEADER,"1");
    if(n>=6)b.header(ReplayCodec.BATTLE_HEADER,Integer.toString(ReplayCodec.LIMIT));
    if(n>=7)b.header(ReplayPrecision.BARS_HEADER,"1").header(RealViewPacket.HEADER,"1");
    return new ReplayRelay.Capabilities(b.build());
  }
  public static void main(String[] args) throws Exception {
    var fixtures=new LinkedHashMap<String,Supplier<ReplayClip>>();
    fixtures.put("ordinary",()->ReplayFixture.clip(243));
    fixtures.put("pk",()->ReplayFixture.pkClip(243));
    fixtures.put("dense",()->BattleFixture.record(700));
    fixtures.put("playerbars",()->ReplayPlayerBarsTest.pk());
    fixtures.put("measured",()->ReplayPrecisionTest.measured(3));
    fixtures.put("view",()->{var c=ReplayPrecisionTest.measured(3);c.pov=RealViewPacketTest.view();return c;});
    try(var out=Files.newBufferedWriter(Path.of(args[0]),StandardCharsets.US_ASCII)) {
      out.write("fixture,caps,delayed,step,status,bytes,sha256\n");
      for(var entry:fixtures.entrySet())for(int n=0;n<9;n++)for(boolean delayed:new boolean[]{false,true}){
        String key=entry.getKey()+","+n+","+delayed;
        try {
          ReplayUpload upload=ReplayUpload.prepare(entry.getValue().get(),1,1,delayed?null:caps(n));
          upload.begin(0);
          var action=upload.next(caps(n),1);
          row(out,key,0,action,upload);
          if(action==ReplayUpload.Action.SEND)row(out,key,1,upload.response(413),upload);
        } catch(IOException invalid){out.write(key+",0,ERROR,0,\n");}
      }
    }
  }
  private static void row(java.io.Writer out,String key,int step,ReplayUpload.Action action,ReplayUpload u)throws Exception {
    byte[] data=action==ReplayUpload.Action.SEND?payload(u):new byte[0];
    String hash=data.length==0?"":Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(data));
    out.write(key+","+step+","+action+","+data.length+","+hash+"\n");
  }
}
