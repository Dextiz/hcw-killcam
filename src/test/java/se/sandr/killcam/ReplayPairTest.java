package se.sandr.killcam;

import static org.junit.Assert.*;

import java.util.UUID;
import org.junit.Test;
import se.sandr.killcam.RecentDeaths.Death;

public class ReplayPairTest {
  @Test public void moderationOnlyMatchesRelayIdsAndIgnoresInvalidUpdates() {
    var inbox = new Inbox();
    assertTrue(inbox.moderate("12,34"));
    assertFalse(inbox.moderate("12,34"));
    assertFalse(inbox.moderate("56,bad"));
    assertTrue(inbox.removed(new UUID(0, 34)));
    assertFalse(inbox.removed(new UUID(1, 34)));
    assertFalse(inbox.removed(new UUID(0, 56)));
    assertTrue(inbox.moderate("12"));
    assertFalse(inbox.removed(new UUID(0, 34)));
  }

  private static final DeathBroadcast.Death KILL =
      new DeathBroadcast.Death("Mega Hard", "HCW Demo", "1700");

  @Test public void bothReportsBeforeBroadcastHaveOnePrimaryAndKeepBothClips() {
    var events = new Announcements<String>();
    assertNull(events.receive("Mega_Hard", "Wrong", 0, "other"));
    assertNull(events.receive("Mega_Hard", null, 1, "victim"));
    assertNull(events.receive("Mega Hard", "HCW Demo", 2, "pk"));
    var match = events.announce(KILL, 99, 3);
    assertEquals("pk", match.replay);
    assertEquals("victim", match.also);
    assertNull(events.receive("Mega Hard", "HCW Demo", 4, "duplicate"));
    assertNull(events.receive("Mega Hard", null, 5, "duplicate"));
    assertNull(events.announce(KILL, 99, 6));
  }

  @Test public void eachRoleMatchesAtMostOnceInEitherOrder() {
    for (boolean firstPk : new boolean[]{true, false}) {
      var events = new Announcements<String>();
      assertNull(events.announce(KILL, 100, 0));
      for (boolean pk : new boolean[]{firstPk, !firstPk}) {
        assertNull(events.receive("Mega Hard", "Other", 1, "unrelated"));
        String killer = pk ? "hcw_demo" : null;
        assertEquals("right", events.receive("Mega\u00a0Hard", killer, 2, "right").replay);
        assertNull(events.receive("Mega Hard", killer, 3, "duplicate"));
      }
    }
  }

  @Test public void aLatePerspectiveCannotReuseAnExpiredOrUnnamedBroadcast() {
    var events = new Announcements<String>();
    events.announce(KILL, 100, 0);
    assertNotNull(events.receive("Mega Hard", null, 100, "victim"));
    assertNull(events.receive("Mega Hard", "HCW Demo", 90_000, "late"));
    events.clear();
    events.announce(new DeathBroadcast.Death("Mega Hard", null, "1700"), 101, 90_001);
    assertNull(events.receive("Mega Hard", "HCW Demo", 90_002, "unverified"));
  }

  static ReplayClip recording(boolean pk) {
    var clip = pk ? ReplayFixture.pkClip(243) : ReplayFixture.multiPvpClip(243);
    clip.localMotion = clip.rich = true;
    if (pk) {
      clip.names.remember(25, "Mega Hard");
    } else {
      clip.name = "Mega_Hard";
      clip.killer = "hcw demo";
      clip.combatants.put(25, clip.killer);
      clip.names.remember(25, "HCW Demo");
    }
    clip.pov = new Timeline();
    int[] eye = {0, -2000, 2000, pk ? 4096 : 12288, 2048, 512, 4, 4, 512, 334, 765, 503};
    clip.pov.rows(Timeline.CAM).add(new Timeline.Row(0, eye));
    clip.pov.rows(Timeline.SOUND).add(new Timeline.Row(8000, new int[]{pk ? 11 : 22, 0, 0, -1}));
    return clip;
  }

  static byte[] packet(ReplayClip clip) throws Exception {
    byte[] named = clip.project(Codec.pvpFighters(clip), ReplayClip.Format.COMPACT);
    return RealViewPacket.encode(named, clip.pov, Codec.LIMIT);
  }

