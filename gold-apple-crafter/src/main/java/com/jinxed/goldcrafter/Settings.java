package com.jinxed.goldcrafter;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** config/goldcrafter.json. Money fields accept 52400, 52,400, 52.4k, 3.7m, 1b. */
final class Settings {
    // Speed
    int clickIntervalTicks = 1;
    int clicksPerTick = 1;
    /** Click like a player: move the mouse to each slot, click, and wait for the server to confirm before the next one. */
    boolean humanClicks = true;
    /** Ticks the menu must stay unchanged after a click before it counts as confirmed. */
    int verifyTicks = 4;
    // Selling
    boolean autoSell = true;
    String sellPrice = "3.799m";
    /** List just under the cheapest competitor on /ah (never below your margin floor) instead of a fixed price. */
    boolean smartPricing = true;
    /** How far under the cheapest competing stack to list. */
    String undercutBy = "1000";
    /** When outbidding the market would break your margin, place an order at the most you can afford instead. */
    boolean capOrders = true;
    /** Also place orders for the other ingredients (e.g. apples) when they run out. */
    boolean autoOrderOthers = true;
    /** Max price per item for those other ingredients, and how many to order at once. */
    String maxOtherPrice = "2000";
    /** Outbid for those cheaper ingredients (gold uses "Outbid top order by"). */
    String otherOutbidBy = "10";
    int otherOrderAmount = 1728;
    java.util.Map<String, Long> lastOtherPrices = new java.util.HashMap<>();
    // Buying gold through /orders
    boolean autoOrder = true;
    String maxGoldPrice = "50k";
    String outbidBy = "500";
    String maxOrderTotal = "100m";
    /** Never let an order take /bal below this. */
    String minBalance = "50m";
    /** Wait for gold: seconds between order checks while waiting for deliveries (5 - 3600). */
    int orderRecheckSeconds = 60;
    /** The sidebar line that shows your money (icon + amount, e.g. "$ 637M"), learned by matching it to /bal. Empty = not learned yet. */
    String scoreboardMoneyKey = "";
    String orderCommand = "order gold block";
    // Margin calculator (same maths as the Golden Apple Calculator sheet)
    boolean marginCap = true;
    double minMarginPercent = 10;
    String applePrice = "550";
    String goldenStackPrice = "3.7m";
    boolean readAhPrice = true;
    String ahPriceCommand = "ah golden_apple stack";
    // Service features
    boolean hudEnabled = true;
    /** HUD panel size (0.5 - 1.5). It also shrinks by itself when the window is too small. */
    double hudScale = 0.85;
    /** Show every Gold Crafter message in chat (debug). Off: only stops/errors go to chat, the rest to the action bar and the log. */
    boolean chatDebug = false;
    boolean autoRejoin = true;
    int rejoinDelaySeconds = 15;
    boolean autoResume = true;
    /** Chat mentions maintenance (e.g. the chunk is under maintenance): disconnect, wait, reconnect, resume. */
    boolean maintenanceDisconnect = true;
    int maintenanceWaitMinutes = 5;
    /** How often /bal is re-read (it is also read when you join, when a run starts, and right after money moves). */
    int balanceCheckSeconds = 120;
    /** Config format version (used to move old defaults to new ones once). */
    int settingsVersion;
    // Remote dashboard (http://<this PC>:<port>/?token=<token>). Use Tailscale to reach it from anywhere.
    boolean remoteEnabled = true;
    String remoteBind = "0.0.0.0";
    int remotePort = 8765;
    String remoteToken = "";
    boolean screenShare = true;
    /** GitHub Pages launcher; F10 "Copy link" builds a one-time setup link for it. */
    String launcherUrl = "";
    // Crafting table to reopen after rejoining / remote start
    boolean tableSet = false;
    int tableX, tableY, tableZ;
    // What is being produced. The fields above (max price, stack price, "applePrice" = other ingredients per item,
    // list price, ...) always belong to the CURRENT product; each product's own copy is kept in `profiles`.
    String productId = "minecraft:golden_apple";
    /** ingredient id -> item bought for it (e.g. gold_nugget -> gold_block). Empty = defaults. */
    java.util.Map<String, String> buyAs = new java.util.HashMap<>();
    /** Ingredient that gets competitive buy orders (null = the default choice). */
    String primaryIngredient;
    /** Bought primary items per product item (8/9 Block of Gold per golden apple). */
    double primaryPerUnit = 8.0 / 9;
    /** Stack size of the product (the market/list prices are per stack). */
    int productStack = 64;
    java.util.Map<String, Profile> profiles = new java.util.HashMap<>();

