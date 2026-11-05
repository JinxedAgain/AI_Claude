package com.jinxed.goldcrafter;

import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.GenericContainerScreenHandler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "What would it cost to make X?" Reads the top /order price of every ingredient form and the cheapest /ah price
 * of the product, then reports cost, both margins and the highest bid that keeps your margin. Nothing is bought.
 */
final class Planner {
    private Planner() {}

    record Step(Item item, boolean ah) {}

    static Item target;
    static final List<Step> steps = new ArrayList<>();
    static int index;
    /** Per item: price per single item (order: top bid; ah: cheapest listing). -1 = none found. */
    static final Map<Item, Long> orderPrice = new HashMap<>(), ahPrice = new HashMap<>();
    static volatile List<String> report = List.of("Pick an item and press Analyze.");
    /** Profile computed by the last analysis, ready for "Use this item". */
    static Settings.Profile proposal;
    static String proposalId, proposalPrimary;
    static volatile boolean busy;
    /** Order-page paging for the current step. */
    static int pages;
    static String pagePrint;

    static String start(MinecraftClient c, String itemText) {
        if (GoldCrafter.running) return "Busy - stop the current run first.";
        if (c.player == null) return "Join the server first.";
        Item item = Product.parseItem(itemText);
        if (item == null) return "Unknown item \"" + itemText + "\". Use the id, e.g. golden_carrot.";
        String why = Product.resolve(c, item, null);
        if (why != null) { report = List.of(why); restoreProduct(c); return why; }
        target = item; steps.clear(); index = 0; orderPrice.clear(); ahPrice.clear(); proposal = null;
        for (Product.Need n : Product.needs) for (Item f : n.forms().keySet()) steps.add(new Step(f, false));
        steps.add(new Step(item, true));
        report = List.of("Analyzing " + Product.name(item) + " (" + Product.recipeText + ")...");
        busy = true;
        GoldCrafter.settings = Settings.load();
        GoldCrafter.running = true; GoldCrafter.priceOnly = true; GoldCrafter.queue.clear();
        GoldCrafter.goldenAtStart = GoldCrafter.invCount(c, Product.product);
        GoldCrafter.setMode(GoldCrafter.Mode.PLAN_COMMAND);
        return "Checking " + steps.size() + " prices for " + Product.name(item) + "...";
    }

    /** Put the configured product back after analysing a different one. */
    static void restoreProduct(MinecraftClient c) {
        Item cur = Product.parseItem(GoldCrafter.settings.productId);
        Product.resolve(c, cur == null ? net.minecraft.item.Items.GOLDEN_APPLE : cur, GoldCrafter.settings.buyAs);
    }

    static void tick(MinecraftClient c, long now) {
        switch (GoldCrafter.mode) {
            case PLAN_COMMAND -> {
                if (index >= steps.size()) { finish(c); return; }
                Step s = steps.get(index);
                pages = 0; pagePrint = null;
                GoldCrafter.closeMenu(c);
                c.getNetworkHandler().sendChatCommand((s.ah() ? "ah " : "order ") + Product.path(s.item()));
                GoldCrafter.setMode(GoldCrafter.Mode.PLAN_READ);
            }
            case PLAN_READ -> {
                Step s = steps.get(index);
                GenericContainerScreenHandler g = GoldCrafter.menu(c);
                boolean timeout = now - GoldCrafter.stepStart > 8000;
                if (!timeout) {
                    if (g == null || !GoldCrafter.settled(c, g)) return;
                    String t = GoldCrafter.title(c);
                    if (!s.ah() && (!t.startsWith("orders") || t.contains("->"))) return;
                    if (s.ah() && t.startsWith("orders")) return;
                }
                long best = -1;
                if (g != null && !timeout) {
                    boolean lastPage = false;
                    if (pagePrint != null && pagePrint.equals(GoldCrafter.lastFingerprint)) {
                        if (now - GoldCrafter.stepStart < 8000) return; // next page not loaded yet
                        lastPage = true;
                    }
                    pagePrint = null;
                    if (s.ah()) {
                        int end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
                        for (int i = 0; i < end; i++) {
                            ItemStack st = g.getSlot(i).getStack();
                            if (!st.isOf(s.item())) continue;
                            long[] r = GoldCrafter.lorePrice(st, null);
                            if (r != null) { long each = r[0] / Math.max(1, st.getCount()); if (best < 0 || each < best) best = each; }
                        }
                    } else {
                        // Highest order for the exact item; the search lists other items first (e.g. Enchanted Golden Apple), so page on.
                        long[] r = GoldCrafter.topOrderOnPage(g, s.item());
                        if (r != null) best = r[1];
                        else if (!lastPage && pages < GoldCrafter.MAX_ORDER_PAGES) {
                            int next = GoldCrafter.nextPageSlot(g);
                            if (next >= 0) {
                                pages++; pagePrint = GoldCrafter.lastFingerprint;
                                GoldCrafter.queue.add(new GoldCrafter.Click(next, 0, net.minecraft.screen.slot.SlotActionType.PICKUP)); // page arrow only
                                GoldCrafter.stableTicks = 0; GoldCrafter.stepStart = now;
                                return;
                            }
                        }
                    }
                }
                (s.ah() ? ahPrice : orderPrice).put(s.item(), best);
                index++;
                GoldCrafter.setMode(GoldCrafter.Mode.PLAN_COMMAND);
            }
            default -> {}
        }
    }