  static Death entry(ReplayClip clip, long at) throws Exception {
    var packet = RealViewPacket.received(packet(clip));
    return packet.entry(UUID.randomUUID(), ReplayArchiveClient.decodePublic(packet), at,
        KillCamRuntime.now() + 60_000, true);
  }

  @Test public void sharedTracksPreserveDeathTypeAndRequireNegotiatedSupport() throws Exception {
    var url = okhttp3.HttpUrl.get("https://example.invalid/");
    var request = ReplayRelay.request(url, 7).header("HCW-PK", "1").build();
    var offer = new okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
        .code(204).message("").headers(request.headers());
    var relay = new ReplayRelay.Capabilities(offer.build());
    var old = new ReplayRelay.Capabilities(offer.removeHeader(Precision.BARS_HEADER).build());
    for (int kind : new int[]{ReplayDetails.HCW, ReplayDetails.HCIM, ReplayDetails.HCGIM}) {
      var clip = recording(false);
      clip.kind = kind;
      clip.normalWorld = kind != ReplayDetails.HCW;
      clip.names.remember(88, "Bystander");
      var shared = RealViewPacket.received(packet(clip)).publicClip();
      assertEquals(kind, shared.kind);
      assertEquals(clip.normalWorld, shared.normalWorld);
      assertTrue(shared.names.empty());
      assertFalse(shared.isOwnRecording());
      var upload = Upload.prepare(clip, 1, 1, null, UUID.randomUUID());
      upload.begin(0);
      assertEquals(Upload.Action.WAIT, upload.next(null, 1));
      assertEquals(Upload.Action.REJECTED, upload.next(old, 2));
      assertEquals(Upload.Action.SEND, upload.next(relay, 3));
      clip.unconfirmed = true;
      assertThrows(java.io.IOException.class, () -> packet(clip));
      var reopened = Codec.decode(Codec.encodePrivate(clip));
      assertTrue(reopened.unconfirmed);
      assertFalse(Codec.eligibleForRelay(reopened));
    }
  }

  @Test public void matchesReciprocalPublicPerspectivesInEitherOrder() throws Exception {
    var pk = entry(recording(true), 100_000);
    var death = entry(recording(false), 100_900);
    assertTrue(Pair.matches(pk, death));
    assertTrue(Pair.matches(death, pk));
    assertFalse(Pair.matches(pk, pk));
    assertFalse(Pair.matches(death, death));
    assertFalse(Pair.matches(pk, entry(recording(false), 190_001)));
    death.announcedOpponent = "Other";
    assertFalse(Pair.matches(pk, death));
  }

  @Test public void publicPairsDoNotRequireRealView() throws Exception {
    var kill = recording(true);
    var death = recording(false);
    death.pov = null;
    var view = entry(death, 100_001);
    assertTrue(Pair.matches(entry(kill, 100_000), view));
    kill.pov = null;
    var pk = entry(kill, 100_000);
    assertTrue(Pair.matches(view, pk));
    assertTrue(Pair.matches(pk, entry(recording(false), 100_001)));
  }

  @Test public void alignsOnlyCorroboratedHitsOnTheVictim() {
    var death = recording(false);
    var pk = recording(true);
    death.frames.clear();
    pk.frames.clear();
    for (int i = 0; i < 2; i++) {
      int t = death.eventTime() - 1800 + 1800 * i;
      var hit = new KillCamRuntime.State();
      hit.hit = new int[] {0, 3 + i};
      death.frames.add(new ReplayClip.Frame(t, 0, hit));
      var seen = hit.copy();
      seen.hitTarget = 25;
      pk.frames.add(new ReplayClip.Frame(t - 4200 - i * 18, 0, seen));
    }
    assertEquals(4218, Pair.delay(death, pk));
    for (var clip : new ReplayClip[]{death, pk})
      for (var frame : clip.frames) frame.state.hit[1] = 12;
    assertEquals(4218, Pair.delay(death, pk));
    pk.frames.get(0).state.hitTarget = 26;
    assertEquals(-1, Pair.delay(death, pk));
  }

