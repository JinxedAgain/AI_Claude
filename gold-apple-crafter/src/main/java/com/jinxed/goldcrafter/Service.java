package com.jinxed.goldcrafter;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.DisconnectedScreen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.ingame.CraftingScreen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.ScoreboardDisplaySlot;
import net.minecraft.scoreboard.ScoreboardEntry;
import net.minecraft.scoreboard.ScoreboardObjective;
import net.minecraft.scoreboard.Team;

import java.nio.file.Files;
import java.nio.file.Path;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** "Service" side of the mod: session stats, balance tracking, auto-rejoin/resume and remote-control actions. */
final class Service {
    private Service() {}

    // ---------------------------------------------------------------- session stats
    static long sessionStart = System.currentTimeMillis();
    static int craftedTotal, listedTotal, ordersTotal, cancelsTotal, rejoins;
    static long balanceStart = -1, balanceNow = -1, balanceAt;
    static final Deque<String> log = new ArrayDeque<>();
    static volatile String statusJson = "{}";

    static void log(String msg) {
        synchronized (log) {
            log.addFirst(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + "  " + msg);
            while (log.size() > 40) log.removeLast();
        }
    }

    static String lastLog() { synchronized (log) { return log.isEmpty() ? "" : log.peekFirst().substring(10); } }

    /** Items made during the current run (inventory gain plus what was listed or sold). */
    static int runCrafted(MinecraftClient c) {
        if (!GoldCrafter.running || GoldCrafter.priceOnly || c.player == null) return 0;
        return Math.max(0, GoldCrafter.invCount(c, Product.product) - GoldCrafter.goldenAtStart + GoldCrafter.sold * Product.stack() + GoldCrafter.shopSold);
    }

    static int crafted(MinecraftClient c) { return craftedTotal + runCrafted(c); }

    /** Called when a run ends so its numbers stay in the session totals. */
    static void runEnded(int made, int listed, int orders) { craftedTotal += made; listedTotal += listed; ordersTotal += orders; }

    static double hours() { return Math.max(1 / 60.0, (System.currentTimeMillis() - sessionStart) / 3_600_000.0); }

    /** 3725000 ms -> "1h 02m 05s". */
    static String duration(long ms) {
        long t = Math.max(0, ms / 1000), h = t / 3600, m = t / 60 % 60, sec = t % 60;
        return h > 0 ? String.format("%dh %02dm %02ds", h, m, sec) : m > 0 ? String.format("%dm %02ds", m, sec) : sec + "s";
    }

    // ---------------------------------------------------------------- earnings (estimated profit of what gets crafted)
    /** One rise in the crafted count: when, how many items, and the profit they carry at that moment's prices. */
    record Gain(long at, int items, double profit) {}
    static final Deque<Gain> gains = new ArrayDeque<>();
    /** Highest crafted count seen (items briefly in the Sell chest must not count twice when they come back). */
    static int craftedHigh;
    static double profitTotal;
    static final long[] WINDOWS = {60_000L, 120_000L, 300_000L, 600_000L, 1_800_000L, 3_600_000L};
    static final String[] WINDOW_NAMES = {"1m", "2m", "5m", "10m", "30m", "1h"};
    /** The hourly estimate uses the last 15 minutes (or the whole session while it is younger). */
    static final long RATE_WINDOW = 15 * 60_000L;

    /** Best price one item sells for now: the higher of the AH market and /sell (only /sell while the AH is full). */
    static double sellEachNow() {
        Settings s = GoldCrafter.settings;
        double ah = s.sellPerApple(), shop = s.lastShopPayEach;
        if (System.currentTimeMillis() - GoldCrafter.ahFullAt < 30 * 60_000L && shop > 0) return shop;
        return Math.max(ah, shop);
    }

    /** Estimated profit per item: best sell price minus what one costs to make (ingredients at your cost basis). */
    static double profitEach() {
        try { Settings s = GoldCrafter.settings; return sellEachNow() - s.costPerApple(s.costBasis()); } catch (Exception e) { return 0; }
    }

    static void trackEarnings(MinecraftClient c, long now) {
        int cur = crafted(c);
        if (cur > craftedHigh) {
            int d = cur - craftedHigh; craftedHigh = cur;
            double p = d * profitEach();
            gains.addLast(new Gain(now, d, p)); profitTotal += p;
            SessionStats ss = stats.current;
            stats.profit += p; stats.items += d; ss.profit += p; ss.items += d;
            double hour = profitIn(3_600_000L, now);
            if (hour > stats.bestHour) { stats.bestHour = hour; stats.bestHourAt = now; }
            if (hour > ss.bestHour) { ss.bestHour = hour; ss.bestHourAt = now; }
            statsDirty = true;
        }
        while (!gains.isEmpty() && now - gains.peekFirst().at() > WINDOWS[WINDOWS.length - 1] + 60_000) gains.removeFirst();
    }

    static double profitIn(long windowMs, long now) { double p = 0; for (Gain g : gains) if (now - g.at() <= windowMs) p += g.profit(); return p; }
    static int itemsIn(long windowMs, long now) { int n = 0; for (Gain g : gains) if (now - g.at() <= windowMs) n += g.items(); return n; }
    static long rateSpan(long now) { return Math.max(60_000, Math.min(RATE_WINDOW, now - sessionStart)); }
    /** Estimated profit per hour at the pace of the last 15 minutes. */
    static double ratePerHour(long now) { long span = rateSpan(now); return profitIn(span, now) * 3_600_000.0 / span; }

    // ---------------------------------------------------------------- net worth: /bal + money in orders + AH listings + inventory
    /** Money still reserved in our active buy orders (refundable), from the last Your Orders read. -1 = not seen yet. */
    static long ordersReserved = -1, ordersAt;
    static int ordersActive;
    /** Our AH listings at their list prices, from the last Your Items read (plus listings made since). -1 = not seen yet. */
    static long listedValue = -1, listedAt;
    static int listedStacksNow;
    /** Money moved since the last /bal reading (orders placed/cancelled, /sell) - display only, never used for spending. */
    static long balanceDrift;
    /** This session: value listed on the AH, AH sales seen in chat, /sell income. */
    static long listedSessionValue, ahSoldValue, shopRevenue;
    static int listedSessionCount, ahSoldCount, shopSoldItems;

    static void noteOrders(GenericContainerScreenHandler g) {
        long reserved = 0; int active = 0;
        int end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
        for (int i = 0; i < end; i++) {
            ItemStack st = g.getSlot(i).getStack();
            if (st.isEmpty() || GoldCrafter.lorePrice(st, "each") == null || GoldCrafter.completedOrder(st)) continue;
            active++; reserved += GoldCrafter.reservedIn(st);
        }
        ordersReserved = reserved; ordersActive = active; ordersAt = System.currentTimeMillis();
        GoldCrafter.noteDelivered(g);
    }