    static String money(double v) { return v < 0 ? "?" : "$" + Settings.fmt(Math.round(v)); }

    static void finish(MinecraftClient c) {
        GoldCrafter.closeMenu(c);
        Settings s = GoldCrafter.settings;
        List<String> out = new ArrayList<>();
        out.add(Product.name(target) + " - recipe: " + Product.recipeText);
        double costPerCraft = 0; boolean unknown = false;
        Map<String, String> buyAs = new LinkedHashMap<>();
        Product.Need primary = null; double primaryShare = -1, primaryUnitCost = 0; Item primaryBuy = null; int primaryPerBuy = 1;
        for (Product.Need n : Product.needs) {
            Item bestForm = null; double bestUnit = -1; int bestPer = 1;
            for (var f : n.forms().entrySet()) {
                long p = orderPrice.getOrDefault(f.getKey(), -1L);
                if (p <= 0) continue;
                double unit = (double) p / f.getValue();
                if (bestUnit < 0 || unit < bestUnit) { bestUnit = unit; bestForm = f.getKey(); bestPer = f.getValue(); }
            }
            String line = "  " + n.perCraft() + "x " + Product.name(n.ingredient()) + ": ";
            if (bestForm == null) { line += "no /order price found - set its cost by hand"; unknown = true; }
            else {
                double share = bestUnit * n.perCraft();
                costPerCraft += share;
                line += "buy as " + Product.name(bestForm) + (bestPer > 1 ? " (" + bestPer + " each)" : "") + " at top order " + money(orderPrice.get(bestForm))
                    + " = " + money(bestUnit) + "/" + Product.name(n.ingredient()) + ", " + money(share) + " per craft";
                buyAs.put(Product.id(n.ingredient()), Product.id(bestForm));
                if (share > primaryShare) { primaryShare = share; primary = n; primaryUnitCost = bestUnit; primaryBuy = bestForm; primaryPerBuy = bestPer; }
            }
            out.add(line);
        }
        double costEach = costPerCraft / Product.perCraft;
        long ahEach = ahPrice.getOrDefault(target, -1L);
        out.add("Cost per " + Product.name(target) + ": " + (unknown ? "at least " : "") + money(costEach) + "  |  AH cheapest: " + money(ahEach) + " each (" + (ahEach > 0 ? money(ahEach * Product.stack()) : "?") + "/stack)");
        double min = Math.max(s.minMarginPercent, Settings.HARD_MIN_MARGIN);
        if (ahEach > 0 && costEach > 0) {
            double m = (ahEach - costEach) / ahEach * 100;
            out.add(String.format("AH margin: %.1f%%  (profit %s per item, %s per stack)  %s", m, money(ahEach - costEach), money((ahEach - costEach) * Product.stack()),
                m >= min ? "- above your " + min + "% minimum" : "- BELOW your " + min + "% minimum"));
        } else out.add("AH margin: unknown (no listings or no ingredient price)");
        out.add("/sell margin: shown after the first /sell (the shop price is read from the Sell chest)");
        if (primary != null && ahEach > 0) {
            double otherEach = (costPerCraft - primaryShare) / Product.perCraft;
            double perUnit = (double) primary.perCraft() / primaryPerBuy / Product.perCraft; // bought items per product item
            long maxBid = (long) Math.floor((ahEach * (1 - min / 100) - otherEach) / perUnit);
            out.add("Auto-orders " + Product.name(primaryBuy) + ": top order " + money(orderPrice.get(primaryBuy)) + ", highest bid that keeps " + min + "%: " + money(maxBid));
            Settings.Profile p = new Settings.Profile();
            p.maxGoldPrice = String.valueOf(Math.max(1, maxBid));
            p.goldenStackPrice = String.valueOf(ahEach * Product.stack());
            p.applePrice = String.valueOf(Math.max(1, Math.round(otherEach)));
            p.sellPrice = String.valueOf(ahEach * Product.stack());
            p.outbidBy = s.outbidBy; p.maxOrderTotal = s.maxOrderTotal;
            p.orderCommand = "order " + Product.path(primaryBuy);
            p.ahPriceCommand = "ah " + Product.path(target);
            p.primaryPerUnit = perUnit; p.productStack = Product.stack();
            p.buyAs = new HashMap<>(buyAs);
            p.primaryIngredient = Product.id(primary.ingredient());
            proposal = p; proposalId = Product.id(target); proposalPrimary = p.primaryIngredient;
            out.add("Press \"Use this item\" to make " + Product.name(target) + " the product (you can edit every price in F10).");
        } else out.add("Not enough price data to set this item up automatically.");
        report = out;
        for (String line : out) Service.log("[Plan] " + line.strip());
        busy = false;
        restoreProduct(c);
        GoldCrafter.stop(c, "Analysis of " + Product.name(target) + " done - see the planner (F4 or the dashboard).");
    }

