package se.sandr.killcam;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.Map;
import net.runelite.api.gameval.ItemID;
import org.junit.Test;

public class ReplayBankValueTest {
  private static void amount(long gp, String expected) {
    assertEquals(expected, LocalBankValue.label(new LocalBankValue.Report(gp, false)));
    assertEquals("~" + expected, LocalBankValue.label(new LocalBankValue.Report(gp, true)));
  }

  @Test public void compactTotalsKeepTheirMagnitudeAtRoundingBoundaries() {
    amount(0, "0");
    amount(999_999, "999K");
    amount(1_000_000, "1M");
    amount(12_345_000, "12.3M");
    amount(999_999_499, "999M");
    amount(999_999_500, "999M");
    amount(999_999_999, "999M");
    amount(1_000_000_000, "1B");
    amount(999_999_500_000L, "999B");
    amount(999_999_999_999L, "999B");
    amount(1_000_000_000_000L, "1T");
    amount(2_147_483_647_000L, "2.14T");
    amount(999_999_999_999_999L, "999T");
    amount(1_000_000_000_000_000L, "1E+15");
    amount(Long.MAX_VALUE, "9.22E+18");
  }

  @Test public void aLargePlatinumStackKeepsItsValueAfterReopening() throws IOException {
    ReplayClip clip = ReplayFixture.clip(243);
    clip.rich = true;
    clip.localMotion = true;
    clip.bank = LocalBankValue.estimate("Sample", Map.of(ItemID.PLATINUM, 1_234_567_890L,
        ItemID.ABYSSAL_WHIP, 1L), Map.of()).report;
    ReplayClip reopened = ReplayCodec.decode(ReplayCodec.encodePrivate(clip));
    assertEquals(1_234_567_890_000L, reopened.bank.gp);
    assertEquals("~1.23T", LocalBankValue.label(reopened.bank));
  }
}