  @Test public void rejectsWrongIdentitiesAndVersions() throws Exception {
    var pk = entry(recording(true), 100_000);
    var death = recording(false);
    death.name = "Another";
    assertFalse(Pair.matches(pk, entry(death, 100_001)));
    death = recording(false);
    death.revision++;
    assertFalse(Pair.matches(pk, entry(death, 100_001)));
    death = recording(false);
    death.killer = null;
    var unknown = entry(death, 100_001);
    assertFalse(Pair.matches(pk, unknown));
    unknown.announcedOpponent = "hcw_demo";
    assertTrue(Pair.matches(pk, unknown));
    var other = recording(true);
    other.name = "Another";
    assertFalse(Pair.matches(entry(other, 100_002), unknown));
  }

  @Test public void privateAndUnseenRecordingsAreNeverSelectableAsCompanions() throws Exception {
    var pk = entry(recording(true), 100_000);
    var clip = recording(false);
    byte[] data = Codec.encodePrivate(clip);
    var local = new Death(UUID.randomUUID(), clip, data, 100_001, Long.MAX_VALUE, true, true);
    local.localPov = clip.pov.encode(data);
    assertFalse(Pair.matches(pk, local));
    var hidden = entry(clip, 100_001);
    hidden.visible = false;
    assertFalse(Pair.matches(pk, hidden));
  }

  @Test public void onlyFreshMatchingNoticesCanFillAMissingIdentityAndAConflictStaysBlocked() throws Exception {
    var pk = entry(recording(true), 100_000);
    var unknown = recording(false);
    unknown.killer = null;
    var packet = RealViewPacket.received(packet(unknown));
    var clip = ReplayArchiveClient.decodePublic(packet);
    var recent = new RecentDeaths();
    var id = UUID.randomUUID();
    var older = packet.entry(id, clip, 1000, 40_000, true);
    older.confirmOpponent("HCW Demo");
    recent.remember(older);
    var copy = packet.entry(id, clip, 100_000, 40_000, true);
    recent.applyNotice(copy, 10_000);
    assertFalse(Pair.matches(pk, copy));
    var live = packet.entry(id, clip, 100_000, 40_000, true);
    live.confirmOpponent("HCW Demo");
    recent.remember(live);
    recent.applyNotice(copy, 10_000);
    assertTrue(Pair.matches(pk, copy));
    copy.confirmOpponent("Someone else");
    recent.applyNotice(copy, 10_000);
    assertFalse(Pair.matches(pk, copy));
    live.confirmOpponent(null);
    assertFalse(Pair.matches(pk, live));
  }

  @Test public void matchingNamesCannotJoinDistantEventsOrDifferentFloors() {
    var pk = recording(true);
    var death = recording(false);
    var tile = pk.origin;
    assertTrue(Pair.sameScene(pk, death));
    death.origin = new ReplayClip.Location(0, tile.plane, tile.x + 25, tile.y, null);
    assertFalse(Pair.sameScene(pk, death));
    death.origin = new ReplayClip.Location(0, tile.plane + 1, tile.x, tile.y, null);
    assertFalse(Pair.sameScene(pk, death));
  }

  @Test public void requireTheSameRotatedRoomAfterShiftingToTheOtherPlayersChunk() {
    var pk = recording(true);
    var death = recording(false);
    int[] a = new int[25], b = new int[25];
    for (int i = 0; i < a.length; i++) {
      int u = 400 + i / 5, v = 700 + i % 5;
      a[i] = u << 14 | v << 3 | (i % 4) << 1;
    }
    for (int i = 0; i < b.length; i++) b[i] = i / 5 < 4 && i % 5 > 0 ? a[i + 4] : -1;
    pk.origin = new ReplayClip.Location(0, 1, 3207, 3200, a);
    death.origin = new ReplayClip.Location(0, 1, 3208, 3199, b);
    assertTrue(Pair.sameScene(pk, death));
    assertTrue(Pair.sameScene(death, pk));
    for (int conflict : new int[]{2, 1 << 14, 1 << 24}) {
      b[12] ^= conflict;
      assertFalse(Pair.sameScene(pk, death));
      b[12] ^= conflict;
    }
    death.origin = new ReplayClip.Location(0, 1, 3207, 3200, null);
    assertFalse(Pair.sameScene(pk, death));
    assertFalse(Pair.sameScene(death, pk));
    death.origin = new ReplayClip.Location(0, 1, 3207, 3200, new int[0]);
    assertFalse(Pair.sameScene(pk, death));
    java.util.Arrays.fill(a, -1);
    death.origin = pk.origin;
    assertFalse(Pair.sameScene(pk, death));
  }
}