    static void noteOrderPlaced(long total) { ordersReserved = Math.max(0, ordersReserved) + total; ordersActive++; balanceDrift -= total; balanceSoon(3_000); }
    static void noteOrderCancelled(long refund) { if (ordersReserved > 0) ordersReserved = Math.max(0, ordersReserved - refund); ordersActive = Math.max(0, ordersActive - 1); balanceDrift += refund; balanceSoon(3_000); expectMoney("Order cancelled - refund", refund, false); }
    static void noteListed(long price) { listedValue = Math.max(0, listedValue) + price; listedStacksNow++; listedSessionValue += price; listedSessionCount++; }
    /** Every sale (AH listing bought, or a /sell) - the dashboard plays a sound when it goes up. */
    static long saleSeq;
    static void noteShopSale(int items, long payEach) { long v = items * Math.max(0, payEach); saleSeq++; shopRevenue += v; shopSoldItems += items; balanceDrift += v; balanceSoon(3_000); expectMoney("Sold " + items + " " + Product.name() + " with /sell", v, true); }

    // ---------------------------------------------------------------- live balance from the server scoreboard
    /** Lines in the sidebar scoreboard (the HUD leaves room for it), and the balance read from it. */
    static int sidebarLines;
    static long scoreBalance = -1, scoreBalanceAt;
    static final List<String> sidebarText = new ArrayList<>();

    static void readScoreboard(MinecraftClient c) {
        sidebarLines = 0;
        if (c.world == null) return;
        Scoreboard sb = c.world.getScoreboard();
        ScoreboardObjective obj = sb.getObjectiveForSlot(ScoreboardDisplaySlot.SIDEBAR);
        sidebarText.clear();
        if (obj == null) return;
        // Same order as the sidebar on screen (highest score first).
        List<ScoreboardEntry> entries = new ArrayList<>(sb.getScoreboardEntries(obj));
        entries.removeIf(ScoreboardEntry::hidden);
        entries.sort(java.util.Comparator.comparingInt(ScoreboardEntry::value).reversed().thenComparing(ScoreboardEntry::owner, String.CASE_INSENSITIVE_ORDER));
        long[] money = null;
        // Lines that are just an icon and an amount (DonutSMP: "<$ icon> 637M", "<shard icon> 1.3K", ...), keyed "icon#n".
        Map<String, long[]> iconLines = new LinkedHashMap<>();
        Map<String, Integer> seen = new java.util.HashMap<>();
        for (ScoreboardEntry e : entries) {
            String line = Team.decorateName(sb.getScoreHolderTeam(e.owner()), e.name()).getString();
            sidebarText.add(line);
            long v = Settings.sidebarMoney(line);
            if (v >= 0 && money == null) { long[] r = Settings.shownRange(Settings.plain(line)); money = r != null ? r : new long[]{v, v}; }
            long[] amt = Settings.iconAmount(line);
            if (amt != null) {
                String p = Settings.iconPrefix(line);
                int n = seen.merge(p, 1, Integer::sum) - 1;
                iconLines.put(p + "#" + n, amt);
                if (money == null && Settings.plain(line).contains("$")) money = amt; // a real "$" in front of the amount
            }
        }
        sidebarLines = Math.min(15, sidebarText.size());
        Settings s = GoldCrafter.settings;
        long now = System.currentTimeMillis();
        scoreByIcon = false;
        if (money == null && s != null && !iconLines.isEmpty()) { money = learnedMoneyLine(s, iconLines, now); scoreByIcon = money != null; }
        if (money != null) {
            if (scoreBalance >= 0 && money[0] > scoreBalance && now - scoreBalanceAt < 60_000) moneyUp(money[0] - scoreBalance);
            scoreBalance = money[0]; scoreBalanceHigh = money[1]; scoreBalanceAt = now;
            if (balanceStart < 0) { balanceStart = balanceEstimate(); log("Balance (scoreboard): $" + Settings.fmt(balanceStart) + "."); }
        }
    }

    /** Top of the amount the scoreboard shows ("637M" = 637,000,000 - 637,999,999). */
    static long scoreBalanceHigh = -1;
    /** The balance comes from a learned icon line (still re-checked against a periodic /bal). */
    static boolean scoreByIcon;
    /** The /bal reading last compared with the scoreboard. */
    static long scoreCheckedBalAt;

    /**
     * The server shows money as "<icon> 637M" with no word "money". The line is found by matching a fresh /bal to it,
     * remembered (config: scoreboardMoneyKey), and dropped again if a later /bal doesn't match it.
     */
    static long[] learnedMoneyLine(Settings s, Map<String, long[]> iconLines, long now) {
        boolean freshBal = balanceNow >= 0 && now - balanceAt < 120_000;
        long expected = balanceNow + balanceDrift;
        String key = s.scoreboardMoneyKey;
        if (!key.isEmpty()) {
            long[] r = iconLines.get(key);
            if (r != null && freshBal && balanceAt > scoreCheckedBalAt) {
                scoreCheckedBalAt = balanceAt;
                if (!near(r, expected)) {
                    log("Scoreboard money line no longer matches /bal ($" + Settings.fmt(balanceNow) + ") - looking for it again.");
                    s.scoreboardMoneyKey = ""; s.save(); return null;
                }
            }
            return r;
        }
        if (!freshBal) return null;
        String match = null;
        for (Map.Entry<String, long[]> e : iconLines.entrySet()) {
            if (!near(e.getValue(), expected)) continue;
            if (match != null) return null; // two lines fit: don't guess
            match = e.getKey();
        }
        if (match == null) return null;
        s.scoreboardMoneyKey = match; s.save(); scoreCheckedBalAt = balanceAt;
        log("Found your money on the scoreboard - balance now updates live.");
        return iconLines.get(match);
    }

    /** The amount shown covers `v` (with 1% slack for money that moved since /bal). Tiny amounts never count. */
    static boolean near(long[] r, long v) {
        if (v < 1000) return false;
        long slack = Math.max(1000, v / 100);
        return v >= r[0] - slack && v <= r[1] + slack;
    }

    static boolean scoreFresh() { return scoreBalance >= 0 && System.currentTimeMillis() - scoreBalanceAt < 5_000; }

