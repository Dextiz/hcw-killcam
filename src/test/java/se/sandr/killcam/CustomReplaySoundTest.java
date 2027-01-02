package se.sandr.killcam;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.runelite.client.audio.AudioPlayer;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.util.Filepath;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CustomReplaySoundTest {
  @Rule public final TemporaryFolder temporary = new TemporaryFolder();

  @Test public void makesRuneLitePlayTheImportedLocalFileAtTheChosenVolume() throws Exception {
    Filepath root = Filepath.Unchecked.getRooted(temporary.getRoot().toPath());
    Filepath original = root.joinSegment("notification.wav");
    original.write(wav());
    var played = new LinkedBlockingQueue<Float>();
    var paths = new LinkedBlockingQueue<Filepath>();
    AudioPlayer player = new AudioPlayer() {
      @Override public void play(Filepath file, float gain) {
        paths.add(file);
        played.add(gain);
      }
    };
    try (CustomReplaySound sound = new CustomReplaySound(() -> root, player)) {
      String name = sound.importFile(original).get(5, TimeUnit.SECONDS);
      assertTrue(root.join("custom-sounds", name).isFile());
      sound.play(name, 0);
      assertNull(played.poll(100, TimeUnit.MILLISECONDS));
      sound.play(name, 20);
      Float gain = played.poll(5, TimeUnit.SECONDS);
      assertNotNull(gain);
      assertEquals(-13.98f, gain, .01f);
      assertEquals(root.join("custom-sounds", name), paths.poll());
      Filepath invalid = root.joinSegment("not-a-sound.wav");
      invalid.write("invalid");
      assertThrows(ExecutionException.class, () -> sound.importFile(invalid).get(5, TimeUnit.SECONDS));
    }
  }

  @Test public void pluginAndRightClickAreEnabledByDefault() {
    assertTrue(KillCamPlugin.class.getAnnotation(PluginDescriptor.class).enabledByDefault());
    assertTrue(new KillCamConfig(){}.rightClickChat());
  }

  private static byte[] wav() {
    return ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(38)
        .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
        .putShort((short) 1).putShort((short) 1).putInt(8000).putInt(16000)
        .putShort((short) 2).putShort((short) 16)
        .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(2).putShort((short) 0).array();
  }
}