    /** Switch production to the analysed item (keeps that item's old settings if it had some). */
    static String useProposal(MinecraftClient c) {
        if (GoldCrafter.running) return "Stop the current run first.";
        if (proposal == null) return "Analyze an item first.";
        Settings s = GoldCrafter.settings;
        boolean known = s.profiles.containsKey(proposalId) || s.productId.equals(proposalId);
        s.switchProduct(proposalId, proposal);
        if (known) { // refresh the market-derived numbers, keep the user's own limits
            s.goldenStackPrice = proposal.goldenStackPrice; s.applePrice = proposal.applePrice; s.primaryPerUnit = proposal.primaryPerUnit;
            s.productStack = proposal.productStack; s.buyAs = new HashMap<>(proposal.buyAs); s.primaryIngredient = proposal.primaryIngredient;
            s.orderCommand = proposal.orderCommand; s.ahPriceCommand = proposal.ahPriceCommand;
        }
        s.save();
        restoreProduct(c);
        return "Now producing " + Product.name() + ". Check the limits in F10, then press F7 at a crafting table.";
    }

    /** Go back to the classic golden apple setup. */
    static String useGoldenApples(MinecraftClient c) {
        if (GoldCrafter.running) return "Stop the current run first.";
        Settings s = GoldCrafter.settings;
        Settings.Profile classic = null;
        if (!s.profiles.containsKey("minecraft:golden_apple")) {
            classic = s.snapshot();
            classic.orderCommand = "order Gold_Block"; classic.ahPriceCommand = "ah golden_apple stack";
            classic.primaryPerUnit = 8.0 / 9; classic.productStack = 64; classic.buyAs = new HashMap<>(); classic.primaryIngredient = null;
        }
        s.switchProduct("minecraft:golden_apple", classic);
        s.buyAs = new HashMap<>(); s.primaryIngredient = null; s.primaryPerUnit = 8.0 / 9; s.productStack = 64;
        s.save();
        restoreProduct(c);
        return "Back to golden apples.";
    }
}
