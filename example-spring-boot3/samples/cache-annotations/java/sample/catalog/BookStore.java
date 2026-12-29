package sample.catalog;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Independent source of truth. Counters track calls to the store, not cache hits. */
public final class BookStore {
    private final Map<String, String> titles = new HashMap<>();
    private int titleLoads;
    private int summaryLoads;
    private int renames;
    private int deletes;
    private boolean failDelete;

    public void seed(String id, String title) {
        titles.put(id, Objects.requireNonNull(title));
    }

    public String current(String id) {
        return titles.get(id);
    }

    String loadTitle(String id) {
        titleLoads++;
        return current(id);
    }

    String loadSummary(String id) {
        summaryLoads++;
        String title = current(id);
        return title == null ? null : "Summary: " + title;
    }

    String rename(String id, String title) {
        renames++;
        if (!titles.containsKey(id)) throw new IllegalArgumentException("Unknown book: " + id);
        titles.put(id, Objects.requireNonNull(title));
        return title;
    }

    void delete(String id) {
        deletes++;
        if (failDelete) {
            failDelete = false;
            throw new IllegalStateException("Delete failed before mutation");
        }
        titles.remove(id);
    }

    public void failNextDelete() {
        failDelete = true;
    }

    public int titleLoads() { return titleLoads; }
    public int summaryLoads() { return summaryLoads; }
    public int renames() { return renames; }
    public int deletes() { return deletes; }
}
