package com.jinxed.goldcrafter;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Price and margin readings over time, for the dashboard's line charts. A point is added only when the bot actually
 * reads a price (order pages, /ah, /sell) - nothing is polled. Saved to config/goldcrafter-history.json.
 * No Minecraft types in here.
 */
final class PriceHistory {
    private PriceHistory() {}

    /** Points kept per series (oldest dropped first). */
    static final int MAX_POINTS = 2000;
    /** The same value again within this long isn't stored twice. */
    static final long SAME_VALUE_GAP_MS = 10 * 60_000L;

    static final class Data {
        Map<String, List<double[]>> series = new LinkedHashMap<>();
        Map<String, String> labels = new LinkedHashMap<>();
    }

    private static Data data = new Data();
    private static final Gson GSON = new Gson();
    /** JSON for /api/history, rebuilt on the game thread whenever a point is added. */
    static volatile String json = GSON.toJson(new Data());
    static boolean dirty;

    static synchronized void record(String key, String label, double value, long time) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return;
        data.labels.put(key, label);
        List<double[]> list = data.series.computeIfAbsent(key, k -> new ArrayList<>());
        if (!list.isEmpty()) {
            double[] last = list.get(list.size() - 1);
            if (last[1] == value && time - (long) last[0] < SAME_VALUE_GAP_MS) return;
            if (time < (long) last[0]) return;
        }
        list.add(new double[]{time, value});
        while (list.size() > MAX_POINTS) list.remove(0);
        dirty = true;
        json = GSON.toJson(data);
    }

    static synchronized int size(String key) { List<double[]> l = data.series.get(key); return l == null ? 0 : l.size(); }

    static synchronized void clear() { data = new Data(); dirty = true; json = GSON.toJson(data); }

    static synchronized void load(Path file) {
        try {
            if (!Files.exists(file)) return;
            Data d = GSON.fromJson(Files.readString(file), new TypeToken<Data>() {}.getType());
            if (d != null && d.series != null && d.labels != null) { data = d; json = GSON.toJson(data); }
        } catch (Exception ignored) {}
    }

    static synchronized void save(Path file) {
        try { Files.createDirectories(file.getParent()); Files.writeString(file, json); dirty = false; } catch (Exception ignored) {}
    }
}