    /** Per-product copy of the product-specific settings. */
    static final class Profile {
        String maxGoldPrice, goldenStackPrice, applePrice, sellPrice, outbidBy, maxOrderTotal, orderCommand, ahPriceCommand;
        long lastShopPayEach, lastShopReadAt, goldPaidTotal, goldPaidCount, lastOrderPrice;
        double primaryPerUnit;
        int productStack;
        java.util.Map<String, String> buyAs = new java.util.HashMap<>();
        String primaryIngredient;
    }

    Profile snapshot() {
        Profile p = new Profile();
        p.maxGoldPrice = maxGoldPrice; p.goldenStackPrice = goldenStackPrice; p.applePrice = applePrice; p.sellPrice = sellPrice;
        p.outbidBy = outbidBy; p.maxOrderTotal = maxOrderTotal; p.orderCommand = orderCommand; p.ahPriceCommand = ahPriceCommand;
        p.lastShopPayEach = lastShopPayEach; p.lastShopReadAt = lastShopReadAt; p.goldPaidTotal = goldPaidTotal; p.goldPaidCount = goldPaidCount; p.lastOrderPrice = lastOrderPrice;
        p.primaryPerUnit = primaryPerUnit; p.productStack = productStack; p.primaryIngredient = primaryIngredient; p.buyAs = new java.util.HashMap<>(buyAs);
        return p;
    }

    void apply(Profile p) {
        maxGoldPrice = p.maxGoldPrice; goldenStackPrice = p.goldenStackPrice; applePrice = p.applePrice; sellPrice = p.sellPrice;
        outbidBy = p.outbidBy; maxOrderTotal = p.maxOrderTotal; orderCommand = p.orderCommand; ahPriceCommand = p.ahPriceCommand;
        lastShopPayEach = p.lastShopPayEach; lastShopReadAt = p.lastShopReadAt; goldPaidTotal = p.goldPaidTotal; goldPaidCount = p.goldPaidCount; lastOrderPrice = p.lastOrderPrice;
        primaryPerUnit = p.primaryPerUnit > 0 ? p.primaryPerUnit : primaryPerUnit;
        productStack = p.productStack > 0 ? p.productStack : productStack;
        primaryIngredient = p.primaryIngredient;
        buyAs = p.buyAs == null ? new java.util.HashMap<>() : new java.util.HashMap<>(p.buyAs);
    }

    /** Make `id` the current product: park the current product's settings, load the new one's (or `fresh`). */
    void switchProduct(String id, Profile fresh) {
        if (id.equals(productId)) { if (fresh != null) apply(fresh); return; }
        profiles.put(productId, snapshot());
        Profile p = profiles.get(id);
        apply(p != null ? p : fresh);
        productId = id;
    }

    // Bookkeeping (written by the mod)
    long orderSpent = 0;
    long lastOrderPrice = 0;
    /** Every gold order placed: total $ and blocks, for the average price you pay. */
    long goldPaidTotal = 0, goldPaidCount = 0;
    /** What /sell paid per golden apple the last time the mod read the Sell chest (0 = not seen yet). */
    long lastShopPayEach = 0;
    /** When that /sell price was read (it is re-read when older than 30 minutes). */
    long lastShopReadAt = 0;
    String pendingOrder = "";
    /** Bought item of the main ingredient (Block of Gold for golden apples). */
    String primaryBuyId = "minecraft:gold_block";
    /** Delivered totals per order (item@price) last seen in Your Orders, and what was delivered: item id -> {total $, amount}. */
    java.util.Map<String, Long> orderDeliveredSeen = new java.util.LinkedHashMap<>();
    java.util.Map<String, long[]> deliveredPaid = new java.util.HashMap<>();

