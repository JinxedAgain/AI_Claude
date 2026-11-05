package com.jinxed.goldcrafter;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.item.Item;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static com.jinxed.goldcrafter.HudLayout.UNKNOWN;
import static com.jinxed.goldcrafter.HudLayout.count;
import static com.jinxed.goldcrafter.HudLayout.money;

/**
 * Right-side HUD panel: gathers the numbers from the game ({@link #model}) and draws them with {@link HudLayout}.
 * It shrinks itself to fit small windows / big GUI scales, and follows "hudScale" in the config.
 */
final class HudPanel {
    private HudPanel() {}

    static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");

    static String pct(double fraction) { return String.format("%.1f%%", fraction * 100); }
    /** "Block of Gold" -> "Gold", other items keep their name. */
    static String shortName(Item i) { return Product.name(i).replaceFirst("^Block of ", ""); }
    /** Money that may not have been seen yet (negative = unknown). */
    static long opt(long v) { return v < 0 ? UNKNOWN : v; }

    static void render(DrawContext d) {
        MinecraftClient c = MinecraftClient.getInstance();
        Settings s = GoldCrafter.settings;
        if (s == null || !s.hudEnabled || c.player == null || c.options.hudHidden || c.currentScreen instanceof GoldConfigScreen) return;
        HudLayout.Model m = model(c, s, System.currentTimeMillis());
        int sw = d.getScaledWindowWidth(), sh = d.getScaledWindowHeight();
        HudLayout.Painter p = painter(d, c.textRenderer);
        double wFit = sw * 0.42 / HudLayout.W;
        int lines = Service.sidebarLines;
        if (lines > 0) {
            // The server scoreboard sits on the right, centred: stats above it, market/inventory below it.
            int k = lines * 9, sbBottom = sh / 2 + k / 3, sbTop = sbBottom - k - 10;
            float scale = (float) Math.max(0.35, Math.min(s.hudScale, Math.min(wFit, Math.min((sbTop - 4) / (double) HudLayout.topHeight(),
                (sh - sbBottom - 6) / (double) HudLayout.bottomHeight()))));
            if (scale < 0.6) {
                // Not enough room above/below the scoreboard (small window or big GUI scale): put the panel to its left.
                int sbW = 0;
                for (String l : Service.sidebarText) sbW = Math.max(sbW, c.textRenderer.getWidth(l));
                sbW += 14;
                float s2 = (float) Math.max(0.4, Math.min(s.hudScale, Math.min((sh - 6) / (double) HudLayout.height(), (sw - sbW - 6) * 0.5 / HudLayout.W)));
                p.push(sw - sbW - 4 - HudLayout.W * s2, 2, s2);
                try { HudLayout.draw(p, m); } finally { p.pop(); }
                return;
            }
            float x = sw - HudLayout.W * scale - 2;
            p.push(x, 2, scale);
            try { HudLayout.drawTop(p, m); } finally { p.pop(); }
            p.push(x, Math.max(sbBottom + 4, sh - 2 - HudLayout.bottomHeight() * scale), scale);
            try { HudLayout.drawBottom(p, m); } finally { p.pop(); }
            return;
        }
        float scale = (float) Math.max(0.4, Math.min(s.hudScale, Math.min((sh - 6) / (double) HudLayout.height(), wFit)));
        p.push(sw - HudLayout.W * scale - 2, 2, scale);
        try { HudLayout.draw(p, m); } finally { p.pop(); }
    }

    static HudLayout.Painter painter(DrawContext d, TextRenderer t) {
        return new HudLayout.Painter() {
            @Override public void fill(int x1, int y1, int x2, int y2, int argb) { d.fill(x1, y1, x2, y2, argb); }
            @Override public void text(String s, int x, int y, int argb) { d.drawTextWithShadow(t, s, x, y, argb); }
            @Override public int width(String s) { return t.getWidth(s); }
            @Override public String trim(String s, int maxWidth) { return t.getWidth(s) <= maxWidth ? s : t.trimToWidth(s, Math.max(0, maxWidth - t.getWidth(".."))) + ".."; }
            @Override public void push(float tx, float ty, float sc) { var mx = d.getMatrices(); mx.pushMatrix(); mx.translate(tx, ty); mx.scale(sc, sc); }
            @Override public void pop() { d.getMatrices().popMatrix(); }
        };
    }

