package se.sandr.killcam;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import se.sandr.killcam.ReplayArchiveClient.Entry;
import se.sandr.killcam.ReplayArchiveClient.Page;

final class ReplayHistoryPages {
  private static final int CAPACITY = 2048;
  private final List<Page> pages = new ArrayList<>();
  private final Map<Long, Entry> known = new LinkedHashMap<>();
  private int selected;

  void clear() {
    pages.clear();
    known.clear();
    selected = 0;
  }

  void append(Page page) {
    pages.add(page);
    for (Entry entry : page.entries) known.putIfAbsent(entry.id, entry);
  }

  Page current() { return pages.isEmpty() ? Page.EMPTY : pages.get(selected); }
  boolean first() { return selected == 0; }
  int number() { return selected + 1; }
  Collection<Entry> all() { return known.values(); }
  boolean hasNext() { return selected + 1 < pages.size() || cursor() != null; }

  boolean advance() {
    if (selected + 1 >= pages.size()) return false;
    selected++;
    return true;
  }

  boolean previous() {
    if (first()) return false;
    selected--;
    return true;
  }

  static final class Range {
    private static final int SIZE = ReplayArchiveClient.PAGE_SIZE;
    int start, end = SIZE;

    void reset() { start = 0; end = SIZE; }
    void extend() { end += SIZE; }
    void move(boolean next) {
      start = next ? end : Math.max(0, start - SIZE);
      end = start + SIZE;
    }

    <T> List<T> select(List<T> entries) {
      if (start > 0 && start >= entries.size()) {
        start = Math.max(0, entries.size() - 1) / SIZE * SIZE;
        end = start + SIZE;
      }
      return entries.subList(start, Math.min(end, entries.size()));
    }
  }

  Entry cursor() {
    return pages.isEmpty() || pages.size() * ReplayArchiveClient.PAGE_SIZE >= CAPACITY
        ? null : pages.get(pages.size() - 1).next;
  }
}
