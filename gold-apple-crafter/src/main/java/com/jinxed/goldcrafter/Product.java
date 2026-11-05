package com.jinxed.goldcrafter;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.recipebook.RecipeResultCollection;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.recipe.NetworkRecipeId;
import net.minecraft.recipe.RecipeDisplayEntry;
import net.minecraft.recipe.display.RecipeDisplay;
import net.minecraft.recipe.display.ShapedCraftingRecipeDisplay;
import net.minecraft.recipe.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.recipe.display.SlotDisplay;
import net.minecraft.recipe.display.SlotDisplayContexts;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.context.ContextParameterMap;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The item being produced, worked out from the client recipe book (crafting-table recipes only).
 * Golden apples keep the proven hand-placed "classic" engine; everything else crafts with the recipe book.
 */
final class Product {
    private Product() {}

    /** One decompress step in a chain, e.g. 1 Block of Gold -> 9 Gold Ingots. */
    record Step(NetworkRecipeId recipe, Item from, Item to, int out) {}

    /**
     * An ingredient: `perCraft` of `ingredient` per craft. It is bought as `buy` (the ingredient itself or a
     * compressed form); `chain` turns `buy` back into the ingredient, `ratio` ingredients per bought item.
     */
    record Need(Item ingredient, int perCraft, Item buy, int ratio, List<Step> chain) {
        /** Every form this ingredient can be held in, with how many ingredient units one item is worth. */
        Map<Item, Integer> forms() {
            Map<Item, Integer> m = new LinkedHashMap<>();
            m.put(ingredient, 1);
            int r = 1;
            for (int i = chain.size() - 1; i >= 0; i--) { r *= chain.get(i).out(); m.put(chain.get(i).from(), r); }
            // Golden apple setup has no recipe chain: the bought form (Block of Gold = 9 ingots) still counts.
            if (buy != ingredient) m.putIfAbsent(buy, ratio);
            return m;
        }
    }

    static Item product = Items.GOLDEN_APPLE;
    static int perCraft = 1;
    static NetworkRecipeId recipe;            // null = classic golden apple engine
    static final List<Need> needs = new ArrayList<>();
    static String recipeText = "8 Gold Ingot + 1 Apple";
    /** Recipe ids referenced by queued recipe-book clicks (Click.button is an index into this list). */
    static final List<NetworkRecipeId> recipeIds = new ArrayList<>();

    static { classicGoldenApple(); }

    static boolean classic() { return recipe == null; }
    static String name() { return product.getName().getString(); }
    static String name(Item i) { return i.getName().getString(); }
    static int stack() { return product.getMaxCount(); }
    static Need primary() { return needs.isEmpty() ? null : needs.get(0); }
    static Item primaryBuy() { Need p = primary(); return p == null ? Items.GOLD_BLOCK : p.buy(); }
    static String id(Item i) { return Registries.ITEM.getId(i).toString(); }
    static String path(Item i) { return Registries.ITEM.getId(i).getPath(); }

    static int recipeIndex(NetworkRecipeId id) {
        int i = recipeIds.indexOf(id);
        if (i < 0) { recipeIds.add(id); i = recipeIds.size() - 1; }
        return i;
    }

    // ---------------------------------------------------------------- setup

    static void classicGoldenApple() {
        product = Items.GOLDEN_APPLE; perCraft = 1; recipe = null; needs.clear(); recipeIds.clear();
        needs.add(new Need(Items.GOLD_INGOT, 8, Items.GOLD_BLOCK, 9, List.of()));
        needs.add(new Need(Items.APPLE, 1, Items.APPLE, 1, List.of()));
        recipeText = "8 Gold Ingot + 1 Apple";
    }

    /** Text the player typed ("golden carrot", "minecraft:golden_carrot", "Golden_Carrot") to an item, or null. */
    static Item parseItem(String text) {
        if (text == null) return null;
        String t = text.strip().toLowerCase().replace(' ', '_');
        if (t.isEmpty()) return null;
        Identifier id = Identifier.tryParse(t.contains(":") ? t : "minecraft:" + t);
        if (id == null || !Registries.ITEM.containsId(id)) return null;
        Item i = Registries.ITEM.get(id);
        return i == Items.AIR ? null : i;
    }