    /** Collect everything the panel shows. */
    static HudLayout.Model model(MinecraftClient c, Settings s, long now) {
        HudLayout.Model m = new HudLayout.Model();
        boolean run = GoldCrafter.running;
        m.running = run;
        m.session = Service.duration(now - Service.sessionStart);
        m.runTimer = run ? Service.duration(now - GoldCrafter.runStartedAt) : "";
        m.activity = GoldCrafter.activity();
        m.since = HHMM.format(Instant.ofEpochMilli(Service.sessionStart).atZone(ZoneId.systemDefault()));
        m.profit = Math.round(Service.profitTotal);
        m.rate = Math.round(Service.ratePerHour(now));
        long span = Service.rateSpan(now);
        m.rateWindow = Math.max(1, span / 60_000) + "m";
        m.balStart = opt(Service.balanceStart);
        m.balNow = opt(Service.balanceEstimate());
        for (int i = 0; i < Service.WINDOWS.length; i++) m.last[i] = Math.round(Service.profitIn(Service.WINDOWS[i], now));
        m.est1 = m.rate; m.est6 = m.rate * 6; m.est24 = m.rate * 24;
        long perHour = Math.round(Service.itemsIn(span, now) * 3_600_000.0 / span);
        m.pace = "≈ " + count(perHour) + " made/hr • " + money(Math.round(Service.profitEach())) + " profit each";

        m.netWorth = opt(Service.cashWorth());
        m.worthNote = Service.balanceStatus();
        m.bal = m.balNow;
        m.orders = opt(Service.ordersReserved); m.ordersActive = Service.ordersActive;
        m.listed = opt(Service.listedValue); m.listedStacks = Service.listedStacksNow;
        m.inventory = Service.inventoryValue(c);

        StringBuilder tops = new StringBuilder("Top"), bids = new StringBuilder("Bid");
        for (Product.Need n : Product.needs) {
            Item b = n.buy();
            long top = GoldCrafter.topSeen.getOrDefault(b, 0L);
            long bid = b == Product.primaryBuy() ? s.lastOrderPrice : s.lastOtherPrices.getOrDefault(Product.id(b), 0L);
            tops.append("  ").append(shortName(b)).append(' ').append(top > 0 ? money(top) : "-");
            bids.append("  ").append(shortName(b)).append(' ').append(bid > 0 ? money(bid) : "-");
        }
        m.tops = tops.toString(); m.bids = bids.toString();
        String maxBid = "-", cost = "-", ah = "-", shop = "-", best = "", ahStack = "-";
        try {
            maxBid = money(GoldCrafter.maxBid());
            cost = money(Math.round(s.costPerApple(s.costBasis())));
            ah = pct(s.marginAt(s.sellPerApple()));
            if (s.lastShopPayEach > 0) shop = pct(s.marginAt(s.lastShopPayEach));
            long est = GoldCrafter.estimateAhStack();
            ahStack = est > 0 ? money(est) : "-";
            if (s.lastShopPayEach > 0 && est > 0) best = s.lastShopPayEach * Product.stack() >= est ? "  → /sell" : "  → AH";
        } catch (Exception ignored) {}
        m.maxLine = "Max " + shortName(Product.primaryBuy()) + " bid " + maxBid + " • Cost " + cost + "/ea";
        m.marginLine = "Margin AH " + ah + "  /sell " + shop + best;
        m.stackLine = "Stack: AH ~" + ahStack + "  /sell " + (s.lastShopPayEach > 0 ? money(s.lastShopPayEach * Product.stack()) : "-");

        StringBuilder l1 = new StringBuilder(), l2 = new StringBuilder();
        for (int i = 0; i < Product.needs.size(); i++) {
            Product.Need n = Product.needs.get(i);
            StringBuilder b = i == 0 ? l1 : l2;
            if (b.length() > 0) b.append("  •  ");
            boolean first = true;
            for (var f : n.forms().keySet()) { int k = GoldCrafter.invCount(c, f); if (k == 0 && !first) continue; b.append(first ? "" : ", ").append(count(k)).append(' ').append(Product.name(f)); first = false; }
        }
        m.inv1 = l1.toString(); m.inv2 = l2.toString();
        m.inv3 = count(GoldCrafter.invCount(c, Product.product)) + " " + Product.name() + " • " + GoldCrafter.invFree(c) + " free slots";

        String foot = Service.lastLog();
        if (run && GoldCrafter.mode == GoldCrafter.Mode.WAIT_FOR_GOLD) foot = "Next order check in " + Math.max(0, (GoldCrafter.waitUntil - now) / 1000) + "s";
        m.foot = foot;
        m.counters = "Made " + count(Service.crafted(c)) + " • Listed " + (Service.listedTotal + (run ? GoldCrafter.sold : 0))
            + " • Orders " + (Service.ordersTotal + (run ? GoldCrafter.ordersPlaced : 0));
        return m;
    }
}
