package se.sandr.killcam;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

public final class WireAllocationProbe {
  private static volatile Object sink;
  @FunctionalInterface interface Operation { Object run() throws Exception; }

  public static void main(String[] args) throws Exception {
    Locale.setDefault(Locale.ROOT);
    ThreadMXBean memory = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    if (!memory.isThreadAllocatedMemorySupported()) throw new IllegalStateException("Thread allocation probe unavailable");
    memory.setThreadAllocatedMemoryEnabled(true);
    long thread = Thread.currentThread().getId();
    ReplayClip battle = BattleFixture.record(700);
    ReplayClip ordinary = ReplayItemsTest.recorded();
    byte[] dense = ReplayCodec.encodePrivate(battle);
    byte[] publicWire = publicReplay(battle);
    ReplayClip publicClip = ReplayCodec.decode(publicWire);
    Map<String,Operation> operations = new java.util.LinkedHashMap<>();
    operations.put("ordinary_encode", () -> ReplayCodec.encodePrivate(ordinary));
    operations.put("dense_encode", () -> ReplayCodec.encodePrivate(battle));
    operations.put("dense_decode", () -> ReplayCodec.decode(dense));
    operations.put("public_encode", () -> publicReplay(battle));
    operations.put("public_decode", () -> ReplayCodec.decode(publicWire));
    operations.put("standard_copy", () -> ReplayCodec.standardCopy(publicClip));
    for (int i=0;i<30;i++) for (Operation op:operations.values()) sink=op.run();
    try (var writer=Files.newBufferedWriter(Path.of(args[0]))) {
      writer.write("operation,iteration,nanos,alloc_bytes\n");
      for (int i=0;i<40;i++) for (var entry:operations.entrySet()) {
        long allocated=memory.getThreadAllocatedBytes(thread), start=System.nanoTime();
        sink=entry.getValue().run();
        long elapsed=System.nanoTime()-start, bytes=memory.getThreadAllocatedBytes(thread)-allocated;
        writer.write(entry.getKey()+","+i+","+elapsed+","+bytes+"\n");
      }
    }
    System.out.println("Dense fixture bytes: "+dense.length+", public: "+publicWire.length);
  }
  private static byte[] publicReplay(ReplayClip clip) throws Exception {
    var fighters=ReplayCodec.pvpFighters(clip);
    var names=ReplayNames.fighters(clip, fighters);
    var details=new ReplayDetails(clip,names);
    var events=ReplayCodec.encodeRich(clip,fighters,ReplayCodec.LIMIT-names.bytes(),details);
    return details.wrap(names.share(events,ReplayCodec.LIMIT),true,ReplayCodec.LIMIT);
  }
}
