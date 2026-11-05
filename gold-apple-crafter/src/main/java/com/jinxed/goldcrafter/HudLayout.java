package com.jinxed.goldcrafter;

/**
 * Lays out and draws the HUD panel from a {@link Model} through a {@link Painter}.
 * No Minecraft types in here, so the exact same layout can be rendered outside the game for a preview.
 */
final class HudLayout {
    private HudLayout() {}

    /** The few drawing calls the panel needs (the game passes a DrawContext adapter). */
    interface Painter {
        void fill(int x1, int y1, int x2, int y2, int argb);
        /** Text with a drop shadow, top-left at x,y. */
        void text(String s, int x, int y, int argb);
        int width(String s);
        String trim(String s, int maxWidth);
        void push(float tx, float ty, float scale);
        void pop();
    }

    /** Everything the panel shows, already worked out. Money values < 0 that can be "unknown" use UNKNOWN. */
    static final class Model {
        String session = "", activity = "", runTimer = "", since = "", rateWindow = "";
        boolean running;
        long profit, rate, balStart = UNKNOWN, balNow = UNKNOWN;
        final long[] last = new long[6];
        long est1, est6, est24;
        String pace = "";
        long netWorth = UNKNOWN, bal = UNKNOWN, orders = UNKNOWN, listed = UNKNOWN, inventory;
        /** Shown instead of the net worth while /bal hasn't been read ("checking /bal..."). */
        String worthNote = "needs /bal";
        int ordersActive, listedStacks;
        String tops = "", bids = "", maxLine = "", marginLine = "", stackLine = "";
        String inv1 = "", inv2 = "", inv3 = "";
        String foot = "", counters = "";
    }

    static final long UNKNOWN = Long.MIN_VALUE;
    static final String[] LAST_NAMES = {"1m", "2m", "5m", "10m", "30m", "1h"};

    static final int BG = 0xD0121722, CARD = 0xE01C2333, WHITE = 0xFFFFFFFF, DIM = 0xFF8F99B0;
    static final int ORANGE = 0xFFFF9A2E, PINK = 0xFFFF4FA3, BLUE = 0xFF3FA2FF, GREEN = 0xFF9BE15D, YELLOW = 0xFFFFD43B, RED = 0xFFFF5A4F, GOLD = 0xFFFFC83D;
    static final int W = 216;
    static final int HEAD = 28, HERO = 58, LAST = 37, EST = 37, WORTH = 37, MARKET = 59, INV = 37, FOOT = 22, GAP = 4;

    /** The panel is two blocks (so the server's scoreboard can show between them): stats on top, market/inventory below. */
    static int topHeight() { return HEAD + HERO + LAST + EST + WORTH + GAP * 4; }
    static int bottomHeight() { return 4 + MARKET + INV + FOOT + GAP * 2; }
    static int height() { return topHeight() + GAP + bottomHeight(); }

    // ------------------------------------------------------------------ formatting

    /** 1234567 -> "$1.23M" (3 significant digits, K/M/B); negatives get a minus sign; UNKNOWN -> "-". */
    static String money(long v) {
        if (v == UNKNOWN) return "-";
        String sign = v < 0 ? "-" : "";
        double a = Math.abs((double) v);
        if (a >= 1e9) return sign + "$" + sig(a / 1e9) + "B";
        if (a >= 1e6) return sign + "$" + sig(a / 1e6) + "M";
        if (a >= 1e3) return sign + "$" + sig(a / 1e3) + "K";
        return sign + "$" + Math.round(a);
    }

    static String sig(double x) { return x < 10 ? String.format(java.util.Locale.ROOT, "%.2f", x) : x < 100 ? String.format(java.util.Locale.ROOT, "%.1f", x) : String.format(java.util.Locale.ROOT, "%.0f", x); }
    static String signed(long v) { return v == UNKNOWN ? "-" : (v > 0 ? "+" : "") + money(v); }
    static int tone(long v) { return v == UNKNOWN || v == 0 ? DIM : v > 0 ? GREEN : RED; }

    /** 948 -> "948", 1234 -> "1.2K", 3400000 -> "3.40M". */
    static String count(long v) {
        if (v >= 1_000_000) return String.format(java.util.Locale.ROOT, "%.2fM", v / 1e6);
        if (v >= 1_000) return String.format(java.util.Locale.ROOT, "%.1fK", v / 1e3);
        return String.valueOf(v);
    }

    // ------------------------------------------------------------------ drawing

    /** Both blocks stacked (used for previews and when there is no scoreboard). */
    static void draw(Painter p, Model m) {
        drawTop(p, m);
        p.push(0, topHeight() + GAP, 1f);
        drawBottom(p, m);
        p.pop();
    }