    // ---------------------------------------------------------------- money events (the dashboard animates them)
    record MoneyEvent(long id, long at, long amount, String what) {}
    static final Deque<MoneyEvent> moneyEvents = new ArrayDeque<>();
    static long nextMoneyId = 1;
    /** A sale/refund seen in chat or in a menu, waiting for the scoreboard balance to go up (so it's only shown once it's real). */
    static String expectWhat; static long expectAt;

    static void addMoneyEvent(long amount, String what) {
        if (amount <= 0) return;
        moneyEvents.addLast(new MoneyEvent(nextMoneyId++, System.currentTimeMillis(), amount, what));
        while (moneyEvents.size() > 20) moneyEvents.removeFirst();
        log("+$" + Settings.fmt(amount) + " " + what);
    }

    /** Money is on its way. With a live scoreboard balance the event waits until the balance really goes up. */
    static void expectMoney(String what, long amount, boolean income) {
        if (scoreFresh()) { expectWhat = what; expectAt = System.currentTimeMillis(); return; }
        if (income) addMoneyEvent(amount, what);
    }

    /** The scoreboard balance went up by `delta`. */
    static void moneyUp(long delta) {
        boolean explained = expectWhat != null && System.currentTimeMillis() - expectAt < 20_000;
        if (explained && expectWhat.startsWith("Order cancelled")) { expectWhat = null; return; } // a refund isn't earnings
        addMoneyEvent(delta, explained ? expectWhat : "Balance went up");
        expectWhat = null;
    }

    /** Inventory at market value: product at the best sell price, ingredients at what they cost you. */
    static long inventoryValue(MinecraftClient c) {
        if (c.player == null) return 0;
        Settings s = GoldCrafter.settings;
        double v = 0;
        try {
            v += GoldCrafter.invCount(c, Product.product) * sellEachNow();
            Product.Need primary = Product.primary();
            for (Product.Need n : Product.needs) {
                double perUnit;
                if (n == primary) perUnit = (double) s.costBasis() / n.ratio(); // cost basis is per bought item (Block of Gold = 9 ingots)
                else if (Product.classic() && n.ingredient() == Items.APPLE) perUnit = s.apple();
                else { Long last = s.lastOtherPrices.get(Product.id(n.buy())); perUnit = last == null ? 0 : (double) last / n.ratio(); }
                v += Product.units(c, n) * perUnit;
            }
        } catch (Exception ignored) {}
        return Math.round(v);
    }

    /** Balance for display: the live scoreboard value when the server shows one, else the last /bal plus known moves. */
    static long balanceEstimate() {
        long known = balanceNow < 0 ? -1 : balanceNow + balanceDrift;
        if (!scoreFresh()) return known;
        // The scoreboard is live but rounded ("637M"): keep the exact /bal-based figure while it still fits what's shown.
        if (known >= scoreBalance && known <= scoreBalanceHigh) return known;
        return scoreBalance;
    }

    /** Real money: balance + what's still reserved in your buy orders (unsold listings and items not included). */
    static long cashWorth() { long b = balanceEstimate(); return b < 0 ? -1 : b + Math.max(0, ordersReserved); }

    /** Total net worth, or -1 until /bal has been read. */
    static long netWorth(MinecraftClient c) {
        long bal = balanceEstimate();
        if (bal < 0) return -1;
        return bal + Math.max(0, ordersReserved) + Math.max(0, listedValue) + inventoryValue(c);
    }

    // ---------------------------------------------------------------- all-time stats and price history (dashboard only)
    /** One game session's real results (profit is the same estimate as everywhere else; pace = per hour the bot ran). */
    static final class SessionStats { long startedAt, endedAt, items, runSeconds, bestHourAt; double profit, bestHour; }
    static final class AllTime {
        long since, items, runSeconds, bestHourAt, netWorthHigh = -1, netWorthHighAt;
        double profit, bestHour;
        SessionStats current = new SessionStats(), last;
    }
    static AllTime stats = new AllTime();
    static boolean statsDirty;
    static long lastSave, lastTickAt, runMsCarry, lastAhStack = -1;

    static Path statsFile() { return FabricLoader.getInstance().getConfigDir().resolve("goldcrafter-stats.json"); }
    static Path historyFile() { return FabricLoader.getInstance().getConfigDir().resolve("goldcrafter-history.json"); }

    /** At game start: the previous game's session becomes "last session", a new one starts. */
    static void loadStats() {
        long now = System.currentTimeMillis();
        try { Path f = statsFile(); if (Files.exists(f)) { AllTime a = Settings.GSON.fromJson(Files.readString(f), AllTime.class); if (a != null) stats = a; } } catch (Exception ignored) {}
        if (stats.since == 0) stats.since = now;
        SessionStats prev = stats.current;
        if (prev != null && (prev.runSeconds > 0 || prev.profit != 0)) stats.last = prev;
        stats.current = new SessionStats(); stats.current.startedAt = now;
        statsDirty = true;
        PriceHistory.load(historyFile());
    }

    static void saveAll() {
        lastSave = System.currentTimeMillis();
        if (statsDirty) {
            stats.current.endedAt = lastSave;
            try { Files.createDirectories(statsFile().getParent()); Files.writeString(statsFile(), Settings.GSON.toJson(stats)); statsDirty = false; } catch (Exception ignored) {}
        }
        if (PriceHistory.dirty) PriceHistory.save(historyFile());
    }

    static String resetAllTime() {
        long now = System.currentTimeMillis();
        stats = new AllTime(); stats.since = now; stats.current.startedAt = now; statsDirty = true;
        saveAll();
        log("All-time statistics reset.");
        return "All-time statistics reset.";
    }