    static ContextParameterMap ctx(MinecraftClient c) { return SlotDisplayContexts.createParameters(c.world); }

    static List<SlotDisplay> ingredientsOf(RecipeDisplay d) {
        if (d instanceof ShapedCraftingRecipeDisplay s) return s.ingredients();
        if (d instanceof ShapelessCraftingRecipeDisplay s) return s.ingredients();
        return null; // furnace, smithing, stonecutter, ... are not supported
    }

    static List<RecipeDisplayEntry> craftingRecipes(MinecraftClient c) {
        List<RecipeDisplayEntry> out = new ArrayList<>();
        if (c.player == null) return out;
        for (RecipeResultCollection col : c.player.getRecipeBook().getOrderedResults())
            for (RecipeDisplayEntry e : col.getAllRecipes()) if (ingredientsOf(e.display()) != null) out.add(e);
        return out;
    }

    /** Single-ingredient recipes that turn one item into several of `target` (1 block -> 9 ingots). */
    static Step decompressStep(MinecraftClient c, Item target, List<RecipeDisplayEntry> all) {
        ContextParameterMap ctx = ctx(c);
        for (RecipeDisplayEntry e : all) {
            ItemStack res = e.display().result().getFirst(ctx);
            if (!res.isOf(target) || res.getCount() < 4) continue;
            List<SlotDisplay> ing = ingredientsOf(e.display());
            Item from = null; int slots = 0;
            for (SlotDisplay sd : ing) { ItemStack st = sd.getFirst(ctx); if (st.isEmpty()) continue; slots++; from = st.getItem(); }
            if (slots == 1 && from != null && from != target) return new Step(e.id(), from, target, res.getCount());
        }
        return null;
    }

    /**
     * Resolve `item` from the recipe book. `buyAs` (ingredient id -> bought item id) picks the form to buy;
     * if absent the most compressed form found is used. Returns null on success, else why it can't be made.
     */
    static String resolve(MinecraftClient c, Item item, Map<String, String> buyAs) {
        if (item == Items.GOLDEN_APPLE && (buyAs == null || buyAs.isEmpty())) { classicGoldenApple(); return null; }
        if (c.player == null || c.world == null) return "Join the server first.";
        List<RecipeDisplayEntry> all = craftingRecipes(c);
        ContextParameterMap ctx = ctx(c);
        RecipeDisplayEntry found = null;
        for (RecipeDisplayEntry e : all) if (e.display().result().getFirst(ctx).isOf(item)) { found = e; break; }
        if (found == null) return name(item) + " has no crafting-table recipe in your recipe book (not unlocked, or it needs a furnace/smithing table).";
        Map<Item, Integer> counts = new LinkedHashMap<>();
        for (SlotDisplay sd : ingredientsOf(found.display())) {
            ItemStack st = sd.getFirst(ctx);
            if (!st.isEmpty()) counts.merge(st.getItem(), 1, Integer::sum);
        }
        if (counts.isEmpty()) return "Couldn't read the ingredients of " + name(item) + ".";
        product = item; perCraft = Math.max(1, found.display().result().getFirst(ctx).getCount());
        recipe = found.id(); needs.clear(); recipeIds.clear();
        StringBuilder text = new StringBuilder();
        for (var e : counts.entrySet()) {
            Item ing = e.getKey();
            // Chain of decompress steps (e.g. nugget <- ingot <- block), up to 2 levels.
            List<Step> chain = new ArrayList<>();
            Item cur = ing;
            for (int depth = 0; depth < 2; depth++) { Step s = decompressStep(c, cur, all); if (s == null) break; chain.add(0, s); cur = s.from(); }
            String wanted = buyAs == null ? null : buyAs.get(id(ing));
            // Trim the chain so the bought form is the one requested (or the most compressed by default).
            if (wanted != null) {
                while (!chain.isEmpty() && !id(chain.get(0).from()).equals(wanted)) chain.remove(0);
                if (chain.isEmpty() && !id(ing).equals(wanted)) chain = new ArrayList<>(); // requested form not reachable: buy the ingredient itself
            }
            Item buy = chain.isEmpty() ? ing : chain.get(0).from();
            int ratio = 1; for (Step s : chain) ratio *= s.out();
            needs.add(new Need(ing, e.getValue(), buy, ratio, chain));
            if (text.length() > 0) text.append(" + ");
            text.append(e.getValue()).append(' ').append(name(ing));
        }
        // The most valuable-looking ingredient (most units per craft after compression) is the one auto-ordered.
        needs.sort((a, b) -> Double.compare((double) b.perCraft() * b.ratio(), (double) a.perCraft() * a.ratio()));
        recipeText = text.toString() + (perCraft > 1 ? " -> " + perCraft : "");
        return null;
    }