    /** Count newly delivered items at the price paid. Older history fades out so the average follows recent prices. */
    void addDelivered(String itemId, long amount, long each) {
        if (amount <= 0 || each <= 0) return;
        long[] t = deliveredPaid.computeIfAbsent(itemId, k -> new long[2]);
        t[0] += amount * each; t[1] += amount;
        long cap = itemId.endsWith("gold_block") ? 20_000 : 50_000;
        if (t[1] > cap) { double f = (double) cap / t[1]; t[0] = Math.round(t[0] * f); t[1] = cap; }
    }

    long paidAvg(String itemId) { long[] t = deliveredPaid == null || itemId == null ? null : deliveredPaid.get(itemId); return t == null || t[1] <= 0 ? -1 : t[0] / t[1]; }

    static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("goldcrafter.json"); }

    static Settings load() {
        Settings s = null;
        try { Path f = file(); if (Files.exists(f)) s = GSON.fromJson(Files.readString(f), Settings.class); } catch (Exception ignored) {}
        if (s == null) s = new Settings();
        s.sanitize();
        s.save();
        return s;
    }

    void sanitize() {
        clickIntervalTicks = clamp(clickIntervalTicks, 1, 20);
        clicksPerTick = clamp(clicksPerTick, 1, 8);
        verifyTicks = clamp(verifyTicks, 1, 20);
        orderRecheckSeconds = clamp(orderRecheckSeconds, 5, 3600);
        if (scoreboardMoneyKey == null) scoreboardMoneyKey = "";
        minMarginPercent = Math.max(0, Math.min(90, minMarginPercent));
        if (pendingOrder == null) pendingOrder = "";
        if (profiles == null) profiles = new java.util.HashMap<>();
        if (buyAs == null) buyAs = new java.util.HashMap<>();
        if (lastOtherPrices == null) lastOtherPrices = new java.util.HashMap<>();
        if (orderDeliveredSeen == null) orderDeliveredSeen = new java.util.LinkedHashMap<>();
        if (deliveredPaid == null) deliveredPaid = new java.util.HashMap<>();
        if (primaryBuyId == null || primaryBuyId.isBlank()) primaryBuyId = "minecraft:gold_block";
        otherOrderAmount = clamp(otherOrderAmount, 1, 100_000);
        if (maxOtherPrice == null || maxOtherPrice.isBlank()) maxOtherPrice = "2000";
        if (otherOutbidBy == null || otherOutbidBy.isBlank()) otherOutbidBy = "10";
        if (productId == null || productId.isBlank()) productId = "minecraft:golden_apple";
        if (!(primaryPerUnit > 0)) primaryPerUnit = 8.0 / 9;
        if (orderCommand == null || orderCommand.isBlank()) orderCommand = "order gold block";
        if (ahPriceCommand == null || ahPriceCommand.isBlank()) ahPriceCommand = "ah golden_apple stack";
        orderCommand = orderCommand.replaceFirst("^/", "");
        rejoinDelaySeconds = clamp(rejoinDelaySeconds, 5, 600);
        if (!(hudScale >= 0.5 && hudScale <= 1.5)) hudScale = 1.0;
        maintenanceWaitMinutes = clamp(maintenanceWaitMinutes, 1, 60);
        if (settingsVersion < 2) { if (balanceCheckSeconds == 300) balanceCheckSeconds = 120; settingsVersion = 2; } // old default -> new default
        if (settingsVersion < 3) { if (hudScale == 1.0) hudScale = 0.85; settingsVersion = 3; }
        balanceCheckSeconds = balanceCheckSeconds <= 0 ? 0 : clamp(balanceCheckSeconds, 30, 3600);
        remotePort = clamp(remotePort, 1024, 65535);
        if (remoteBind == null || remoteBind.isBlank()) remoteBind = "0.0.0.0";
        if (remoteToken == null || remoteToken.length() < 24) {
            byte[] b = new byte[24]; new java.security.SecureRandom().nextBytes(b);
            StringBuilder t = new StringBuilder(); for (byte x : b) t.append(String.format("%02x", x)); remoteToken = t.toString();
        }
        ahPriceCommand = ahPriceCommand.replaceFirst("^/", "");
    }

    void save() {
        try { Path f = file(); Files.createDirectories(f.getParent()); Files.writeString(f, GSON.toJson(this)); } catch (Exception ignored) {}
    }

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    // ------------------------------------------------------------ money

    private static final Pattern MONEY = Pattern.compile("^\\$?\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*([kmbKMB]?)$");

    /** Parse a typed amount ("52.4k", "100m", "52,400"); throws if it isn't a positive number. */
    static long money(String text) {
        Matcher m = MONEY.matcher(text == null ? "" : text.strip());
        if (!m.matches()) throw new IllegalArgumentException("Not a price: " + text);
        double v = Double.parseDouble(m.group(1).replace(",", "")) * mult(m.group(2));
        if (v < 1 || v > 1e13) throw new IllegalArgumentException("Price out of range: " + text);
        return Math.round(v);
    }

    static double mult(String suffix) {
        return switch (suffix.toLowerCase(Locale.ROOT)) { case "k" -> 1e3; case "m" -> 1e6; case "b" -> 1e9; default -> 1; };
    }

    private static final Pattern SHOWN = Pattern.compile("\\$\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*([kmbKMB]?)");

    /**
     * Bounds of a price the server shows shortened ("$ 52K", "$ 52.4K each", "$ 104M").
     * The server truncates to one decimal, so "52.4K" means 52,400..52,499 and "53K" means 53,000..53,099. Returns null if no price is present.
     */
    static long[] shownRange(String text) {
        Matcher m = SHOWN.matcher(text);
        if (!m.find()) return null;
        String num = m.group(1).replace(",", "");
        double mult = mult(m.group(2));
        long low = Math.round(Double.parseDouble(num) * mult);
        int decimals = num.contains(".") ? num.length() - num.indexOf('.') - 1 : 0;
        // The server shows one decimal and drops ".0" ("53K" = 53.0K), but no decimal from 100 up ("104M").
        if (mult > 1 && decimals == 0 && Double.parseDouble(num) < 100) decimals = 1;
        long step = mult == 1 ? 1 : Math.round(mult / Math.pow(10, decimals));
        return new long[]{low, low + Math.max(1, step) - 1};
    }

    static String fmt(long v) { return String.format(Locale.ROOT, "%,d", v); }

    private static final String SMALL_CAPS = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡxʏᴢ";

    /** Chat text made comparable: lower case, with small-caps letters (ᴀʙᴄ...) turned into normal ones. */
    static String plain(String text) {
        if (text == null) return "";
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            int k = SMALL_CAPS.indexOf(ch);
            b.append(k >= 0 && ch != 'x' ? (char) ('a' + k) : Character.toLowerCase(ch));
        }
        return b.toString().strip();
    }

    private static final Pattern TAGS = Pattern.compile("^(\\s*[\\[(][^\\])]{0,24}[\\])])*\\s*");
    private static final Pattern PLAYER_CHAT = Pattern.compile("^<?([a-z0-9_]{3,16})>?\\s*(:|\u00bb|>|\\|)");
    private static final java.util.Set<String> SYSTEM_NAMES = java.util.Set.of("server", "donut", "donutsmp", "info", "alert", "warning", "notice",
        "broadcast", "system", "announcement", "attention", "important", "note");

    /** A chat line written by a player ("Steve: ...", "[VIP] Steve \u00bb ...", "<Steve> ...") rather than by the server. */
    static boolean looksLikePlayerChat(String text) {
        String core = TAGS.matcher(plain(text)).replaceFirst("");
        Matcher m = PLAYER_CHAT.matcher(core);
        if (!m.find()) return false;
        String name = m.group(1);
        return !name.contains("maint") && !SYSTEM_NAMES.contains(name);
    }

    /** The server saying something is under maintenance (players talking about it don't count). */
    static boolean isMaintenance(String text) {
        String n = plain(text);
        boolean says = n.contains("maintenance") || n.contains("maintainance") || n.contains("maintenence") || n.contains("under maintain");
        return says && !looksLikePlayerChat(text);
    }

    /** Money on a scoreboard line ("Money: $189.17M", small caps too), or -1. */
    static long sidebarMoney(String line) {
        String n = plain(line);
        if (!n.contains("$")) return -1;
        if (!(n.contains("money") || n.contains("balance") || n.contains("bal:") || n.contains("bal ") || n.contains("cash") || n.contains("coins"))) return -1;
        long[] r = shownRange(n);
        return r == null ? -1 : r[0];
    }

    private static final Pattern ICON_AMOUNT = Pattern.compile("^([^a-z0-9$]*)\\$?\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*([kmb]?)[^a-z0-9]*$");

    /** A sidebar line that is only an icon and an amount ("<icon> 637M"): {low, high} of the amount shown, or null. */
    static long[] iconAmount(String line) {
        Matcher m = ICON_AMOUNT.matcher(plain(line == null ? "" : line.replaceAll("\u00a7.", "")));
        return m.matches() ? shownRange("$" + m.group(2) + m.group(3)) : null;
    }

    /** The icon/prefix in front of the amount on such a line (identifies which line it is). */
    static String iconPrefix(String line) {
        Matcher m = ICON_AMOUNT.matcher(plain(line == null ? "" : line.replaceAll("\u00a7.", "")));
        return m.matches() ? m.group(1).replaceAll("\\s+", "") : null;
    }

    private static final Pattern LEAD = Pattern.compile("^(\\s*[\\[(][^\\])]{0,24}[\\])])*[^a-z0-9$]*");
    private static final Pattern ONLY_AMOUNT = Pattern.compile("^[^a-z0-9$]*\\$\\s*[0-9][0-9,]*(?:\\.[0-9]+)?\\s*[kmb]?[^a-z0-9]*$");

    /**
     * The balance in a /bal reply ("You have $ 189,170,345", "Balance: $189.1M", "ʏᴏᴜ ʜᴀᴠᴇ $5.2B", or a bare "$ 189,170,345"),
     * or -1 if the line isn't one. Lines about money moving (bought, sold, paid, received...) never count.
     */
    static long balanceFrom(String text) {
        String n = plain(text);
        if (!n.contains("$")) return -1;
        for (String no : new String[]{"bought", "sold", "listed", "order", "paid", "pay ", "sent", "received", "sell", "auction", "tax", "withdr", "deposit", "cost", "price"})
            if (n.contains(no)) return -1;
        // The reply must START with the balance wording (after tags like "[Money]" or symbols like "»"):
        // player chat ("Steve: my balance is $5b", "[VIP] Steve » you have $5b") starts with a name and never counts.
        String core = LEAD.matcher(n).replaceFirst("");
        boolean looks = core.startsWith("you have") || core.startsWith("your balance") || core.startsWith("balance") || core.startsWith("bal:")
            || core.startsWith("bal ") || core.startsWith("money:") || (core.startsWith("$") && ONLY_AMOUNT.matcher(n).matches());
        if (!looks) return -1;
        long[] r = shownRange(n);
        return r == null ? -1 : r[0];
    }

    // ------------------------------------------------------------ calculator (mirrors the spreadsheet)

    /** Apple cost: the average price of apples actually delivered to your orders, else the apple price setting. */
    long apple() {
        if ("minecraft:golden_apple".equals(productId) && (buyAs == null || buyAs.isEmpty())) { long a = paidAvg("minecraft:apple"); if (a > 0) return a; }
        return money(applePrice);
    }
    /** What gold costs you: average price of what was actually DELIVERED (weighted by amount), else orders placed, else last bid / max. */
    long costBasis() {
        long d = paidAvg(primaryBuyId);
        if (d > 0) return d;
        if (goldPaidCount > 0) return goldPaidTotal / goldPaidCount;
        return lastOrderPrice > 0 ? lastOrderPrice : money(maxGoldPrice);
    }
    double sellPerApple() { return money(goldenStackPrice) / (double) Math.max(1, productStack); }
    /** Cost to make one golden apple: 8/9 of a gold block plus one apple. */
    double costPerApple(double goldBlock) { return goldBlock * primaryPerUnit + apple(); }
    /** Margin selling at `sellEach` per golden apple, with gold at your cost basis. */
    double marginAt(double sellEach) { return sellEach <= 0 ? 0 : (sellEach - costPerApple(costBasis())) / sellEach; }
    /** Profit margin as a fraction of the sell price. */
    double margin(double goldBlock) { double sell = sellPerApple(); return sell == 0 ? 0 : (sell - costPerApple(goldBlock)) / sell; }
    /** The mod never buys gold below this margin, whatever the settings say. */
    static final double HARD_MIN_MARGIN = 5;
    /** Highest gold block price that still keeps a given margin (percent). */
    long marginMaxGold(double percent) { return (long) Math.floor((sellPerApple() * (1 - percent / 100) - apple()) / primaryPerUnit); }
    long marginMaxGold() { return marginMaxGold(appliedMargin()); }
    /** Margin actually enforced: your minimum when Margin cap is on (never under 5%), otherwise the 5% floor. */
    double appliedMargin() { return marginCap ? Math.max(minMarginPercent, HARD_MIN_MARGIN) : HARD_MIN_MARGIN; }
    /** The most the mod will ever bid per gold block. */
    long effectiveMaxGold() { return Math.min(money(maxGoldPrice), marginMaxGold()); }

    /** Returns null if the Review Order screen shows exactly what we meant to create, else what was wrong. */
    static String checkReview(String all, int orderAmount, long bid, long maxTotal) { return checkReview(all, orderAmount, bid, maxTotal, "Block of Gold"); }

    static String checkReview(String all, int orderAmount, long bid, long maxTotal, String itemName) {
        String item = null, amount = null, price = null, total = null;
        for (String line : all.split("\n")) {
            String l = line.strip();
            if (l.startsWith("Item:")) item = l.substring(5).replaceAll("^[^A-Za-z0-9]+", "").strip(); // an item icon may come first
            else if (l.startsWith("Amount:")) amount = l.substring(7).strip().replace(",", "");
            else if (l.startsWith("Price:")) price = l;
            else if (l.startsWith("Total:")) total = l;
        }
        if (!itemName.equals(item)) return "item is " + item;
        if (!String.valueOf(orderAmount).equals(amount)) return "amount is " + amount;
        long[] p = price == null ? null : Settings.shownRange(price);
        if (p == null || bid < p[0] || bid > p[1]) return "price shown is " + price;
        long[] t = total == null ? null : Settings.shownRange(total);
        long expected = orderAmount * bid;
        if (t == null || expected < t[0] * 0.99 || expected > t[1] * 1.01) return "total shown is " + total;
        if (expected > maxTotal) return "total above your max per order";
        return null;
    }


    private static final Pattern DELIVERED = Pattern.compile("([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*([kmbKMB]?)\\s*/\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*([kmbKMB]?)\\s*delivered", Pattern.CASE_INSENSITIVE);

    /** "771/6.4k Delivered" -> {delivered (rounded up), ordered (rounded down)}, so a refund estimate never overshoots. Null if absent. */
    static long[] deliveredOf(String line) {
        Matcher m = DELIVERED.matcher(line);
        if (!m.find()) return null;
        long[] d = shownRange("$" + m.group(1) + m.group(2)), o = shownRange("$" + m.group(3) + m.group(4));
        return new long[]{d[1], o[0]};
    }

    /** Per-stack AH price: undercut the cheapest competitor, match it if it's ours, never below the margin floor. */
    static long chooseListPrice(long cheapest, java.util.List<Long> ours, long floor, long undercut) {
        boolean cheapestIsOurs = false;
        for (long o : ours) if (Math.abs(o - cheapest) <= Math.max(100, cheapest / 100)) cheapestIsOurs = true;
        long price = cheapestIsOurs ? cheapest : (cheapest - undercut) / 100 * 100;
        return Math.max(price, floor);
    }
}