    static void drawTop(Painter p, Model m) {
        p.fill(0, 0, W, topHeight(), BG);
        int[] strip = {ORANGE, PINK, BLUE, GREEN, YELLOW};
        for (int i = 0; i < strip.length; i++) p.fill(i * W / 5, 0, (i + 1) * W / 5, 2, strip[i]);

        // header: name + session timer; what it's doing + run timer
        p.text("GOLD CRAFTER", 6, 6, GOLD);
        right(p, "Session " + m.session, W - 6, 6, WHITE);
        String run = m.running ? "Run " + m.runTimer : "";
        p.text(p.trim(m.activity + (m.running ? "" : " • stopped"), W - 16 - p.width(run)), 6, 17, m.running ? GREEN : DIM);
        if (m.running) right(p, run, W - 6, 17, DIM);
        int y = HEAD;

        // hero: estimated profit (big), average per hour, balance start / now / net
        card(p, y, HERO, GREEN);
        p.text("PROFIT (EST.)", 9, y + 4, DIM);
        right(p, "since " + m.since, W - 7, y + 4, DIM);
        p.push(9, y + 14, 2f);
        p.text(money(m.profit), 0, 0, m.profit >= 0 ? GREEN : RED);
        p.pop();
        right(p, money(m.rate) + "/hr", W - 7, y + 15, ORANGE);
        right(p, "avg, last " + m.rateWindow, W - 7, y + 25, DIM);
        int cw = (W - 14) / 3;
        long net = m.balNow != UNKNOWN && m.balStart != UNKNOWN ? m.balNow - m.balStart : UNKNOWN;
        stacked(p, 7, y + 36, "Start", money(m.balStart), WHITE);
        stacked(p, 7 + cw, y + 36, "Now", money(m.balNow), YELLOW);
        stacked(p, 7 + 2 * cw, y + 36, "Net", signed(net), tone(net));
        y += HERO + GAP;

        // earned in the last 1m / 2m / 5m / 10m / 30m / 1h
        card(p, y, LAST, BLUE);
        p.text("LAST", 9, y + 3, DIM);
        right(p, "est. profit made", W - 7, y + 3, DIM);
        dividers(p, cw, y + 13, y + 34);
        for (int i = 0; i < 6; i++) cell(p, 7 + (i % 3) * cw, y + 14 + (i / 3) * 11, cw, LAST_NAMES[i], money(m.last[i]), tone(m.last[i]));
        y += LAST + GAP;

        // estimates at the pace of the last 15 minutes
        card(p, y, EST, ORANGE);
        p.text("ESTIMATE", 9, y + 3, DIM);
        right(p, "pace of last " + m.rateWindow, W - 7, y + 3, DIM);
        dividers(p, cw, y + 13, y + 23);
        cell(p, 7, y + 14, cw, "1h", money(m.est1), tone(m.est1));
        cell(p, 7 + cw, y + 14, cw, "6h", money(m.est6), tone(m.est6));
        cell(p, 7 + 2 * cw, y + 14, cw, "24h", money(m.est24), tone(m.est24));
        p.text(p.trim(m.pace, W - 16), 9, y + 25, DIM);
        y += EST + GAP;

        // net worth = balance + money in buy orders (real money); unsold AH listings and inventory shown separately
        card(p, y, WORTH, GOLD);
        p.text("NET WORTH", 9, y + 3, DIM);
        right(p, m.netWorth == UNKNOWN ? m.worthNote : money(m.netWorth), W - 7, y + 3, m.netWorth == UNKNOWN ? DIM : GOLD);
        int cw2 = (W - 14) / 2;
        cell(p, 7, y + 14, cw2, "Balance", money(m.bal), YELLOW);
        cell(p, 7 + cw2, y + 14, cw2, "Orders (" + m.ordersActive + ")", money(m.orders), WHITE);
        cell(p, 7, y + 25, cw2, "Listed (" + m.listedStacks + ")", money(m.listed), DIM);
        cell(p, 7 + cw2, y + 25, cw2, "Unsold items", money(m.inventory), DIM);
    }

    static void drawBottom(Painter p, Model m) {
        p.fill(0, 0, W, bottomHeight(), BG);
        int y = 4;

        // market: top orders, our bids, max bid / cost, both margins and the better channel
        card(p, y, MARKET, PINK);
        p.text(p.trim(m.tops, W - 16), 9, y + 4, WHITE);
        p.text(p.trim(m.bids, W - 16), 9, y + 15, DIM);
        p.text(p.trim(m.maxLine, W - 16), 9, y + 26, DIM);
        p.text(p.trim(m.marginLine, W - 16), 9, y + 37, GREEN);
        p.text(p.trim(m.stackLine, W - 16), 9, y + 48, DIM);
        y += MARKET + GAP;

        // inventory
        card(p, y, INV, BLUE);
        p.text(p.trim(m.inv1, W - 16), 9, y + 4, BLUE);
        p.text(p.trim(m.inv2, W - 16), 9, y + 15, PINK);
        p.text(p.trim(m.inv3, W - 16), 9, y + 26, DIM);
        y += INV + GAP;

        // footer: latest message / next check, counters
        p.text(p.trim(m.foot, W - 12), 6, y, YELLOW);
        p.text(p.trim(m.counters, W - 12), 6, y + 11, DIM);
    }

    /** Thin lines between the three columns of a grid. */
    static void dividers(Painter p, int cw, int y1, int y2) {
        for (int i = 1; i < 3; i++) p.fill(7 + i * cw - 1, y1, 7 + i * cw, y2, 0x40FFFFFF);
    }

    static void right(Painter p, String text, int rightX, int y, int color) { p.text(text, rightX - p.width(text), y, color); }

    /** "label ......... value" in one line: label dim on the left, value right-aligned in the cell. */
    static void cell(Painter p, int x, int y, int w, String label, String value, int color) {
        p.text(label, x + 2, y, DIM);
        String v = p.trim(value, Math.max(10, w - 8 - p.width(label)));
        p.text(v, x + w - 4 - p.width(v), y, color);
    }

    /** Label above, value below. */
    static void stacked(Painter p, int x, int y, String label, String value, int color) {
        p.text(label, x + 2, y, DIM);
        p.text(value, x + 2, y + 10, color);
    }

    static void card(Painter p, int y, int h, int accent) {
        p.fill(3, y, W - 3, y + h, CARD);
        p.fill(3, y, 5, y + h, accent);
    }
}