    /** Every alternative form an ingredient could be bought as (itself plus compressed forms), for the planner. */
    static List<Item> buyOptions(MinecraftClient c, Item ingredient) {
        List<Item> out = new ArrayList<>();
        out.add(ingredient);
        List<RecipeDisplayEntry> all = craftingRecipes(c);
        Item cur = ingredient;
        for (int depth = 0; depth < 2; depth++) { Step s = decompressStep(c, cur, all); if (s == null) break; out.add(s.from()); cur = s.from(); }
        return out;
    }

    /** Make the ingredient with this id the auto-ordered one (moved to the front). */
    static void promote(String ingredientId) {
        for (int i = 0; i < needs.size(); i++) if (id(needs.get(i).ingredient()).equals(ingredientId)) { needs.add(0, needs.remove(i)); return; }
    }

    // ---------------------------------------------------------------- inventory measures

    /** Ingredient units on hand for a need, counting every compressed form. */
    static long units(MinecraftClient c, Need n) {
        long u = 0;
        for (var f : n.forms().entrySet()) u += (long) GoldCrafter.invCount(c, f.getKey()) * f.getValue();
        return u;
    }

    static long primaryUnits(MinecraftClient c) { Need p = primary(); return p == null ? 0 : units(c, p); }

    /** Crafts possible counting compressed forms (what we could make after decompressing). */
    static long craftsPossible(MinecraftClient c) {
        long best = Long.MAX_VALUE;
        for (Need n : needs) best = Math.min(best, units(c, n) / n.perCraft());
        return needs.isEmpty() ? 0 : best;
    }

    /** Units of an ingredient one craft step needs: a full 64-apple batch for golden apples, one craft otherwise. */
    static long batchNeed(Need n) { return classic() ? (long) n.perCraft() * stack() : n.perCraft(); }

    /** Enough for the next craft? Golden apples: 512 ingots (blocks count) and 64 apples, never a partial batch. */
    static boolean readyToCraft(MinecraftClient c) {
        if (needs.isEmpty()) return false;
        for (Need n : needs) if (units(c, n) < batchNeed(n)) return false;
        return true;
    }

    /** The main (auto-ordered) ingredient is what's short. */
    static boolean primaryShort(MinecraftClient c) {
        Need p = primary();
        return p == null || units(c, p) < batchNeed(p);
    }

    /** Crafts possible from the raw ingredients already in the inventory (no decompressing). */
    static long craftsReady(MinecraftClient c) {
        long best = Long.MAX_VALUE;
        for (Need n : needs) best = Math.min(best, GoldCrafter.invCount(c, n.ingredient()) / n.perCraft());
        return needs.isEmpty() ? 0 : best;
    }

    /** Primary-ingredient units for one full output stack's worth of crafts (512 ingots for golden apples). */
    static long batchUnits() {
        Need p = primary();
        if (p == null) return 0;
        return (long) p.perCraft() * Math.max(1, stack() / perCraft);
    }

    /** Bought items of the primary ingredient per product item (8/9 Block of Gold per golden apple). */
    static double primaryPerUnit() {
        Need p = primary();
        return p == null ? 0 : (double) p.perCraft() / p.ratio() / perCraft;
    }
}