    static Map<String, Object> sessionMap(SessionStats x) {
        if (x == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("startedAt", x.startedAt); m.put("endedAt", x.endedAt); m.put("profit", Math.round(x.profit)); m.put("items", x.items);
        m.put("runSeconds", x.runSeconds); m.put("avgPerHour", x.runSeconds >= 60 ? Math.round(x.profit * 3600 / x.runSeconds) : null);
        m.put("bestHour", Math.round(x.bestHour)); m.put("bestHourAt", x.bestHourAt);
        return m;
    }

    /** Price readings for the charts: the top order of a bought item. */
    static void recordOrderPrice(Item item, long price) {
        if (price <= 0) return;
        PriceHistory.record("order:" + Product.id(item), Product.name(item) + " - top buy order (each)", price, System.currentTimeMillis());
        recordMargins();
    }

    /** The cheapest /ah stack of the product. */
    static void recordStackPrice(long stack) {
        if (stack <= 0) return;
        lastAhStack = stack;
        PriceHistory.record("ah_stack:" + GoldCrafter.settings.productId, Product.name() + " - /ah per stack", stack, System.currentTimeMillis());
        recordMargins();
    }

    /** What /sell pays, per stack. */
    static void recordShopPrice(long payEach) {
        if (payEach <= 0) return;
        PriceHistory.record("sell_stack:" + GoldCrafter.settings.productId, Product.name() + " - /sell per stack", payEach * Product.stack(), System.currentTimeMillis());
        recordMargins();
    }

    /** Both margins at the prices just read (AH: the latest /ah stack price; /sell: the latest /sell price). */
    static void recordMargins() {
        Settings s = GoldCrafter.settings;
        long now = System.currentTimeMillis();
        try {
            double sellEach = lastAhStack > 0 ? lastAhStack / (double) Product.stack() : s.sellPerApple();
            PriceHistory.record("margin_ah:" + s.productId, "AH margin %", Math.round(s.marginAt(sellEach) * 1000) / 10.0, now);
            if (s.lastShopPayEach > 0) PriceHistory.record("margin_sell:" + s.productId, "/sell margin %", Math.round(s.marginAt(s.lastShopPayEach) * 1000) / 10.0, now);
        } catch (Exception ignored) {}
    }

    // ---------------------------------------------------------------- maintenance: disconnect, wait, reconnect
    static volatile long maintenanceSeenAt;
    static volatile String maintenanceLine;
    static long maintenanceRejoinAt;

    static void maintenanceDisconnect(MinecraftClient c) {
        Settings s = GoldCrafter.settings;
        boolean wasRunning = GoldCrafter.running && !GoldCrafter.priceOnly;
        if (GoldCrafter.running) GoldCrafter.stop(c, "Maintenance - disconnecting for " + s.maintenanceWaitMinutes + " min.");
        resumePending = wasRunning && s.autoResume;
        maintenanceRejoinAt = System.currentTimeMillis() + s.maintenanceWaitMinutes * 60_000L;
        log("Maintenance message" + (maintenanceLine != null ? " (\"" + maintenanceLine + "\")" : "") + " - disconnected, reconnecting at "
            + LocalTime.now().plusMinutes(s.maintenanceWaitMinutes).format(DateTimeFormatter.ofPattern("HH:mm")) + (resumePending ? " and resuming." : "."));
        connection = "maintenance";
        c.disconnect(ClientWorld.QUITTING_MULTIPLAYER_TEXT);
    }

    /** Start the session statistics over (only while stopped). */
    static String resetSession(MinecraftClient c) {
        if (GoldCrafter.running) return "Stop the run first, then reset the session.";
        sessionStart = System.currentTimeMillis();
        if (stats.current.runSeconds > 0 || stats.current.profit != 0) stats.last = stats.current;
        stats.current = new SessionStats(); stats.current.startedAt = sessionStart; statsDirty = true;
        craftedTotal = listedTotal = ordersTotal = cancelsTotal = rejoins = 0;
        craftedHigh = 0; gains.clear(); profitTotal = 0;
        listedSessionValue = ahSoldValue = shopRevenue = 0; listedSessionCount = ahSoldCount = shopSoldItems = 0;
        balanceStart = balanceEstimate();
        log("Session statistics reset.");
        return "Session reset.";
    }

    // ---------------------------------------------------------------- balance (/bal)
    static long nextBalanceCheck;
    /** When the request behind the current reading was sent (order maths use it to know which refunds it already includes). */
    static long balanceReadingAskedAt;
    /** /bal requests in a row that got no readable reply, and the last $ line seen meanwhile (shown in the log). */
    static int balanceMisses;
    static boolean balanceMissNoted;
    static String balanceOddLine;
    static long joinedAt;

    /** Read /bal again soon (money just moved). Never earlier than `delayMs` from now. */
    static void balanceSoon(long delayMs) {
        long at = System.currentTimeMillis() + delayMs;
        if (nextBalanceCheck == 0 || at < nextBalanceCheck) nextBalanceCheck = at;
    }

    static boolean balancePending() { return balanceRequestedAt > 0 && balanceAt < balanceRequestedAt && System.currentTimeMillis() - balanceRequestedAt < 10_000; }

    /** What the HUD/dashboard says when there is no balance yet. */
    static String balanceStatus() {
        if (balanceNow >= 0) return "ok";
        if (balancePending()) return "checking /bal...";
        if (balanceMisses > 0) return "couldn't read /bal (retrying)";
        return "waiting to check /bal";
    }

    static void onChat(String text) {
        String m = Settings.plain(text);
        if (GoldCrafter.settings.maintenanceDisconnect && Settings.isMaintenance(text)) { maintenanceLine = text.strip(); maintenanceSeenAt = System.currentTimeMillis(); }
        // Someone bought one of our listings (display only: lowers the listed value, counts the sale).
        if ((m.contains("bought your") || m.contains("purchased your")) && m.contains(Product.name().toLowerCase())) {
            long[] r = Settings.shownRange(text);
            if (r != null) { saleSeq++; ahSoldValue += r[0]; ahSoldCount++; balanceDrift += r[0]; if (listedValue > 0) listedValue = Math.max(0, listedValue - r[0]); listedStacksNow = Math.max(0, listedStacksNow - 1); expectMoney("Sold " + Product.name() + " on the AH", r[0], true); }
        }
        // Only the server's own /bal reply ("You have $ 189,170,345"), and only right after we asked:
        // a player typing "my balance is $5b" in chat must never change what the mod thinks you can spend.
        if (System.currentTimeMillis() - balanceRequestedAt > 10_000 || balanceAt >= balanceRequestedAt) return;
        long v = Settings.balanceFrom(text);
        if (v >= 0) {
            balanceNow = v; balanceAt = System.currentTimeMillis(); balanceDrift = 0; balanceReadingAskedAt = balanceRequestedAt;
            if (balanceStart < 0) { balanceStart = balanceNow; log("Balance: $" + Settings.fmt(balanceNow) + "."); }
            balanceMisses = 0; balanceOddLine = null;
        } else if (Settings.plain(text).contains("$")) balanceOddLine = text.strip();
    }

    static long balanceRequestedAt;

    static void checkBalance(MinecraftClient c) {
        balanceRequestedAt = System.currentTimeMillis(); balanceMissNoted = false;
        if (c.getNetworkHandler() != null) c.getNetworkHandler().sendChatCommand("bal");
        nextBalanceCheck = System.currentTimeMillis() + GoldCrafter.settings.balanceCheckSeconds * 1000L;
    }

    // ---------------------------------------------------------------- table position (for remote start / resume)
    static void rememberTable(BlockPos pos) {
        Settings s = GoldCrafter.settings;
        s.tableX = pos.getX(); s.tableY = pos.getY(); s.tableZ = pos.getZ(); s.tableSet = true; s.save();
    }

    static BlockHitResult savedTable(MinecraftClient c) {
        Settings s = GoldCrafter.settings;
        if (!s.tableSet || c.world == null || c.player == null) return null;
        BlockPos pos = new BlockPos(s.tableX, s.tableY, s.tableZ);
        if (!c.world.getBlockState(pos).isOf(Blocks.CRAFTING_TABLE)) return null;
        if (c.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos)) > 4.5 * 4.5) return null;
        return new BlockHitResult(Vec3d.ofCenter(pos), Direction.UP, pos, false);
    }

    static long pendingStartUntil;

    /** Open the remembered crafting table and start a run once it opens. */
    static String startAtTable(MinecraftClient c) {
        if (GoldCrafter.running) return "Already running.";
        if (c.player == null || c.interactionManager == null) return "Not in a world.";
        if (c.currentScreen instanceof CraftingScreen) { GoldCrafter.start(c); return "Started."; }
        BlockHitResult hit = savedTable(c);
        if (hit == null) return "Crafting table not remembered or out of reach - start once in-game with F7 at the table.";
        if (c.currentScreen != null) { c.player.closeHandledScreen(); c.setScreen(null); }
        c.interactionManager.interactBlock(c.player, Hand.MAIN_HAND, hit);
        pendingStartUntil = System.currentTimeMillis() + 5000;
        return "Opening the crafting table...";
    }

    // ---------------------------------------------------------------- auto rejoin / resume
    static String lastServerName, lastServerAddress;
    static boolean resumePending;
    static long nextRejoin, resumeAt;
    static int rejoinAttempts;
    static String connection = "offline";

    static void init() {
        loadStats();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> saveAll());
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(() -> {
            maintenanceRejoinAt = 0; maintenanceSeenAt = 0;
            ServerInfo info = client.getCurrentServerEntry();
            if (info != null) { lastServerName = info.name; lastServerAddress = info.address; }
            connection = "online";
            joinedAt = System.currentTimeMillis(); nextBalanceCheck = joinedAt + 8_000; // read /bal once you're in
            if (rejoinAttempts > 0) { rejoins++; log("Rejoined " + lastServerAddress + "."); }
            rejoinAttempts = 0; nextRejoin = 0;
            if (resumePending) resumeAt = System.currentTimeMillis() + 15_000;
            productCheckAt = System.currentTimeMillis() + 5_000; // recipe book arrives just after joining
        }));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            connection = "disconnected";
            if (GoldCrafter.running) {
                resumePending = GoldCrafter.settings.autoResume;
                GoldCrafter.stop(client, "Disconnected.");
            }
            log("Disconnected from the server.");
        }));
    }

    /** Runs every client tick, in or out of a world. */
    static void tick(MinecraftClient c) {
        long now = System.currentTimeMillis();
        Settings s = GoldCrafter.settings;
        // Start once a remotely/automatically opened crafting table is up.
        if (pendingStartUntil > 0) {
            if (c.currentScreen instanceof CraftingScreen) { pendingStartUntil = 0; GoldCrafter.start(c); }
            else if (now > pendingStartUntil) { pendingStartUntil = 0; log("The crafting table didn't open."); }
        }
        // Set up the configured product once the recipe book has synced.
        if (productCheckAt > 0 && now >= productCheckAt && c.world != null && !GoldCrafter.running) { productCheckAt = 0; Planner.restoreProduct(c); }
        // Resume after a rejoin.
        if (resumePending && c.world != null && resumeAt > 0 && now >= resumeAt) {
            resumePending = false; resumeAt = 0;
            log("Resuming after rejoin: " + startAtTable(c));
        }
        // Maintenance in chat: disconnect now, reconnect after the wait.
        if (maintenanceSeenAt > 0) { maintenanceSeenAt = 0; if (s.maintenanceDisconnect && c.world != null) { maintenanceDisconnect(c); return; } }
        if (maintenanceRejoinAt > 0 && c.world == null) {
            long left = maintenanceRejoinAt - now;
            connection = "maintenance - reconnecting in " + Math.max(0, left / 60_000) + ":" + String.format("%02d", Math.max(0, left / 1000 % 60));
            if (left <= 0 && lastServerAddress != null && !(c.currentScreen instanceof ConnectScreen)) { maintenanceRejoinAt = 0; log("Maintenance wait over - reconnecting."); rejoinNow(c); }
        }
        // Rejoin only after a kick / lost connection (the Disconnected screen), never after quitting yourself.
        else if (s.autoRejoin && c.world == null && lastServerAddress != null && c.currentScreen instanceof DisconnectedScreen dis) {
            if (nextRejoin == 0) {
                // Kicked because of maintenance: wait the maintenance time instead of the normal rejoin delay.
                boolean maint = s.maintenanceDisconnect && Settings.isMaintenance(dis.getNarratedTitle().getString());
                long wait = maint ? s.maintenanceWaitMinutes * 60L : s.rejoinDelaySeconds;
                nextRejoin = now + wait * 1000L;
                connection = (maint ? "maintenance kick - rejoining in " : "rejoining in ") + (maint ? s.maintenanceWaitMinutes + " min" : wait + "s");
                if (maint) log("Kicked for maintenance - rejoining in " + s.maintenanceWaitMinutes + " min.");
            } else if (now >= nextRejoin) rejoinNow(c);
        }
        if (c.world == null && maintenanceRejoinAt == 0 && !(c.currentScreen instanceof DisconnectedScreen) && !"offline".equals(connection) && !connection.startsWith("rejoin")) connection = "offline";
        // Time the bot really ran (for the actual average pace), and saving stats/history every 30 s.
        if (lastTickAt > 0 && GoldCrafter.running && !GoldCrafter.priceOnly) {
            runMsCarry += Math.min(1000, now - lastTickAt);
            if (runMsCarry >= 1000) { long sec = runMsCarry / 1000; runMsCarry %= 1000; stats.runSeconds += sec; stats.current.runSeconds += sec; statsDirty = true; }
        }
        lastTickAt = now;
        if ((statsDirty || PriceHistory.dirty) && now - lastSave > 30_000) saveAll();
        balanceTick(c, s, now);
        trackEarnings(c, now);
        readScoreboard(c);
        // Snapshot for the web dashboard (built on the game thread, read by the web thread).
        if ((now / 1000) != lastSnapshot) { lastSnapshot = now / 1000; statusJson = Settings.GSON.toJson(snapshot(c)); }
    }

    static long lastSnapshot, productCheckAt;

    /**
     * /bal: first read a few seconds after joining (and when a run starts), then every balanceCheckSeconds, and soon after
     * money moves. A request with no readable reply is retried after 20 s, 40 s, ... (max 5 min). Never sent in the middle of
     * an order round: that round reads /bal itself, right before it decides how much it may spend.
     */
    static void balanceTick(MinecraftClient c, Settings s, long now) {
        if (c.world == null || c.player == null || c.getNetworkHandler() == null) return;
        if (joinedAt > 0 && now - joinedAt < 8_000) return; // let the server finish sending you in
        if (balanceRequestedAt > 0 && balanceAt < balanceRequestedAt && now - balanceRequestedAt >= 10_000 && !balanceMissNoted) {
            balanceMissNoted = true; balanceMisses++;
            nextBalanceCheck = now + Math.min(300_000L, 20_000L * balanceMisses);
            log("No readable /bal reply" + (balanceOddLine != null ? " (server said: \"" + balanceOddLine + "\")" : "") + " - trying again in " + Math.min(300, 20 * balanceMisses) + "s.");
        }
        if (balancePending()) return;
        if (scoreBalance >= 0 && now - scoreBalanceAt < 60_000 && !scoreByIcon) return; // the scoreboard shows your balance live: no /bal needed
        if (GoldCrafter.running && GoldCrafter.mode.ordinal() >= GoldCrafter.Mode.ORDER_AH_COMMAND.ordinal()
            && GoldCrafter.mode.ordinal() < GoldCrafter.Mode.WAIT_FOR_GOLD.ordinal()) return;
        boolean due = nextBalanceCheck == 0 || now >= nextBalanceCheck;
        if (!due) return;
        if (s.balanceCheckSeconds <= 0 && balanceNow >= 0 && nextBalanceCheck != 0) return; // periodic checks turned off
        checkBalance(c);
    }

    static void rejoinNow(MinecraftClient c) {
        if (lastServerAddress == null) return;
        rejoinAttempts++;
        long backoff = GoldCrafter.settings.rejoinDelaySeconds * 1000L * Math.min(16, 1L << Math.min(4, rejoinAttempts - 1));
        nextRejoin = System.currentTimeMillis() + backoff;
        connection = "rejoining (attempt " + rejoinAttempts + ")";
        log("Rejoining " + lastServerAddress + " (attempt " + rejoinAttempts + ").");
        ServerInfo info = new ServerInfo(lastServerName == null ? "Server" : lastServerName, lastServerAddress, ServerInfo.ServerType.OTHER);
        ConnectScreen.connect(new TitleScreen(), c, ServerAddress.parse(lastServerAddress), info, false, null);
    }

    // ---------------------------------------------------------------- status snapshot

    static Map<String, Object> snapshot(MinecraftClient c) {
        Settings s = GoldCrafter.settings;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("running", GoldCrafter.running);
        m.put("product", Product.name());
        m.put("productId", s.productId);
        m.put("recipe", Product.recipeText);
        m.put("planReport", Planner.report);
        m.put("planReady", Planner.proposal != null);
        long now = System.currentTimeMillis();
        m.put("mode", GoldCrafter.running ? GoldCrafter.mode.name() : "IDLE");
        m.put("activity", GoldCrafter.activity());
        m.put("ordering", GoldCrafter.running && GoldCrafter.mode.ordinal() >= GoldCrafter.Mode.ORDER_AH_COMMAND.ordinal()
            && GoldCrafter.mode.ordinal() < GoldCrafter.Mode.WAIT_FOR_GOLD.ordinal() ? Product.name(GoldCrafter.orderItem) : null);
        m.put("sessionSeconds", (now - sessionStart) / 1000);
        m.put("runSeconds", GoldCrafter.running ? (now - GoldCrafter.runStartedAt) / 1000 : 0);
        m.put("connection", connection);
        m.put("server", lastServerAddress);
        m.put("player", c.player == null ? null : c.player.getName().getString());
        if (c.player != null) {
            m.put("goldBlocks", GoldCrafter.invCount(c, Items.GOLD_BLOCK));
            m.put("goldIngots", GoldCrafter.invCount(c, Items.GOLD_INGOT));
            m.put("apples", GoldCrafter.invCount(c, Items.APPLE));
            m.put("goldenApples", GoldCrafter.invCount(c, Items.GOLDEN_APPLE));
            m.put("freeSlots", GoldCrafter.invFree(c));
        }
        int crafted = crafted(c);
        m.put("crafted", crafted);
        m.put("listedStacks", listedTotal + (GoldCrafter.running ? GoldCrafter.sold : 0));
        m.put("ordersPlaced", ordersTotal + (GoldCrafter.running ? GoldCrafter.ordersPlaced : 0));
        m.put("ordersCancelled", cancelsTotal);
        m.put("rejoins", rejoins);
        m.put("uptimeMinutes", (System.currentTimeMillis() - sessionStart) / 60000);
        m.put("perHour", Math.round(crafted / hours()));
        try {
            long basis = s.costBasis();
            double profitEach = s.sellPerApple() - s.costPerApple(basis);
            m.put("sellPerApple", Math.round(s.sellPerApple()));
            m.put("costPerApple", Math.round(s.costPerApple(basis)));
            m.put("marginPercent", Math.round(s.margin(basis) * 1000) / 10.0);
            m.put("ahMarginPercent", Math.round(s.marginAt(s.sellPerApple()) * 1000) / 10.0);
            m.put("shopMarginPercent", s.lastShopPayEach > 0 ? Math.round(s.marginAt(s.lastShopPayEach) * 1000) / 10.0 : null);
            m.put("shopPayEach", s.lastShopPayEach);
            m.put("maxBidAllowed", GoldCrafter.maxBid());
            m.put("listPrice", GoldCrafter.listPriceNow); m.put("marketCheapestStack", GoldCrafter.marketCheapestStack);
            m.put("profitEach", Math.round(profitEach()));
            long ahEst = GoldCrafter.estimateAhStack();
            m.put("bestChannel", s.lastShopPayEach > 0 && ahEst > 0 ? (s.lastShopPayEach * Product.stack() >= ahEst ? "/sell" : "AH") : null);
            m.put("ahStackEstimate", ahEst);
            m.put("shopPriceAgeMinutes", s.lastShopReadAt > 0 ? (now - s.lastShopReadAt) / 60_000 : -1);
        } catch (Exception ignored) {}
        // Earnings: totals per window, and the 1h/6h/24h estimates from the last 15 minutes.
        m.put("estProfit", Math.round(profitTotal));
        double rate = ratePerHour(now);
        m.put("estProfitPerHour", Math.round(rate));
        m.put("rateWindowMinutes", rateSpan(now) / 60_000);
        Map<String, Long> last = new LinkedHashMap<>(), lastItems = new LinkedHashMap<>();
        for (int i = 0; i < WINDOWS.length; i++) { last.put(WINDOW_NAMES[i], Math.round(profitIn(WINDOWS[i], now))); lastItems.put(WINDOW_NAMES[i], (long) itemsIn(WINDOWS[i], now)); }
        m.put("last", last); m.put("lastItems", lastItems);
        Map<String, Long> est = new LinkedHashMap<>();
        est.put("1h", Math.round(rate)); est.put("6h", Math.round(rate * 6)); est.put("24h", Math.round(rate * 24));
        m.put("est", est);
        // Net worth.
        Map<String, Object> worth = new LinkedHashMap<>();
        worth.put("balance", balanceEstimate());
        worth.put("orders", ordersReserved); worth.put("ordersActive", ordersActive); worth.put("ordersAgeSeconds", ordersAt > 0 ? (now - ordersAt) / 1000 : -1);
        worth.put("listed", listedValue); worth.put("listedStacks", listedStacksNow); worth.put("listedAgeSeconds", listedAt > 0 ? (now - listedAt) / 1000 : -1);
        worth.put("inventory", inventoryValue(c));
        long nw = netWorth(c);
        m.put("netWorth", nw);
        long cash = cashWorth();
        m.put("netCash", cash);
        if (cash > stats.netWorthHigh) { stats.netWorthHigh = cash; stats.netWorthHighAt = now; statsDirty = true; }
        m.put("balanceSource", scoreFresh() ? "scoreboard" : balanceNow >= 0 ? "/bal" : "none");
        m.put("sidebar", new ArrayList<>(sidebarText));
        List<Map<String, Object>> ev = new ArrayList<>();
        for (MoneyEvent e : moneyEvents) { Map<String, Object> x = new LinkedHashMap<>(); x.put("id", e.id()); x.put("at", e.at()); x.put("amount", e.amount()); x.put("what", e.what()); ev.add(x); }
        m.put("moneyEvents", ev);
        m.put("tailscaleUrl", RemoteServer.tailscaleUrl());
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("since", stats.since); all.put("profit", Math.round(stats.profit)); all.put("items", stats.items); all.put("runSeconds", stats.runSeconds);
        all.put("avgPerHour", stats.runSeconds >= 60 ? Math.round(stats.profit * 3600 / stats.runSeconds) : null);
        all.put("bestHour", Math.round(stats.bestHour)); all.put("bestHourAt", stats.bestHourAt);
        all.put("netWorthHigh", stats.netWorthHigh); all.put("netWorthHighAt", stats.netWorthHighAt);
        m.put("allTime", all);
        m.put("thisSession", sessionMap(stats.current));
        m.put("lastSession", sessionMap(stats.last));
        m.put("maintenanceSeconds", maintenanceRejoinAt > 0 ? Math.max(0, (maintenanceRejoinAt - now) / 1000) : -1);
        m.put("worth", worth);
        Map<String, Object> sales = new LinkedHashMap<>();
        sales.put("listedValue", listedSessionValue); sales.put("listedCount", listedSessionCount);
        sales.put("ahSoldValue", ahSoldValue); sales.put("ahSoldCount", ahSoldCount);
        sales.put("shopRevenue", shopRevenue); sales.put("shopItems", shopSoldItems);
        sales.put("seq", saleSeq);
        m.put("sales", sales);
        m.put("lanUrl", RemoteServer.lanUrl());
        Map<String, Long> bids = new LinkedHashMap<>(), tops = new LinkedHashMap<>();
        for (Product.Need n : Product.needs) {
            Item b = n.buy();
            long lb = b == Product.primaryBuy() ? s.lastOrderPrice : s.lastOtherPrices.getOrDefault(Product.id(b), 0L);
            bids.put(Product.name(b), lb);
            tops.put(Product.name(b), GoldCrafter.topSeen.getOrDefault(b, 0L));
        }
        m.put("lastBids", bids); m.put("topOrders", tops);
        m.put("topGoldOrder", GoldCrafter.topSeen.getOrDefault(Product.primaryBuy(), 0L));
        m.put("lastBid", s.lastOrderPrice);
        m.put("orderSpent", s.orderSpent);
        m.put("minBalance", s.minBalance);
        m.put("pendingOrder", s.pendingOrder);
        m.put("balanceStart", balanceStart);
        m.put("balanceNow", balanceEstimate());
        m.put("balanceReadSecondsAgo", balanceAt > 0 ? (now - balanceAt) / 1000 : -1);
        m.put("balanceStatus", balanceStatus());
        m.put("waitSeconds", GoldCrafter.running && GoldCrafter.mode == GoldCrafter.Mode.WAIT_FOR_GOLD ? Math.max(0, (GoldCrafter.waitUntil - System.currentTimeMillis()) / 1000) : -1);
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("autoSell", s.autoSell); set.put("autoOrder", s.autoOrder); set.put("marginCap", s.marginCap); set.put("readAhPrice", s.readAhPrice);
        set.put("autoOrderOthers", s.autoOrderOthers); set.put("maxOtherPrice", s.maxOtherPrice); set.put("otherOrderAmount", s.otherOrderAmount); set.put("otherOutbidBy", s.otherOutbidBy);
        set.put("smartPricing", s.smartPricing); set.put("capOrders", s.capOrders); set.put("undercutBy", s.undercutBy);
        set.put("autoRejoin", s.autoRejoin); set.put("autoResume", s.autoResume); set.put("hudEnabled", s.hudEnabled); set.put("hudScale", s.hudScale); set.put("maintenanceDisconnect", s.maintenanceDisconnect); set.put("maintenanceWaitMinutes", s.maintenanceWaitMinutes); set.put("balanceCheckSeconds", s.balanceCheckSeconds); set.put("chatDebug", s.chatDebug);
        set.put("maxGoldPrice", s.maxGoldPrice); set.put("outbidBy", s.outbidBy); set.put("maxOrderTotal", s.maxOrderTotal); set.put("minBalance", s.minBalance);
        set.put("orderRecheckSeconds", s.orderRecheckSeconds); set.put("orderCommand", s.orderCommand); set.put("verifyTicks", s.verifyTicks); set.put("clickIntervalTicks", s.clickIntervalTicks);
        set.put("humanClicks", s.humanClicks); set.put("remoteEnabled", s.remoteEnabled);
        set.put("sellPrice", s.sellPrice); set.put("goldenStackPrice", s.goldenStackPrice); set.put("applePrice", s.applePrice); set.put("minMarginPercent", s.minMarginPercent);
        m.put("settings", set);
        List<String> lines;
        synchronized (log) { lines = new ArrayList<>(log); }
        m.put("log", lines);
        return m;
    }

    // ---------------------------------------------------------------- remote actions (always run on the game thread)

    static String action(MinecraftClient c, String name, Map<String, String> args) {
        Settings s = GoldCrafter.settings;
        switch (name) {
            case "start" -> { return startAtTable(c); }
            case "stop" -> {
                if (maintenanceRejoinAt > 0) { maintenanceRejoinAt = 0; resumePending = false; connection = "offline"; log("Maintenance reconnect cancelled."); return "Cancelled the maintenance reconnect."; }
                if (!GoldCrafter.running) return "Not running."; GoldCrafter.stop(c, "Stopped from the dashboard."); resumePending = false; return "Stopped."; }
            case "checkPrices" -> {
                if (GoldCrafter.running) return "Busy - stop first to check prices.";
                if (c.player == null) return "Not in a world.";
                GoldCrafter.priceCheck(c); return "Checking prices...";
            }
            case "balance" -> { if (c.player == null) return "Not in a world."; checkBalance(c); return "Sent /bal."; }
            case "rejoin" -> { if (c.world != null) return "Already in a world."; if (lastServerAddress == null) return "No server to rejoin yet."; rejoinNow(c); return "Rejoining..."; }
            case "analyze" -> { return Planner.start(c, args.getOrDefault("item", "")); }
            case "useProduct" -> { return Planner.useProposal(c); }
            case "useGoldenApples" -> { return Planner.useGoldenApples(c); }
            case "clearPending" -> { s.pendingOrder = ""; s.save(); log("Pending order note cleared from the dashboard."); return "Pending order note cleared."; }
            case "resetSpent" -> { s.orderSpent = 0; s.save(); return "Order spending reset."; }
            case "resetSession" -> { return resetSession(c); }
            case "resetAllTime" -> { return resetAllTime(); }
            case "clearHistory" -> { PriceHistory.clear(); saveAll(); return "Price history cleared."; }
            case "refreshWorth" -> {
                if (GoldCrafter.running) return "Busy - the bot refreshes these as it works. Stop it to refresh now.";
                if (c.player == null) return "Not in a world.";
                GoldCrafter.worthRefresh(c); return "Refreshing /bal, buy orders and AH listings...";
            }
            case "openTable" -> { return RemoteServer.openTable(c); }
            case "set" -> {
                Settings d = Settings.GSON.fromJson(Settings.GSON.toJson(s), Settings.class);
                try {
                    for (var e : args.entrySet()) {
                        String v = e.getValue().strip();
                        switch (e.getKey()) {
                            case "autoSell" -> d.autoSell = Boolean.parseBoolean(v);
                            case "autoOrder" -> d.autoOrder = Boolean.parseBoolean(v);
                            case "marginCap" -> d.marginCap = Boolean.parseBoolean(v);
                            case "readAhPrice" -> d.readAhPrice = Boolean.parseBoolean(v);
                            case "autoRejoin" -> d.autoRejoin = Boolean.parseBoolean(v);
                            case "smartPricing" -> d.smartPricing = Boolean.parseBoolean(v);
                            case "autoOrderOthers" -> d.autoOrderOthers = Boolean.parseBoolean(v);
                            case "maxOtherPrice" -> { Settings.money(v); d.maxOtherPrice = v; }
                            case "otherOrderAmount" -> d.otherOrderAmount = Integer.parseInt(v);
                            case "otherOutbidBy" -> { if (Settings.money(v) > 50_000) throw new IllegalArgumentException("Outbid max is 50k."); d.otherOutbidBy = v; }
                            case "capOrders" -> d.capOrders = Boolean.parseBoolean(v);
                            case "undercutBy" -> { Settings.money(v); d.undercutBy = v; }
                            case "autoResume" -> d.autoResume = Boolean.parseBoolean(v);
                            case "hudEnabled" -> d.hudEnabled = Boolean.parseBoolean(v);
                            case "hudScale" -> d.hudScale = Double.parseDouble(v);
                            case "chatDebug" -> d.chatDebug = Boolean.parseBoolean(v);
                            case "maintenanceDisconnect" -> d.maintenanceDisconnect = Boolean.parseBoolean(v);
                            case "maintenanceWaitMinutes" -> d.maintenanceWaitMinutes = Integer.parseInt(v);
                            case "balanceCheckSeconds" -> d.balanceCheckSeconds = Integer.parseInt(v);
                            case "maxGoldPrice" -> { Settings.money(v); d.maxGoldPrice = v; }
                            case "outbidBy" -> { if (Settings.money(v) > 50_000) throw new IllegalArgumentException("Outbid max is 50k."); d.outbidBy = v; }
                            case "maxOrderTotal" -> { Settings.money(v); d.maxOrderTotal = v; }
                            case "minBalance" -> { Settings.money(v); d.minBalance = v; }
                            case "sellPrice" -> { Settings.money(v); d.sellPrice = v; }
                            case "goldenStackPrice" -> { Settings.money(v); d.goldenStackPrice = v; }
                            case "applePrice" -> { Settings.money(v); d.applePrice = v; }
                            case "minMarginPercent" -> d.minMarginPercent = Double.parseDouble(v.replace("%", ""));
                            case "orderRecheckSeconds" -> d.orderRecheckSeconds = Integer.parseInt(v.strip());
                            case "orderCommand" -> { if (v.isBlank()) throw new IllegalArgumentException("Order search can't be empty."); d.orderCommand = v.strip(); }
                            case "verifyTicks" -> d.verifyTicks = Integer.parseInt(v.strip());
                            case "clickIntervalTicks" -> d.clickIntervalTicks = Integer.parseInt(v.strip());
                            case "humanClicks" -> d.humanClicks = Boolean.parseBoolean(v);
                            case "remoteEnabled" -> d.remoteEnabled = Boolean.parseBoolean(v);
                            default -> throw new IllegalArgumentException("Unknown setting " + e.getKey());
                        }
                    }
                    d.sanitize();
                } catch (Exception e) { return "Not saved: " + e.getMessage(); }
                // Bookkeeping may have changed since the copy; keep the live values.
                d.orderSpent = s.orderSpent; d.lastOrderPrice = s.lastOrderPrice; d.pendingOrder = s.pendingOrder; d.scoreboardMoneyKey = s.scoreboardMoneyKey;
                d.save(); GoldCrafter.settings = d;
                log("Settings changed from the dashboard.");
                return "Saved.";
            }
            default -> { return "Unknown action."; }
        }
    }
}
