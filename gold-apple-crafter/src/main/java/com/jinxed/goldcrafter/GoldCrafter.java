package com.jinxed.goldcrafter;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Element;
import net.minecraft.client.gui.ParentElement;
import net.minecraft.client.gui.screen.dialog.DialogScreen;
import net.minecraft.client.gui.screen.ingame.CraftingScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * Gold Apple Crafter for Minecraft 1.21.11 (client side).
 * <ul>
 * <li>F7 in a crafting table: gold blocks -> ingots -> golden apples, a full stack per craft.</li>
 * <li>Out of gold/apples: collects from your fulfilled /orders.</li>
 * <li>Still short of gold: places a competitive Block of Gold buy order (top price + outbid, never above your max).</li>
 * <li>Inventory full: lists full golden apple stacks with /ah sell.</li>
 * <li>F10: settings and margin calculator. F6 in a menu: save its layout.</li>
 * </ul>
 */
public final class GoldCrafter implements ClientModInitializer {
    static final KeyBinding.Category CATEGORY = KeyBinding.Category.create(Identifier.of("goldcrafter", "main"));
    static final int SETTLE_DELAY = 3;
    static final int RESULT = 0, CENTER = 5;
    /** Click.slot value meaning "recipe book craft-all"; Click.button indexes Product.recipeIds. */
    static final int RECIPE_CLICK = -2;
    static final int[] RING = {1, 2, 3, 4, 6, 7, 8, 9};
    /** Free slots kept for ingots from one stack of blocks (9) plus golden apple output (2). */
    static final int RESERVED_SLOTS = 11;
    static final long MENU_TIMEOUT_MS = 12_000;
    /** A menu must look the same for this many ticks before it is read (servers fill menus a moment after opening). */
    static final int MENU_SETTLE_TICKS = 8;
    /** Before deciding an order's Collect chest is empty, it must have been open (or untouched since our last click) this long. */
    static final long EMPTY_CONFIRM_MS = 2_500;
    static long collectQuietSince;

    enum Mode {
        CRAFT,
        // restock from /orders
        CLOSE, OPEN_ORDERS, MAIN_MENU, YOUR_ORDERS, EDIT_ORDER, COLLECT, CANCEL_EMPTY_CONFIRM, CANCEL_EMPTY_DONE, REOPEN_TABLE, WAIT_TABLE,
        // /ah sell
        SELL_CLOSE, SELL_PRICE_COMMAND, SELL_PRICE_READ, SELL_AH_OPEN, SELL_AH_MAIN, SELL_AH_YOURS, SELL_SETTLE, SELL_HOLD, SELL_OPEN_INV, SELL_SWAP, SELL_CLOSE_INV, SELL_COMMAND, SELL_CONFIRM, SELL_WAIT,
        SHOP_AH_COMMAND, SHOP_AH_READ, SHOP_OPEN, SHOP_FILL, SHOP_CHECK, SHOP_RETURN, SHOP_DONE, SELL_WAIT_ROOM,
        // buy order for gold blocks
        ORDER_AH_COMMAND, ORDER_BALANCE, ORDER_AH_READ, ORDER_COMMAND, ORDER_READ, ORDER_OPEN_ORDERS, ORDER_MAIN, ORDER_YOURS, ORDER_EDIT_CHECK, ORDER_CANCEL_CONFIRM, ORDER_CANCEL_DONE,
        DIALOG_SEARCH, DIALOG_RESULTS, DIALOG_AMOUNT, DIALOG_PRICE, DIALOG_REVIEW, DIALOG_DONE,
        WAIT_FOR_GOLD,
        // dashboard "Refresh net worth": /bal, Your Orders, AH Your Items in one go
        WORTH_ORDERS, WORTH_ORDERS_MAIN, WORTH_YOURS, WORTH_AH, WORTH_AH_MAIN, WORTH_AH_YOURS,
        // price-check planner for any craftable item
        PLAN_COMMAND, PLAN_READ
    }

    /** expect: 0 = nothing to check, 1 = item now on the cursor, 2 = target slot now filled. */
    record Click(int slot, int button, SlotActionType type, int expect) {
        Click(int slot, int button, SlotActionType type) { this(slot, button, type, 0); }
    }

    // ---- human-style clicking (mouse moves to the slot, click, then wait for the server to confirm)
    static Click pendingClick;
    static String verifyFingerprint = "";
    static int verifyStable, clickFails;
    static final java.util.Random RNG = new java.util.Random();
    static java.lang.reflect.Field screenX, screenY;

    /** HandledScreen's protected x/y (left/top of the menu), looked up once with the runtime field names. */
    static int[] menuOrigin(HandledScreen<?> s) {
        try {
            if (screenX == null) {
                var r = FabricLoader.getInstance().getMappingResolver();
                String owner = "net.minecraft.class_465";
                Class<?> cls = HandledScreen.class;
                screenX = find(cls, r.mapFieldName("intermediary", owner, "field_2776", "I"), "x");
                screenY = find(cls, r.mapFieldName("intermediary", owner, "field_2800", "I"), "y");
            }
            return new int[]{screenX.getInt(s), screenY.getInt(s)};
        } catch (Exception e) { return null; }
    }

    static java.lang.reflect.Field find(Class<?> cls, String runtime, String dev) throws Exception {
        java.lang.reflect.Field f;
        try { f = cls.getDeclaredField(runtime); } catch (NoSuchFieldException e) { f = cls.getDeclaredField(dev); }
        f.setAccessible(true);
        return f;
    }

    /** GUI coordinates of a slot's centre in the open menu, or null. */
    static double[] slotPoint(MinecraftClient c, int slotId) {
        if (!(c.currentScreen instanceof HandledScreen<?> hs)) return null;
        ScreenHandler h = hs.getScreenHandler();
        if (slotId < 0 || slotId >= h.slots.size()) return null;
        int[] o = menuOrigin(hs);
        if (o == null) return null;
        Slot sl = h.getSlot(slotId);
        return new double[]{o[0] + sl.x + 8, o[1] + sl.y + 8};
    }

    static boolean mouseClick(Click k) { return settings.humanClicks && k.type() == SlotActionType.PICKUP && k.slot() >= 0; }

    /** Glide the real cursor toward the point; true once it is there. */
    static boolean moveMouseToward(MinecraftClient c, double[] target) {
        double scale = c.getWindow().getScaleFactor();
        double gx = c.mouse.getX() / scale, gy = c.mouse.getY() / scale;
        double dx = target[0] - gx, dy = target[1] - gy, dist = Math.hypot(dx, dy);
        if (dist < 1.5) return true;
        double step = Math.max(6, dist * (0.45 + RNG.nextDouble() * 0.2));
        double f = Math.min(1, step / dist);
        double nx = gx + dx * f, ny = gy + dy * f;
        org.lwjgl.glfw.GLFW.glfwSetCursorPos(c.getWindow().getHandle(), nx * scale, ny * scale);
        return Math.hypot(target[0] - nx, target[1] - ny) < 1.5;
    }

    static String handlerFingerprint(ScreenHandler h) {
        StringBuilder b = new StringBuilder(h.syncId + ":" + h.getCursorStack().getCount() + h.getCursorStack().getItem());
        for (Slot sl : h.slots) { ItemStack st = sl.getStack(); b.append(st.isEmpty() ? "-" : st.getCount() + "" + st.getItem().hashCode()).append(','); }
        return b.toString();
    }

    static Settings settings;
    static KeyBinding toggle, dump, config, planner;
    static boolean running;
    static Mode mode = Mode.CRAFT;
    static int target, cooldown, stalls, lastSignature, goldenAtStart, sold, ordersPlaced;
    static final Deque<Click> queue = new ArrayDeque<>();
    static long stepStart, waitUntil;
    static String lastFingerprint = "";
    static int stableTicks;

    // restock
    static BlockHitResult table;
    static final List<Item> toFetch = new ArrayList<>();
    static int goldTarget, appleTarget, orderIndex, ordersOfItem;
    static boolean fetchedSomething;
    // selling
    static int sellNeedFree, goldenBeforeSell;
    static boolean resentSell;
    /** Chat said "You listed 64 Golden Apple for ...". */
    static volatile boolean listedConfirmed;
    /** Chat said "You have too many listed items" (the stack came back). */
    static volatile boolean tooManyListed;
    /** Golden apples sold through /sell this run, cheapest AH stack seen, apples put in the Sell chest. */
    static int shopSold, shopMoved;
    static long ahCheapestStack = -1;
    /** Inventory trips in a row that didn't put a full stack on the hotbar (stops a swap loop). */
    static int invTrips;
    static boolean restockAfterSell;
    // ordering
    static long topLow, topHigh, bid;
    /** Set when chat says one of our orders was outbid: re-check orders right away instead of waiting. */
    static volatile boolean outbid;
    static volatile boolean nothingToCollect;
    static int orderAmount;
    /** Old gold order being cancelled before outbidding: its price and the money still reserved in it. */
    static long[] cancelPrice;
    static long cancelRefund;
    static int cancels;
    static long balanceAsked, refundsThisRound;
    /** Refunds from cancels in this round: {time the Confirm click was queued, amount}. */
    static final List<long[]> roundRefunds = new ArrayList<>();
    static long cancelConfirmAt;
    /** This order check came after a 60s wait; gold arrived during the last restock; highest price of ours cancelled this round. */
    static boolean fromWait, goldFetched;
    /** Edit Order shows the collect chest even when empty: we click it once to find out. */
    static boolean chestProbed;
    static long escalateFloor;
    /** Selling golden apples while waiting for gold: come back to the wait afterwards. */
    static boolean sellReturnToWait;
    static long sellRetryAt;
    /** Just finished selling while waiting: check /orders straight away instead of sitting out the rest of the wait. */
    static boolean checkOrdersNow;
    /** When we last placed an order per item: an order younger than REBID_MIN_MS is never cancelled for being empty or outbid by ourselves. */
    static final java.util.Map<Item, Long> orderPlacedAt = new java.util.HashMap<>();
    static final long REBID_MIN_MS = 60_000;
    static boolean orderOldEnough(Item item) { Long t = orderPlacedAt.get(item); return t == null || System.currentTimeMillis() - t >= REBID_MIN_MS; }
    /** Gold orders we saw in Your Orders just before cancelling one (to verify it really disappeared). */
    static int goldOrdersBeforeCancel = -1;
    /** Free /ah listing slots (gray glass in Your Items) and pages checked. */
    static int ahFree, ahPages;
    /** Smart pricing: cheapest competing stack on /ah, our own listing prices, and the price chosen for this trip. */
    static long marketCheapestStack = -1, listPriceNow = -1;
    static final List<Long> ourListings = new ArrayList<>();
    /** When the AH last turned us away (full / too many listings): bids then follow what /sell pays. */
    static long ahFullAt;
    static boolean shopTriedThisTrip;
    /** /sell trip opened to COMPARE against the AH (only one stack goes in first); go back to the AH after it. */
    static boolean shopCompare, shopToAh;
    /** How old a remembered /sell price may be before it is read again. */
    static final long SHOP_PRICE_MAX_AGE = 30 * 60_000L;
    static long runStartedAt;
    /** Stacks still to move from the main inventory onto empty hotbar slots: {from slot, hotbar index}. */
    static final Deque<int[]> hotbarMoves = new ArrayDeque<>();

    /** What one stack would list for on the AH right now (smart price estimate, or the fixed price). */
    static long estimateAhStack() {
        try {
            if (settings.smartPricing && marketCheapestStack > 0) {
                long floor = (long) Math.ceil(settings.costPerApple(settings.costBasis()) / (1 - settings.appliedMargin() / 100) * Product.stack() / 100.0) * 100;
                return Math.max(floor, marketCheapestStack - Settings.money(settings.undercutBy));
            }
            return Settings.money(settings.sellPrice);
        } catch (Exception e) { return -1; }
    }

    @Override public void onInitializeClient() {
        settings = Settings.load();
        toggle = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.goldcrafter.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F7, CATEGORY));
        dump = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.goldcrafter.dump", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F6, CATEGORY));
        config = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.goldcrafter.config", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F10, CATEGORY));
        planner = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.goldcrafter.planner", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F4, CATEGORY));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggle.wasPressed()) {
                if (running) stop(client, "Stopped.");
                else say(client, "Open a crafting table (while looking at it), then press F7 inside it.", true);
            }
            while (planner.wasPressed()) { if (!running) client.setScreen(new PlannerScreen()); else say(client, "Stop the run (F7) before using the planner.", true); }
            while (config.wasPressed()) {
                if (running) stop(client, "Stopped to open settings.");
                client.setScreen(new GoldConfigScreen());
            }
            try { tick(client); } catch (Exception e) { stop(client, "Stopped after an error: " + e.getMessage()); }
            try { Service.tick(client); RemoteServer.tickCapture(client); } catch (Exception e) { Service.log("Service error: " + e.getMessage()); }
        });
        Service.init();
        RemoteServer.start();
        HudElementRegistry.addLast(Identifier.of("goldcrafter", "panel"), (context, tickCounter) -> HudPanel.render(context));
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) Service.onChat(message.getString());
            if (!running || overlay) return;
            String m = Settings.plain(message.getString()); // lower case, small caps -> normal letters
            if (m.contains("no items to collect")) nothingToCollect = true;
            if (m.contains("outbid")) outbid = true;
            if (m.contains("you listed") && m.contains(Product.name().toLowerCase())) listedConfirmed = true;
            if (m.contains("too many listed items")) tooManyListed = true;
        });
        ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> {
            if (!(screen instanceof HandledScreen<?> hs)) return;
            ScreenKeyboardEvents.afterKeyPress(screen).register((s, input) -> {
                if (dump.matchesKey(input)) dumpMenu(client, hs);
                else if (toggle.matchesKey(input)) {
                    if (running) stop(client, "Stopped.");
                    else if (screen instanceof CraftingScreen) start(client);
                }
            });
            ScreenMouseEvents.beforeMouseClick(screen).register((s, click) -> {
                if (running) stop(client, "Stopped because you clicked in a menu.");
            });
        });
    }

    // ================================================================ helpers

    static void say(MinecraftClient c, String msg, boolean actionBar) {
        if (!actionBar) Service.log(msg);
        // Quiet chat: without Chat debug, messages go to the action bar and the log (stops still go to chat, see stop()).
        boolean chat = !actionBar && settings != null && settings.chatDebug;
        if (c.player != null) c.player.sendMessage(Text.literal("[Gold Crafter] " + msg), !chat);
    }

    /** Always in chat (run stopped, errors). */
    static void sayChat(MinecraftClient c, String msg) {
        Service.log(msg);
        if (c.player != null) c.player.sendMessage(Text.literal("[Gold Crafter] " + msg), false);
    }

    static int invCount(MinecraftClient c, Item item) {
        int n = 0;
        for (int i = 0; i < 36; i++) { ItemStack s = c.player.getInventory().getStack(i); if (s.isOf(item)) n += s.getCount(); }
        return n;
    }

    static int invSlots(MinecraftClient c, Item item) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (c.player.getInventory().getStack(i).isOf(item)) n++;
        return n;
    }

    static int invFree(MinecraftClient c) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (c.player.getInventory().getStack(i).isEmpty()) n++;
        return n;
    }

    /** Gold on hand, counted in ingots (blocks x 9 + loose ingots). */
    /** Primary ingredient on hand in ingredient units (ingots for golden apples, counting blocks). */
    static int goldIngots(MinecraftClient c) { return (int) Math.min(Integer.MAX_VALUE, Product.primaryUnits(c)); }

    static boolean isPlayerSlot(MinecraftClient c, Slot s) { return s.inventory == c.player.getInventory(); }

    static CraftingScreenHandler handler(MinecraftClient c) { return ((CraftingScreen) c.currentScreen).getScreenHandler(); }

    static int count(ScreenHandler h, MinecraftClient c, Item item) {
        int n = 0;
        for (Slot s : h.slots) if (isPlayerSlot(c, s) && s.getStack().isOf(item)) n += s.getStack().getCount();
        return n;
    }

    static int biggest(ScreenHandler h, MinecraftClient c, Item item) {
        int best = -1, size = 0;
        for (Slot s : h.slots) {
            ItemStack st = s.getStack();
            if (isPlayerSlot(c, s) && st.isOf(item) && st.getCount() > size) { best = s.id; size = st.getCount(); }
        }
        return best;
    }

    static int emptySlot(ScreenHandler h, MinecraftClient c) {
        for (Slot s : h.slots) if (isPlayerSlot(c, s) && !s.hasStack()) return s.id;
        return -1;
    }

    static List<String> lore(ItemStack st) {
        List<String> out = new ArrayList<>();
        var lore = st.get(DataComponentTypes.LORE);
        if (lore != null) for (Text t : lore.lines()) out.add(t.getString());
        return out;
    }

    /** Price range of the first lore line matching the filter (e.g. "each"), or null. */
    static long[] lorePrice(ItemStack st, String mustContain) {
        for (String line : lore(st)) if (mustContain == null || line.toLowerCase().contains(mustContain)) { long[] r = Settings.shownRange(line); if (r != null) return r; }
        return null;
    }

    static void setMode(Mode m) { mode = m; stepStart = System.currentTimeMillis(); stableTicks = 0; lastFingerprint = ""; }

    static boolean timedOut(long now) { return now - stepStart > MENU_TIMEOUT_MS; }

    static void closeMenu(MinecraftClient c) { if (c.currentScreen != null) { c.player.closeHandledScreen(); c.setScreen(null); } cooldown = 10; }

    // ================================================================ start / stop / tick

    static void start(MinecraftClient c) {
        if (c.player == null || !(c.currentScreen instanceof CraftingScreen)) return;
        settings = Settings.load();
        // Fresh /bal at the start of every run (net worth, and the order maths), unless one was just read.
        if (!Service.scoreFresh() && System.currentTimeMillis() - Service.balanceAt > 30_000 && !Service.balancePending()) Service.checkBalance(c);
        Item want = Product.parseItem(settings.productId);
        String why = Product.resolve(c, want == null ? Items.GOLDEN_APPLE : want, settings.buyAs);
        if (why != null) { say(c, why, false); return; }
        if (!Product.classic() && settings.primaryIngredient != null) Product.promote(settings.primaryIngredient);
        settings.primaryPerUnit = Product.primaryPerUnit(); settings.productStack = Product.stack(); settings.primaryBuyId = Product.id(Product.primaryBuy()); settings.save();
        outbid = false; nothingToCollect = false; lastWaitMessage = ""; fromWait = false; sellReturnToWait = false; sellRetryAt = 0; checkOrdersNow = false;
        orderRound.clear(); roundNext = false; shopCompare = false; shopToAh = false; invTrips = 0; runStartedAt = System.currentTimeMillis();
        running = true; setMode(Mode.CRAFT); queue.clear(); pendingClick = null; clickFails = 0; target = 0; cooldown = 0; stalls = 0; lastSignature = 0; sold = 0; ordersPlaced = 0; shopSold = 0;
        goldenAtStart = invCount(c, Product.product);
        table = null; priceOnly = false;
        if (c.crosshairTarget instanceof BlockHitResult hit && c.world != null
                && c.world.getBlockState(hit.getBlockPos()).isOf(Blocks.CRAFTING_TABLE)) table = hit;
        if (table == null) table = Service.savedTable(c); // remote start / resume after rejoin
        if (table != null) Service.rememberTable(table.getBlockPos());
        say(c, table != null ? "Running (restock, orders and selling on). F7 or Esc to stop."
                             : "Crafting only - look at the table when pressing F7 to enable restock/orders/selling.", true);
    }

    static void stop(MinecraftClient c, String reason) {
        if (!running) return;
        running = false; queue.clear(); pendingClick = null; target = 0; mode = Mode.CRAFT;
        int made = c.player == null || priceOnly ? 0 : Math.max(0, invCount(c, Product.product) - goldenAtStart + sold * Product.stack() + shopSold);
        Service.runEnded(made, sold, ordersPlaced);
        if (priceOnly) { priceOnly = false; say(c, reason, false); return; }
        sayChat(c, reason + (made > 0 ? " Crafted " + made + " " + Product.name() + "." : "") + (sold > 0 ? " Listed " + sold + " stacks." : "")
            + (ordersPlaced > 0 ? " Placed " + ordersPlaced + " buy orders." : ""));
    }

    static void tick(MinecraftClient c) {
        if (!running) return;
        if (c.player == null || c.interactionManager == null || c.getNetworkHandler() == null) { stop(c, "Disconnected."); return; }
        if (cooldown > 0) { cooldown--; return; }
        if (pendingClick != null) {
            // Wait until the menu has stopped changing (server confirmed or corrected it), then check the click stuck.
            ScreenHandler h = c.player.currentScreenHandler;
            String fp = handlerFingerprint(h);
            if (!fp.equals(verifyFingerprint)) { verifyFingerprint = fp; verifyStable = 0; return; }
            if (++verifyStable < settings.verifyTicks) return;
            Click done = pendingClick; pendingClick = null;
            boolean ok = switch (done.expect()) {
                case 1 -> !h.getCursorStack().isEmpty();
                case 2 -> done.slot() >= 0 && done.slot() < h.slots.size() && h.getSlot(done.slot()).hasStack();
                case 3 -> { boolean any = false; for (int g = 1; g <= 9 && g < h.slots.size(); g++) any |= h.getSlot(g).hasStack(); yield any; }
                default -> true;
            };
            if (!ok) {
                queue.clear(); target = 0; lastSignature = 0;
                if (++clickFails >= 5) { stop(c, "Clicks keep getting undone by the server (anti-cheat?). Try raising Ticks between clicks in F10."); return; }
                say(c, "A click didn't stick (server undid it) - re-checking the table and trying again.", true);
                cooldown = 10 + clickFails * 10;
                return;
            }
            clickFails = 0;
            int gap = Math.max(settings.clickIntervalTicks, 1);
            cooldown = queue.isEmpty() ? SETTLE_DELAY : gap + (settings.humanClicks ? RNG.nextInt(3) : 0);
            return;
        }
        if (!queue.isEmpty()) {
            Click next = queue.peek();
            ScreenHandler h = c.player.currentScreenHandler;
            if (next.slot() == RECIPE_CLICK) {
                // Recipe book "craft all": the server fills the grid itself (a normal vanilla action).
                queue.poll();
                c.interactionManager.clickRecipe(h.syncId, Product.recipeIds.get(next.button()), true);
                pendingClick = next; verifyFingerprint = ""; verifyStable = 0;
                return;
            }
            if (settings.humanClicks) {
                double[] p = mouseClick(next) ? slotPoint(c, next.slot()) : null;
                if (p != null && !moveMouseToward(c, p)) return; // still gliding to the slot
                queue.poll();
                if (p != null) {
                    net.minecraft.client.gui.Click click = new net.minecraft.client.gui.Click(p[0], p[1], new net.minecraft.client.input.MouseInput(next.button(), 0));
                    c.currentScreen.mouseClicked(click, false);
                    if (c.currentScreen != null) c.currentScreen.mouseReleased(click);
                } else {
                    c.interactionManager.clickSlot(h.syncId, next.slot(), next.button(), next.type(), c.player);
                }
                pendingClick = next; verifyFingerprint = ""; verifyStable = 0;
                return;
            }
            for (int i = 0; i < settings.clicksPerTick && !queue.isEmpty(); i++) {
                Click k = queue.poll();
                c.interactionManager.clickSlot(c.player.currentScreenHandler.syncId, k.slot(), k.button(), k.type(), c.player);
            }
            cooldown = queue.isEmpty() ? SETTLE_DELAY : settings.clickIntervalTicks - 1;
            return;
        }
        long now = System.currentTimeMillis();
        if (mode == Mode.CRAFT) {
            if (!(c.currentScreen instanceof CraftingScreen)) { stop(c, "Crafting table closed."); return; }
            plan(c, handler(c));
        } else if (mode.ordinal() >= Mode.PLAN_COMMAND.ordinal()) Planner.tick(c, now);
        else if (mode.ordinal() >= Mode.ORDER_AH_COMMAND.ordinal()) orderTick(c, now);
        else if (mode.ordinal() >= Mode.SELL_CLOSE.ordinal()) sellTick(c, now);
        else restockTick(c, now);
    }

    // ================================================================ crafting

    static int ringMin(CraftingScreenHandler h) {
        int min = 64;
        for (int r : RING) { ItemStack st = h.getSlot(r).getStack(); min = Math.min(min, st.isOf(Items.GOLD_INGOT) ? st.getCount() : 0); }
        return min;
    }

    static int gridCount(CraftingScreenHandler h, int slot, Item item) {
        ItemStack st = h.getSlot(slot).getStack();
        return st.isOf(item) ? st.getCount() : 0;
    }

    /** Queue clicks that bring grid slot `gridSlot` up to `want` of `item`, using whole inventory stacks (merges cap at 64). */
    static boolean fillSlot(MinecraftClient c, CraftingScreenHandler h, Item item, int gridSlot, int want, int[] have) {
        int k = gridCount(h, gridSlot, item);
        while (k < want) {
            int src = -1;
            for (int i = 0; i < have.length; i++) if (have[i] > 0 && (src < 0 || have[i] > have[src])) src = i;
            if (src < 0) return false;
            int moved = Math.min(64 - k, have[src]);
            queue.add(new Click(src, 0, SlotActionType.PICKUP, 1));      // pick up: must land on the cursor
            queue.add(new Click(gridSlot, 0, SlotActionType.PICKUP, 2)); // put down: grid slot must be filled
            have[src] -= moved; k += moved;
            if (have[src] > 0) queue.add(new Click(src, 0, SlotActionType.PICKUP));
        }
        return true;
    }

    static int[] stacksOf(MinecraftClient c, CraftingScreenHandler h, Item item) {
        int[] have = new int[h.slots.size()];
        for (Slot sl : h.slots) if (isPlayerSlot(c, sl) && sl.getStack().isOf(item)) have[sl.id] = sl.getStack().getCount();
        return have;
    }

    static void plan(MinecraftClient c, CraftingScreenHandler h) {
        if (!Product.classic()) { planRecipe(c, h); return; }
        if (!h.getCursorStack().isEmpty()) {
            int empty = emptySlot(h, c);
            if (empty < 0) { stop(c, "Inventory is full and an item is on the cursor."); return; }
            queue.add(new Click(empty, 0, SlotActionType.PICKUP));
            return;
        }
        int blocks = count(h, c, Items.GOLD_BLOCK), ingots = count(h, c, Items.GOLD_INGOT);
        int apples = count(h, c, Items.APPLE), golden = count(h, c, Product.product);
        int signature = Objects.hash(blocks, ingots, apples, golden, ringMin(h), gridCount(h, CENTER, Items.APPLE), target,
            h.getSlot(1).getStack().getCount());
        if (signature == lastSignature) {
            if (++stalls >= 6) { stop(c, "No progress - is your inventory full?"); return; }
        } else stalls = 0;
        lastSignature = signature;

        if (target == 0) {
            boolean gridBusy = false;
            for (int i = 1; i <= 9; i++) if (h.getSlot(i).hasStack()) { queue.add(new Click(i, 0, SlotActionType.QUICK_MOVE)); gridBusy = true; }
            if (gridBusy) return;
            // Full crafts only: 8 stacks of ingots + 1 stack of apples. Never a partial batch.
            if (apples < 64) { restock(c, apples == 0 ? "Out of apples." : "Less than a full stack of apples (" + apples + ") - not crafting a partial batch."); return; }
            int wanted = 64;
            if (ingots < wanted * 8 && blocks > 0) {
                int src = biggest(h, c, Items.GOLD_BLOCK);
                int partialRoom = 0;
                for (Slot sl : h.slots) if (isPlayerSlot(c, sl) && sl.getStack().isOf(Items.GOLD_INGOT)) partialRoom += 64 - sl.getStack().getCount();
                int needFree = Math.max(0, (int) Math.ceil((h.getSlot(src).getStack().getCount() * 9 - partialRoom) / 64.0));
                if (invFree(c) < needFree) { sellForRoom(c, needFree, false, "No room for more gold ingots."); return; }
                queue.add(new Click(src, 0, SlotActionType.PICKUP, 1));
                queue.add(new Click(1, 0, SlotActionType.PICKUP, 2));
                queue.add(new Click(RESULT, 0, SlotActionType.QUICK_MOVE));
                return;
            }
            if (ingots < wanted * 8) { restock(c, ingots == 0 ? "Out of gold." : "Less than 8 stacks of gold ingots (" + ingots + ") - not crafting a partial batch."); return; }
            target = 64;
            int goldenRoom = invFree(c) * 64;
            for (Slot sl : h.slots) if (isPlayerSlot(c, sl) && sl.getStack().isOf(Product.product)) goldenRoom += 64 - sl.getStack().getCount();
            if (goldenRoom < target) { target = 0; sellForRoom(c, 1, false, "No room for golden apples."); return; }
        }

        int ring = ringMin(h);
        if (ring < target && ingots > 0) {
            if (target == 64) {
                // Whole craft in one burst: 8 ingot stacks, the apples, then shift-click the result.
                int[] have = stacksOf(c, h, Items.GOLD_INGOT);
                boolean full = true;
                for (int r : RING) if (!fillSlot(c, h, Items.GOLD_INGOT, r, 64, have)) { full = false; break; }
                if (full && fillSlot(c, h, Items.APPLE, CENTER, 64, stacksOf(c, h, Items.APPLE))) {
                    queue.add(new Click(RESULT, 0, SlotActionType.QUICK_MOVE)); target = 0;
                }
                return;
            } else if (ingots >= 8) {
                int src = biggest(h, c, Items.GOLD_INGOT);
                queue.add(new Click(src, 0, SlotActionType.PICKUP));
                queue.add(new Click(src, 0, SlotActionType.PICKUP_ALL));
                queue.add(new Click(-999, ScreenHandler.packQuickCraftData(0, 0), SlotActionType.QUICK_CRAFT));
                for (int r : RING) queue.add(new Click(r, ScreenHandler.packQuickCraftData(1, 0), SlotActionType.QUICK_CRAFT));
                queue.add(new Click(-999, ScreenHandler.packQuickCraftData(2, 0), SlotActionType.QUICK_CRAFT));
                queue.add(new Click(src, 0, SlotActionType.PICKUP));
                return;
            }
        }
        int want = Math.min(target, ring);
        if (gridCount(h, CENTER, Items.APPLE) < want && apples > 0) { fillSlot(c, h, Items.APPLE, CENTER, want, stacksOf(c, h, Items.APPLE)); return; }
        if (ring == 0 || gridCount(h, CENTER, Items.APPLE) == 0) { target = 0; return; }
        queue.add(new Click(RESULT, 0, SlotActionType.QUICK_MOVE));
        target = 0;
    }

    /** Any crafting-table product: recipe-book craft-all, decompress bought forms (blocks -> ingots -> nuggets). */
    static void planRecipe(MinecraftClient c, CraftingScreenHandler h) {
        if (!h.getCursorStack().isEmpty()) {
            int empty = emptySlot(h, c);
            if (empty < 0) { stop(c, "Inventory is full and an item is on the cursor."); return; }
            queue.add(new Click(empty, 0, SlotActionType.PICKUP));
            return;
        }
        StringBuilder sig = new StringBuilder();
        for (Product.Need n : Product.needs) for (Item f : n.forms().keySet()) sig.append(invCount(c, f)).append(',');
        sig.append(invCount(c, Product.product)).append(h.getSlot(1).getStack().getCount());
        int signature = sig.toString().hashCode();
        if (signature == lastSignature) { if (++stalls >= 6) { stop(c, "No progress - is your inventory full?"); return; } } else stalls = 0;
        lastSignature = signature;
        // Leftovers in the grid go back to the inventory first.
        boolean gridBusy = false;
        for (int i = 1; i <= 9; i++) if (h.getSlot(i).hasStack()) { queue.add(new Click(i, 0, SlotActionType.QUICK_MOVE)); gridBusy = true; }
        if (gridBusy) return;
        if (Product.craftsReady(c) > 0) {
            int room = invFree(c) * Product.stack();
            for (Slot sl : h.slots) if (isPlayerSlot(c, sl) && sl.getStack().isOf(Product.product)) room += Product.stack() - sl.getStack().getCount();
            if (room < Product.perCraft) { sellForRoom(c, 1, false, "No room for " + Product.name() + "."); return; }
            queue.add(new Click(RECIPE_CLICK, Product.recipeIndex(Product.recipe), SlotActionType.PICKUP, 3));
            queue.add(new Click(RESULT, 0, SlotActionType.QUICK_MOVE));
            return;
        }
        // Not enough raw ingredient: decompress a bought form (e.g. Block of Gold -> 9 Gold Ingots) if we hold one.
        for (Product.Need n : Product.needs) {
            if (invCount(c, n.ingredient()) >= n.perCraft()) continue;
            for (int i = n.chain().size() - 1; i >= 0; i--) {
                Product.Step st = n.chain().get(i);
                int from = invCount(c, st.from());
                if (from == 0) continue;
                int needFree = (int) Math.ceil(Math.min(st.from().getMaxCount(), from) * (double) st.out() / st.to().getMaxCount());
                if (invFree(c) < needFree) { sellForRoom(c, needFree, false, "No room to unpack " + Product.name(st.from()) + "."); return; }
                queue.add(new Click(RECIPE_CLICK, Product.recipeIndex(st.recipe()), SlotActionType.PICKUP, 3));
                queue.add(new Click(RESULT, 0, SlotActionType.QUICK_MOVE));
                return;
            }
        }
        Product.Need shortest = null;
        for (Product.Need n : Product.needs) if (Product.units(c, n) < n.perCraft()) { shortest = n; break; }
        restock(c, "Out of " + (shortest == null ? "ingredients" : Product.name(shortest.ingredient())) + ".");
    }

    // ================================================================ /orders restock

    static void restock(MinecraftClient c, String why) {
        if (table == null) { stop(c, why + " (Restock is off: look at the crafting table when you press F7.)"); return; }
        int budget = invFree(c) - RESERVED_SLOTS;
        for (Product.Need n : Product.needs) budget += invSlots(c, n.buy());
        if (budget < 3) { sellForRoom(c, invFree(c) + 3 - budget, true, why + " Inventory too full to restock."); return; }
        // Share the free slots between the bought items in proportion to how many stacks one craft uses.
        double weights = 0;
        for (Product.Need n : Product.needs) weights += (double) n.perCraft() / n.ratio() / n.buy().getMaxCount();
        fetchTargets.clear();
        toFetch.clear(); orderIndex = 0;
        for (Product.Need n : Product.needs) {
            double w = (double) n.perCraft() / n.ratio() / n.buy().getMaxCount();
            int stacks = Math.max(1, (int) Math.floor(budget * w / weights));
            fetchTargets.put(n.buy(), stacks * n.buy().getMaxCount());
            if (have(c, n.buy()) < fetchTarget(n.buy()) - (n.buy().getMaxCount() - 1)) toFetch.add(n.buy());
        }
        fetchedSomething = false; goldFetched = false; fetchedItems.clear();
        restockCancels = 0; cancelEmptyPending = false; ordersBeforeEmptyCancel = -1; emptyCancelItem = null;
        if (toFetch.isEmpty()) {
            Next n = nextStep(c);
            if (n == Next.CRAFT) { setMode(Mode.REOPEN_TABLE); return; }
            if (n == Next.ORDER) { say(c, why + " Checking " + Product.name(orderItem) + " orders...", true); setMode(Mode.ORDER_AH_COMMAND); return; }
            stop(c, why); return;
        }
        say(c, why + " Restocking from /orders...", true);
        setMode(Mode.CLOSE);
    }

    static final java.util.Map<Item, Integer> fetchTargets = new java.util.HashMap<>();
    /** Restock: something was collected from the order being looked at (if not, it is empty and gets cancelled). */
    static boolean collectedFromOrder, cancelEmptyPending;
    /** Empty orders cancelled during this restock (capped), and the item count seen before the last one (to verify it went). */
    static int restockCancels, ordersBeforeEmptyCancel = -1;
    static Item emptyCancelItem;
    /** Price and money still reserved in the order being looked at (for the cancel message and bookkeeping). */
    static long[] visitPrice;
    static long visitRefund, visitDelivered;
    /** The order being looked at is completed or cancelled (never cancelled again). */
    static boolean visitDone;

    /**
     * Cost tracking from Your Orders: the "a/b Delivered" count of each order only goes up, so every rise is
     * items bought at that order's price (collecting doesn't lower it). Feeds the gold and apple cost basis.
     */
    static void noteDelivered(GenericContainerScreenHandler g) {
        java.util.Map<String, long[]> page = new java.util.LinkedHashMap<>(); // key -> {delivered, each}
        java.util.Map<String, String> itemOf = new java.util.HashMap<>();
        int end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
        for (int i = 0; i < end; i++) {
            ItemStack st = g.getSlot(i).getStack();
            long[] p = st.isEmpty() ? null : lorePrice(st, "each");
            if (p == null) continue;
            long delivered = -1;
            for (String line : lore(st)) { long[] d = Settings.deliveredOf(line); if (d != null) delivered = d[0]; }
            if (delivered < 0) continue;
            String id = Product.id(st.getItem());
            long last = id.equals(Product.id(Product.primaryBuy())) ? settings.lastOrderPrice : settings.lastOtherPrices.getOrDefault(id, 0L);
            long each = last >= p[0] && last <= p[1] ? last : (p[0] + p[1]) / 2; // the shown price is rounded: use our bid when it fits
            String key = id + "@" + p[0];
            long[] v = page.computeIfAbsent(key, k -> new long[]{0, each});
            v[0] += delivered;
            itemOf.put(key, id);
        }
        boolean changed = false;
        for (var e : page.entrySet()) {
            long now = e.getValue()[0];
            Long prev = settings.orderDeliveredSeen.get(e.getKey());
            long before = prev == null ? 0 : prev;
            if (now > before) settings.addDelivered(itemOf.get(e.getKey()), now - before, e.getValue()[1]);
            if (prev == null || now != prev) { settings.orderDeliveredSeen.put(e.getKey(), now); changed = true; }
        }
        while (settings.orderDeliveredSeen.size() > 200) settings.orderDeliveredSeen.remove(settings.orderDeliveredSeen.keySet().iterator().next());
        if (changed) settings.save();
    }

    /** Lowest per-stack price that still keeps your margin (AH listings never go below it). -1 if unknown. */
    static long marginFloorStack() {
        try { return (long) Math.ceil(settings.costPerApple(settings.costBasis()) / (1 - settings.appliedMargin() / 100) * Product.stack() / 100.0) * 100; }
        catch (Exception e) { return -1; }
    }

    /** Not selling now (price below your margin): hold the items and try again later. */
    static void holdProduct(MinecraftClient c, String why, long now) {
        closeMenu(c);
        if (sellReturnToWait) {
            sellReturnToWait = false; sellRetryAt = now + 10 * 60_000L;
            say(c, why + " Holding the " + Product.name() + ", trying again in 10 min.", false);
            setMode(Mode.WAIT_FOR_GOLD);
            return;
        }
        waitUntil = now + Math.max(60, settings.orderRecheckSeconds) * 1000L;
        say(c, why + " Holding the " + Product.name() + ", trying again in " + Math.max(60, settings.orderRecheckSeconds) + "s.", false);
        setMode(Mode.SELL_WAIT_ROOM);
    }
    static final int MAX_RESTOCK_CANCELS = 6;

    /** Empty orders are only cancelled when the mod will place a new one for that item. */
    static boolean mayCancelEmpty(Item item) {
        return settings.autoOrder && (item == Product.primaryBuy() || settings.autoOrderOthers) && orderOldEnough(item);
    }

    /** The order just opened had nothing to collect. Nothing came out of it this visit, so it is empty: cancel it first. */
    static void orderLooksEmpty(MinecraftClient c) {
        Item item = toFetch.get(0);
        if (collectedFromOrder || visitDone || !mayCancelEmpty(item) || restockCancels >= MAX_RESTOCK_CANCELS) { collectDone(c); return; }
        GenericContainerScreenHandler g = menu(c);
        if (g != null && title(c).contains("edit")) {
            // Still on Edit Order ("You have no items to collect"): cancel right here. No Cancel button (e.g. completed) = leave it.
            int cancel = slotNamed(g, "Cancel");
            if (cancel >= 0) cancelEmptyOrder(c, item, cancel); else collectDone(c);
            return;
        }
        // We're on the (empty) Collect screen: go back to this order's Edit Order page and cancel it there.
        cancelEmptyPending = true;
        setMode(Mode.CLOSE);
    }

    static void cancelEmptyOrder(MinecraftClient c, Item item, int cancelSlot) {
        restockCancels++;
        ordersBeforeEmptyCancel = ordersOfItem; emptyCancelItem = item;
        say(c, "Your " + Product.name(item) + " order is empty - cancelling it before checking the next one.", true);
        queue.add(new Click(cancelSlot, 0, SlotActionType.PICKUP));
        setMode(Mode.CANCEL_EMPTY_CONFIRM);
    }
    static int fetchTarget(Item item) { return fetchTargets.getOrDefault(item, 0); }
    /** How much of a bought item we hold, counting what was already decompressed (ingots count as 1/9 block). */
    static int have(MinecraftClient c, Item item) {
        for (Product.Need n : Product.needs) if (n.buy() == item) {
            int perBuy = n.forms().getOrDefault(item, 1);
            return (int) (Product.units(c, n) / Math.max(1, perBuy));
        }
        return invCount(c, item);
    }

    static GenericContainerScreenHandler menu(MinecraftClient c) {
        return c.currentScreen instanceof HandledScreen<?> && c.player.currentScreenHandler instanceof GenericContainerScreenHandler g ? g : null;
    }

    static String title(MinecraftClient c) { return c.currentScreen == null ? "" : c.currentScreen.getTitle().getString().toLowerCase(); }

    static boolean settled(MinecraftClient c, GenericContainerScreenHandler g) {
        StringBuilder b = new StringBuilder(g.syncId + "|" + title(c));
        for (int i = 0; i < g.getRows() * 9; i++) { ItemStack s = g.getSlot(i).getStack(); b.append('|').append(Registries.ITEM.getId(s.getItem())).append(s.getCount()); }
        String fp = b.toString();
        if (!fp.equals(lastFingerprint)) { lastFingerprint = fp; stableTicks = 0; return false; }
        return ++stableTicks >= MENU_SETTLE_TICKS;
    }

    /** Menu slot (not the player's inventory) with the n-th (0-based) stack of the item; skips a 6-row menu's control row. */
    static int findInMenu(GenericContainerScreenHandler g, Item item, boolean skipControlRow, int nth) {
        int end = g.getRows() * 9 - (skipControlRow && g.getRows() == 6 ? 9 : 0);
        for (int i = 0; i < end; i++) if (g.getSlot(i).getStack().isOf(item) && nth-- == 0) return i;
        return -1;
    }

    static int countInMenu(GenericContainerScreenHandler g, Item item) {
        int n = 0, end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
        for (int i = 0; i < end; i++) if (g.getSlot(i).getStack().isOf(item)) n++;
        return n;
    }

    /** Menu slot whose item is named exactly `name` (e.g. "Cancel", "Confirm", "Your Items"), or -1. */
    static int slotNamed(GenericContainerScreenHandler g, String name) {
        for (int i = 0; i < g.getRows() * 9; i++) { ItemStack st = g.getSlot(i).getStack(); if (!st.isEmpty() && st.getName().getString().strip().equalsIgnoreCase(name)) return i; }
        return -1;
    }

    /** Money still reserved in one of our orders: price x (ordered - delivered), from its "a/b Delivered" lore. 0 if unknown. */
    static long reservedIn(ItemStack order) {
        long[] price = lorePrice(order, "each");
        if (price == null || completedOrder(order)) return 0; // completed / cancelled: nothing reserved any more
        for (String line : lore(order)) {
            long[] d = Settings.deliveredOf(line);
            if (d != null) return Math.max(0, price[0] * Math.max(0, d[1] - d[0]));
        }
        return 0;
    }

    /** A finished order ("Order Completed", or everything delivered) can still be collected but is no longer bidding. */
    static boolean completedOrder(ItemStack st) {
        for (String line : lore(st)) {
            String l = line.toLowerCase();
            if (l.contains("order completed") || l.contains("order canceled") || l.contains("order cancelled")) return true; // collectable, not bidding
            long[] d = Settings.deliveredOf(line);
            if (d != null && d[1] > 0 && d[0] >= d[1]) return true;
        }
        return false;
    }

    /** Our still-active orders of an item in Your Orders (completed ones skipped). */
    static int activeOrders(GenericContainerScreenHandler g, Item item) {
        int n = 0, end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
        for (int i = 0; i < end; i++) { ItemStack st = g.getSlot(i).getStack(); if (st.isOf(item) && !completedOrder(st)) n++; }
        return n;
    }

    static int firstActiveOrder(GenericContainerScreenHandler g, Item item) {
        int end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
        for (int i = 0; i < end; i++) { ItemStack st = g.getSlot(i).getStack(); if (st.isOf(item) && !completedOrder(st)) return i; }
        return -1;
    }

    /** The "next page" button in a menu's bottom-right corner (an arrow, or anything named Next), or -1. */
    static int nextPageSlot(GenericContainerScreenHandler g) {
        int last = g.getRows() * 9 - 1;
        ItemStack st = g.getSlot(last).getStack();
        if (st.isEmpty()) return -1;
        String name = st.getName().getString().toLowerCase();
        if (name.contains("back") || name.contains("prev")) return -1;
        return st.isOf(Items.ARROW) || name.contains("next") ? last : -1;
    }

    /** Highest "each" price among the orders of `item` on this page (the server lists other items like Enchanted Golden Apple too). */
    static long[] topOrderOnPage(GenericContainerScreenHandler g, Item item) {
        long[] best = null;
        int end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
        for (int i = 0; i < end; i++) {
            ItemStack st = g.getSlot(i).getStack();
            if (!st.isOf(item)) continue;
            long[] r = lorePrice(st, "each");
            if (r != null && (best == null || r[1] > best[1])) best = r;
        }
        return best;
    }

    static int bottomRowChest(GenericContainerScreenHandler g) {
        for (int i = g.getRows() * 9 - 9; i < g.getRows() * 9; i++) if (g.getSlot(i).getStack().isOf(Items.CHEST)) return i;
        return -1;
    }

    /** Finished one order's Collect screen: try the next order of the same item, else move on. */
    static void collectDone(MinecraftClient c) {
        Item item = toFetch.get(0);
        if (orderIndex + 1 < ordersOfItem && have(c, item) < fetchTarget(item) - 63) { orderIndex++; setMode(Mode.CLOSE); return; }
        orderIndex = 0;
        toFetch.remove(0);
        if (!toFetch.isEmpty()) { setMode(Mode.CLOSE); return; }
        afterRestock(c);
    }

    /** All collecting done: order more gold if short, otherwise go back to crafting. */
    static void afterRestock(MinecraftClient c) {
        switch (nextStep(c)) {
            case CRAFT -> setMode(Mode.REOPEN_TABLE);
            case ORDER -> setMode(Mode.ORDER_AH_COMMAND);
            case WAIT -> waitForGold(c, "Out of " + missingName(c) + " - waiting for deliveries" + (settings.autoOrder && !settings.autoOrderOthers && !Product.primaryShort(c) ? " (Order apples/others is off)." : "."));
        }
    }

    enum Next { CRAFT, ORDER, WAIT }

    /**
     * Spend what is in the inventory first: craft while anything can be made; only order the main ingredient
     * when IT is what ran out (never because another ingredient, like apples, is missing).
     */
    static Next nextStep(MinecraftClient c) {
        if (Product.readyToCraft(c)) return Next.CRAFT;
        if (!settings.autoOrder) return Next.WAIT;
        // One order round covers EVERY short ingredient: gold first, then apples (both can be short at once).
        orderRound.clear(); roundNext = false;
        if (Product.primaryShort(c)) orderRound.add(Product.primaryBuy());
        if (settings.autoOrderOthers)
            for (Product.Need n : Product.needs)
                if (n != Product.primary() && Product.units(c, n) < Product.batchNeed(n) && !orderRound.contains(n.buy())) orderRound.add(n.buy());
        if (orderRound.isEmpty()) return Next.WAIT;
        orderItem = orderRound.poll();
        return Next.ORDER;
    }

    /** Sum of the "a/b Delivered" counts of every order of `item` in Your Orders. */
    static long deliveredSum(GenericContainerScreenHandler g, Item item) {
        long delivered = 0;
        int end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
        for (int i = 0; i < end; i++) {
            ItemStack st = g.getSlot(i).getStack();
            if (!st.isOf(item)) continue;
            for (String line : lore(st)) { long[] d = Settings.deliveredOf(line); if (d != null) delivered += d[0]; }
        }
        return delivered;
    }

    static void rememberDelivered(GenericContainerScreenHandler g) {
        for (Product.Need n : Product.needs) deliveredSeen.put(n.buy(), deliveredSum(g, n.buy()));
    }

    /** Friendly name of what the bot is doing (HUD and dashboard). */
    static String activity() {
        if (!running) return "Idle";
        if (mode.name().startsWith("WORTH_")) return "Refreshing net worth";
        if (priceOnly) return mode.ordinal() >= Mode.PLAN_COMMAND.ordinal() ? "Analyzing prices" : "Checking prices";
        String m = mode.name();
        if (mode == Mode.CRAFT) return "Crafting " + Product.name();
        if (mode == Mode.WAIT_FOR_GOLD) return "Waiting for deliveries";
        if (mode == Mode.SELL_WAIT_ROOM) return "Holding " + Product.name() + " (retry soon)";
        if (m.startsWith("SHOP_")) return "Selling with /sell";
        if (m.startsWith("SELL_")) return "Selling on /ah";
        if (m.startsWith("ORDER_") || m.startsWith("DIALOG_")) return "Ordering " + Product.name(orderItem);
        if (mode == Mode.REOPEN_TABLE || mode == Mode.WAIT_TABLE) return "Back to the table";
        return "Collecting from /orders";
    }

    static String missingName(MinecraftClient c) {
        for (Product.Need n : Product.needs) if (Product.units(c, n) < Product.batchNeed(n)) return Product.name(n.ingredient());
        return "ingredients";
    }

    static void restockTick(MinecraftClient c, long now) {
        switch (mode) {
            case CLOSE -> { closeMenu(c); setMode(Mode.OPEN_ORDERS); }
            case OPEN_ORDERS -> { c.getNetworkHandler().sendChatCommand("orders"); setMode(Mode.MAIN_MENU); }
            case MAIN_MENU, YOUR_ORDERS, EDIT_ORDER, COLLECT -> {
                if (mode == Mode.COLLECT && nothingToCollect) { nothingToCollect = false; orderLooksEmpty(c); return; }
                if (timedOut(now)) {
                    if (mode == Mode.EDIT_ORDER || mode == Mode.COLLECT) { say(c, "An order didn't respond - skipping it.", false); collectDone(c); return; }
                    stop(c, "The /orders menu didn't respond (" + mode + "). Nothing else was clicked."); return;
                }
                GenericContainerScreenHandler g = menu(c);
                String t = title(c);
                if (g == null || !t.startsWith("orders")) return;
                boolean right = switch (mode) {
                    case MAIN_MENU -> !t.contains("->");
                    case YOUR_ORDERS -> t.contains("your");
                    case EDIT_ORDER -> t.contains("edit");
                    default -> t.contains("coll");
                };
                if (!right || !settled(c, g)) return;
                Item item = toFetch.get(0);
                switch (mode) {
                    case MAIN_MENU -> {
                        int chest = bottomRowChest(g);
                        if (chest < 0) { stop(c, "Couldn't find the Your Orders chest in /orders."); return; }
                        queue.add(new Click(chest, 0, SlotActionType.PICKUP));
                        setMode(Mode.YOUR_ORDERS);
                    }
                    case YOUR_ORDERS -> {
                        ordersOfItem = countInMenu(g, item);
                        if (ordersBeforeEmptyCancel >= 0 && emptyCancelItem == item) {
                            // Check the empty order we cancelled is really gone; if not, step past it instead of looping.
                            if (ordersOfItem >= ordersBeforeEmptyCancel) { say(c, "That empty " + Product.name(item) + " order is still listed - skipping it.", false); orderIndex++; cancelEmptyPending = false; }
                            ordersBeforeEmptyCancel = -1;
                        }
                        int order = findInMenu(g, item, true, orderIndex);
                        if (order < 0) { say(c, "No " + item.getName().getString() + " order to collect from.", true); orderIndex = ordersOfItem; cancelEmptyPending = false; collectDone(c); return; }
                        Service.noteOrders(g);
                        rememberDelivered(g); // what we see now is about to be collected: not "new" for the order check
                        ItemStack picked = g.getSlot(order).getStack();
                        visitPrice = lorePrice(picked, "each"); visitRefund = reservedIn(picked); visitDone = completedOrder(picked);
                        long delivered = 0;
                        for (String line : lore(picked)) { long[] d = Settings.deliveredOf(line); if (d != null) delivered += d[0]; }
                        if (cancelEmptyPending && delivered > visitDelivered) {
                            // Something was delivered since it looked empty: collect it instead of cancelling.
                            cancelEmptyPending = false;
                            say(c, "New " + Product.name(item) + " arrived in that order - collecting instead of cancelling.", true);
                        }
                        visitDelivered = delivered;
                        collectedFromOrder = false;
                        queue.add(new Click(order, 0, SlotActionType.PICKUP));
                        setMode(Mode.EDIT_ORDER);
                    }
                    case EDIT_ORDER -> {
                        int cancel = slotNamed(g, "Cancel");
                        if (cancelEmptyPending) {
                            // Came back to cancel this order (it was empty on the Collect screen).
                            cancelEmptyPending = false;
                            if (cancel < 0) { say(c, "No Cancel button on that " + Product.name(item) + " order - leaving it.", false); collectDone(c); return; }
                            cancelEmptyOrder(c, item, cancel); return;
                        }
                        int chest = findInMenu(g, Items.CHEST, false, 0);
                        if (chest < 0) {
                            if (cancel >= 0) { orderLooksEmpty(c); return; } // no collect chest at all: the order is empty
                            stop(c, "Couldn't find the collect chest in Edit Order."); return;
                        }
                        nothingToCollect = false;
                        queue.add(new Click(chest, 0, SlotActionType.PICKUP));
                        setMode(Mode.COLLECT);
                    }
                    default -> {
                        int slot = findInMenu(g, item, true, 0);
                        if (have(c, item) >= fetchTarget(item) - 63 || invFree(c) <= RESERVED_SLOTS - 2) { collectDone(c); return; }
                        if (slot < 0) {
                            // Looks empty: double-check - give the server time to fill the chest before moving on.
                            if (now - Math.max(stepStart, collectQuietSince) < EMPTY_CONFIRM_MS) { stableTicks = 0; lastFingerprint = ""; return; }
                            orderLooksEmpty(c); return;
                        }
                        collectQuietSince = now; collectedFromOrder = true;
                        queue.add(new Click(slot, 0, SlotActionType.QUICK_MOVE));
                        fetchedSomething = true;
                        if (item == Product.primaryBuy()) goldFetched = true;
                        fetchedItems.add(item);
                        stableTicks = 0; lastFingerprint = "";
                    }
                }
            }
            case CANCEL_EMPTY_CONFIRM -> {
                if (timedOut(now)) { say(c, "The cancel screen didn't open - leaving that order.", false); ordersBeforeEmptyCancel = -1; collectDone(c); return; }
                GenericContainerScreenHandler g = menu(c);
                if (g == null || !title(c).contains("cancel") || !settled(c, g)) return;
                int confirm = slotNamed(g, "Confirm");
                if (confirm < 0) { say(c, "No Confirm button on the cancel screen - leaving that order.", false); ordersBeforeEmptyCancel = -1; collectDone(c); return; }
                queue.add(new Click(confirm, 0, SlotActionType.PICKUP));
                setMode(Mode.CANCEL_EMPTY_DONE);
            }
            case CANCEL_EMPTY_DONE -> {
                if (!title(c).contains("cancel") && (c.currentScreen == null || title(c).contains("your") || title(c).contains("edit"))) {
                    Item item = toFetch.get(0);
                    Service.cancelsTotal++; Service.noteOrderCancelled(visitRefund);
                    settings.orderSpent = Math.max(0, settings.orderSpent - visitRefund); settings.save();
                    say(c, "Cancelled your empty " + Product.name(item) + " order" + (visitPrice != null ? " ($" + Settings.fmt(visitPrice[0]) + "+ each)" : "")
                        + (visitRefund > 0 ? ", ~$" + Settings.fmt(visitRefund) + " returned" : "") + ". A new top order is placed after collecting.", false);
                    // The next order of this item has moved into the cancelled one's place: look at the same position again.
                    if (orderIndex < ordersOfItem - 1 && have(c, item) < fetchTarget(item) - 63) { setMode(Mode.CLOSE); return; }
                    ordersBeforeEmptyCancel = -1;
                    orderIndex = 0; toFetch.remove(0);
                    if (!toFetch.isEmpty()) { setMode(Mode.CLOSE); return; }
                    afterRestock(c);
                } else if (now - stepStart > 5000) { say(c, "Cancel wasn't confirmed - check /orders. Moving on.", false); ordersBeforeEmptyCancel = -1; collectDone(c); }
            }
            case REOPEN_TABLE -> {
                if (c.currentScreen != null) { closeMenu(c); return; }
                boolean canCraft = Product.readyToCraft(c);
                if (!canCraft) {
                    if (settings.autoOrder) { waitForGold(c, "Not enough gold or apples to craft yet."); return; }
                    stop(c, "Your orders had nothing to collect."); return;
                }
                if (c.world == null || !c.world.getBlockState(table.getBlockPos()).isOf(Blocks.CRAFTING_TABLE)
                        || c.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(table.getBlockPos())) > 4.5 * 4.5) {
                    stop(c, "The crafting table is out of reach. Press F7 in it to continue."); return;
                }
                c.interactionManager.interactBlock(c.player, Hand.MAIN_HAND, table);
                setMode(Mode.WAIT_TABLE);
            }
            case WAIT_TABLE -> {
                if (c.currentScreen instanceof CraftingScreen) {
                    setMode(Mode.CRAFT); target = 0; stalls = 0; lastSignature = 0; cooldown = SETTLE_DELAY;
                    say(c, "Back to crafting.", true);
                } else if (now - stepStart > 5000) stop(c, "The crafting table didn't open. Press F7 in it to continue.");
            }
            default -> {}
        }
    }

    // ================================================================ /ah sell when the inventory is full

    static int fullGoldenSlot(MinecraftClient c) {
        int sel = c.player.getInventory().getSelectedSlot();
        ItemStack held = c.player.getInventory().getStack(sel);
        if (held.isOf(Product.product) && held.getCount() == Product.stack()) return sel;
        for (int i = 0; i < 36; i++) { ItemStack s = c.player.getInventory().getStack(i); if (s.isOf(Product.product) && s.getCount() == Product.stack()) return i; }
        return -1;
    }

    /** Hotbar slot to receive a golden apple stack: an empty one, else one without a tool/weapon, else the selected one. */
    static int hotbarTarget(MinecraftClient c) {
        var inv = c.player.getInventory();
        for (int i = 0; i < 9; i++) if (inv.getStack(i).isEmpty()) return i;
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getStack(i);
            boolean tool = st.isDamageable() || st.getMaxCount() == 1;
            if (!tool) return i;
        }
        return inv.getSelectedSlot();
    }

    static boolean holdingFullGolden(MinecraftClient c) {
        ItemStack held = c.player.getMainHandStack();
        return held.isOf(Product.product) && held.getCount() == Product.stack();
    }

    static void sellForRoom(MinecraftClient c, int needFree, boolean thenRestock, String why) {
        if (!settings.autoSell || table == null || fullGoldenSlot(c) < 0) {
            stop(c, why + (fullGoldenSlot(c) < 0 ? " No full " + Product.name() + " stacks to sell." : !settings.autoSell ? " (Auto-sell is off.)" : " (Look at the table when pressing F7 to allow selling.)"));
            return;
        }
        sellNeedFree = Math.min(36, needFree); restockAfterSell = thenRestock;
        say(c, why + " Selling " + Product.name() + " (whichever of /ah and /sell pays more)...", true);
        setMode(Mode.SELL_CLOSE);
    }

    /** Done listing (all stacks listed, or the AH is full): carry on if there is now room, otherwise stop. */
    static void sellFinished(MinecraftClient c, String why) {
        if (sellReturnToWait) {
            sellReturnToWait = false; sellRetryAt = System.currentTimeMillis() + 60_000;
            closeMenu(c);
            // Don't sit out the rest of the wait: gold may have been delivered while we were selling.
            checkOrdersNow = true;
            say(c, why + " Checking /orders for gold now.", false);
            setMode(Mode.WAIT_FOR_GOLD);
            return;
        }
        if (invFree(c) < sellNeedFree) {
            stop(c, why + " Not enough inventory room to keep going" + (why.contains("full") ? " (/sell isn't set up yet - send me /sell screenshots)." : "."));
            return;
        }
        say(c, why + " Listed " + sold + " stacks this run.", false);
        if (restockAfterSell) restock(c, "Made room.");
        else setMode(Mode.REOPEN_TABLE);
    }

    /** Highest price per bought primary item that keeps the margin, against the price we can really sell at. */
    static long maxBid() {
        double sell = settings.sellPerApple();
        // While the AH is turning us away, what /sell pays is the realistic exit price.
        if (System.currentTimeMillis() - ahFullAt < 30 * 60_000L && settings.lastShopPayEach > 0) sell = Math.min(sell, settings.lastShopPayEach);
        long fromMargin = (long) Math.floor((sell * (1 - settings.appliedMargin() / 100) - settings.apple()) / settings.primaryPerUnit);
        return Math.min(Settings.money(settings.maxGoldPrice), fromMargin);
    }

    /** Smart pricing: just under the cheapest competitor, matching our own cheapest listing, never below the margin floor. */
    static void pickListPrice(MinecraftClient c) {
        listPriceNow = -1;
        if (!settings.smartPricing || marketCheapestStack <= 0) return;
        long floor;
        try { floor = (long) Math.ceil(settings.costPerApple(settings.costBasis()) / (1 - settings.appliedMargin() / 100) * Product.stack() / 100.0) * 100; }
        catch (Exception e) { return; }
        long undercut; try { undercut = Settings.money(settings.undercutBy); } catch (Exception e) { undercut = 1000; }
        long price = Settings.chooseListPrice(marketCheapestStack, ourListings, floor, undercut);
        String note = price == floor && floor > marketCheapestStack - undercut ? "your margin floor (the cheapest, $" + Settings.fmt(marketCheapestStack) + ", is below it)"
            : price == marketCheapestStack ? "matching your own cheapest listing" : "just under the cheapest ($" + Settings.fmt(marketCheapestStack) + ")";
        listPriceNow = price;
        say(c, "Listing at $" + Settings.fmt(price) + " per stack - " + note + ".", false);
    }

    static String listArg() { return listPriceNow > 0 ? String.valueOf(listPriceNow) : settings.sellPrice; }
    static String listShown() { return listPriceNow > 0 ? Settings.fmt(listPriceNow) : settings.sellPrice; }

    // ---------------------------------------------------------------- /sell (server shop) when the AH is full

    /** AH full or rejecting listings: check prices, then /sell only if the shop payout keeps your margin. */
    static void shopFallback(MinecraftClient c, String why) {
        tooManyListed = false; ahFullAt = System.currentTimeMillis(); shopCompare = false; shopToAh = false;
        if (invCount(c, Product.product) == 0) { sellFinished(c, why); return; }
        say(c, why + " Checking whether /sell is profitable...", false);
        setMode(Mode.SHOP_AH_COMMAND);
    }

    /** Container slots of the Sell chest (not the player's inventory), excluding the green confirm pane. */
    static int shopEnd(GenericContainerScreenHandler g) { return g.getRows() * 9 - 1; }

    static boolean isConfirmPane(ItemStack st) { return st.isOf(Items.LIME_STAINED_GLASS_PANE) || st.isOf(Items.GREEN_STAINED_GLASS_PANE); }

    /** Put everything in the Sell chest back into the inventory (closing it might sell what is inside). */
    static boolean queueReturn(GenericContainerScreenHandler g) {
        boolean any = false;
        for (int i = 0; i < shopEnd(g); i++) if (g.getSlot(i).hasStack()) { queue.add(new Click(i, 0, SlotActionType.QUICK_MOVE)); any = true; }
        return any;
    }

    static void shopTick(MinecraftClient c, long now) {
        switch (mode) {
            case SHOP_AH_COMMAND -> {
                closeMenu(c);
                ahCheapestStack = -1;
                c.getNetworkHandler().sendChatCommand(settings.ahPriceCommand);
                setMode(Mode.SHOP_AH_READ);
            }
            case SHOP_AH_READ -> {
                GenericContainerScreenHandler g = menu(c);
                if (timedOut(now)) { setMode(Mode.SHOP_OPEN); return; } // AH price is informational here
                if (g == null || title(c).startsWith("orders") || !settled(c, g)) return;
                int end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
                for (int i = 0; i < end; i++) {
                    ItemStack st = g.getSlot(i).getStack();
                    long[] r = st.isOf(Product.product) ? lorePrice(st, null) : null;
                    if (r != null) { long stack = Math.round(r[0] * (double) Product.stack() / st.getCount()); if (ahCheapestStack < 0 || stack < ahCheapestStack) ahCheapestStack = stack; }
                }
                Service.recordStackPrice(ahCheapestStack);
                setMode(Mode.SHOP_OPEN);
            }
            case SHOP_OPEN -> {
                closeMenu(c);
                c.getNetworkHandler().sendChatCommand("sell");
                setMode(Mode.SHOP_FILL);
            }
            case SHOP_FILL -> {
                if (timedOut(now)) { if (shopCompare) { shopCompare = false; say(c, "/sell didn't open - listing on the AH instead.", false); setMode(Mode.SELL_AH_OPEN); return; } stop(c, "/sell didn't open. Nothing sold."); return; }
                GenericContainerScreenHandler g = menu(c);
                if (g == null || !title(c).startsWith("sell") || !settled(c, g)) return;
                for (int i = 0; i < shopEnd(g); i++) if (g.getSlot(i).hasStack()) {
                    // Something is already in the Sell chest: hand it all back and don't sell.
                    shopToAh = shopCompare; queueReturn(g); setMode(Mode.SHOP_RETURN); say(c, "The Sell chest wasn't empty - returning items, not selling.", false); return;
                }
                if (!isConfirmPane(g.getSlot(shopEnd(g)).getStack())) { if (shopCompare) { shopCompare = false; closeMenu(c); setMode(Mode.SELL_AH_OPEN); return; } stop(c, "Couldn't find the green sell pane. Nothing sold."); return; }
                // Comparing with the AH: put ONE full stack in to read the price. Otherwise every stack goes in.
                shopMoved = 0;
                for (Slot sl : g.slots) {
                    if (!isPlayerSlot(c, sl) || !sl.getStack().isOf(Product.product)) continue;
                    if (shopCompare && sl.getStack().getCount() < Product.stack()) continue;
                    queue.add(new Click(sl.id, 0, SlotActionType.QUICK_MOVE)); shopMoved += sl.getStack().getCount();
                    if (shopCompare) break;
                }
                if (shopMoved == 0) { closeMenu(c); if (shopCompare) { shopCompare = false; setMode(Mode.SELL_AH_OPEN); } else sellFinished(c, "Nothing to put in the Sell chest."); return; }
                setMode(Mode.SHOP_CHECK);
            }
            case SHOP_CHECK -> {
                if (timedOut(now)) { GenericContainerScreenHandler g = menu(c); if (g != null) queueReturn(g); shopToAh = shopCompare; setMode(Mode.SHOP_RETURN); return; }
                GenericContainerScreenHandler g = menu(c);
                if (g == null || !title(c).startsWith("sell") || !settled(c, g)) return;
                // Only golden apples may be in there, and the shop payout must be readable from their tooltip.
                long payEach = -1; int inChest = 0;
                for (int i = 0; i < shopEnd(g); i++) {
                    ItemStack st = g.getSlot(i).getStack();
                    if (st.isEmpty()) continue;
                    if (!st.isOf(Product.product)) { shopToAh = shopCompare; queueReturn(g); setMode(Mode.SHOP_RETURN); say(c, "Something other than " + Product.name() + " got into the Sell chest - returning everything.", false); return; }
                    inChest += st.getCount();
                    long[] r = null;
                    for (String line : lore(st)) { long[] x = Settings.shownRange(line); if (x != null) { r = x; if (line.toLowerCase().contains("each")) break; } }
                    if (r == null) continue;
                    boolean each = false;
                    for (String line : lore(st)) if (line.toLowerCase().contains("each")) each = true;
                    long per = each ? r[0] : r[0] / Math.max(1, st.getCount()); // conservative: lowest reading
                    if (payEach < 0 || per < payEach) payEach = per;
                }
                if (inChest == 0) { if (shopCompare) { shopToAh = true; setMode(Mode.SHOP_RETURN); return; } sellFinished(c, "No " + Product.name() + " went into the Sell chest."); return; }
                if (payEach > 0) { settings.lastShopPayEach = payEach; settings.lastShopReadAt = now; settings.save(); Service.recordShopPrice(payEach); }
                if (payEach <= 0) { shopToAh = shopCompare; queueReturn(g); setMode(Mode.SHOP_RETURN); say(c, "Couldn't read the /sell price from the tooltip - returning them, not selling.", false); return; }
                double cost; try { cost = settings.costPerApple(settings.costBasis()); } catch (Exception e) { shopToAh = shopCompare; queueReturn(g); setMode(Mode.SHOP_RETURN); return; }
                double margin = (payEach - cost) / payEach * 100;
                long ahStack = estimateAhStack(), shopStack = payEach * Product.stack();
                String info = String.format("/sell pays $%s each ($%s/stack), AH about $%s/stack, your cost $%s each -> /sell margin %.1f%%",
                    Settings.fmt(payEach), Settings.fmt(shopStack), ahStack > 0 ? Settings.fmt(ahStack) : ahCheapestStack > 0 ? Settings.fmt(ahCheapestStack) : "?", Settings.fmt(Math.round(cost)), margin);
                if (margin < settings.appliedMargin()) {
                    say(c, info + " - below your " + settings.appliedMargin() + "% minimum, not using /sell.", false);
                    shopToAh = shopCompare;
                    queueReturn(g); setMode(Mode.SHOP_RETURN);
                    return;
                }
                if (shopCompare) {
                    if (ahStack > shopStack) {
                        say(c, info + " - the AH pays more, listing there.", false);
                        shopToAh = true; queueReturn(g); setMode(Mode.SHOP_RETURN);
                        return;
                    }
                    // /sell wins: put the rest in too, then this check runs again (margin re-read) and sells.
                    shopCompare = false; shopMoved = inChest;
                    for (Slot sl : g.slots) if (isPlayerSlot(c, sl) && sl.getStack().isOf(Product.product)) queue.add(new Click(sl.id, 0, SlotActionType.QUICK_MOVE));
                    say(c, info + " - /sell pays at least as much as the AH, selling everything there.", false);
                    setMode(Mode.SHOP_CHECK);
                    return;
                }
                say(c, info + " - selling " + inChest + " " + Product.name() + ".", false);
                shopMoved = inChest;
                queue.add(new Click(shopEnd(g), 0, SlotActionType.PICKUP));
                setMode(Mode.SHOP_DONE);
            }
            case SHOP_RETURN -> {
                GenericContainerScreenHandler g = menu(c);
                if (g != null && title(c).startsWith("sell")) {
                    if (!settled(c, g)) return;
                    if (queueReturn(g)) return; // still something inside: keep taking it out
                    closeMenu(c);
                }
                // Compared and the AH pays more (or /sell couldn't be read): list on the AH now.
                if (shopToAh) { shopToAh = false; shopCompare = false; setMode(Mode.SELL_AH_OPEN); return; }
                // Nothing sold: wait, then try the AH again (listings may have sold by then).
                if (sellReturnToWait) {
                    sellReturnToWait = false; sellRetryAt = now + 10 * 60_000L;
                    if (settings.autoOrder) waitUntil = now; // check orders now: buy gold at a price that works with /sell
                    say(c, "Not selling now - holding the " + Product.name() + ", trying again in 10 min. Back to waiting for deliveries.", false);
                    setMode(Mode.WAIT_FOR_GOLD);
                    return;
                }
                waitUntil = now + Math.max(60, settings.orderRecheckSeconds) * 1000L;
                say(c, "Holding the " + Product.name() + ". Trying the AH again in " + Math.max(60, settings.orderRecheckSeconds) + "s.", false);
                setMode(Mode.SELL_WAIT_ROOM);
            }
            case SHOP_DONE -> {
                GenericContainerScreenHandler g = menu(c);
                int left = 0;
                if (g != null && title(c).startsWith("sell")) for (int i = 0; i < shopEnd(g); i++) if (g.getSlot(i).getStack().isOf(Product.product)) left += g.getSlot(i).getStack().getCount();
                if (g == null || !title(c).startsWith("sell") || left == 0) {
                    shopSold += shopMoved;
                    Service.noteShopSale(shopMoved, settings.lastShopPayEach);
                    if (g != null) closeMenu(c);
                    sellFinished(c, "Sold " + shopMoved + " " + Product.name() + " with /sell ($" + Settings.fmt(shopMoved * settings.lastShopPayEach) + ").");
                } else if (timedOut(now)) { queueReturn(g); setMode(Mode.SHOP_RETURN); say(c, "/sell didn't take the apples - returning them.", false); }
            }
            case SELL_WAIT_ROOM -> { if (now >= waitUntil) setMode(Mode.SELL_CLOSE); }
            default -> {}
        }
    }

    static void sellTick(MinecraftClient c, long now) {
        if (mode.ordinal() >= Mode.SHOP_AH_COMMAND.ordinal()) { shopTick(c, now); return; }
        switch (mode) {
            case SELL_CLOSE -> { closeMenu(c); ahFree = 0; resentSell = false; listPriceNow = -1; ourListings.clear(); shopTriedThisTrip = false; shopCompare = false; shopToAh = false; invTrips = 0; setMode(settings.smartPricing ? Mode.SELL_PRICE_COMMAND : Mode.SELL_AH_OPEN); }
            case SELL_PRICE_COMMAND -> { closeMenu(c); marketCheapestStack = -1; c.getNetworkHandler().sendChatCommand(settings.ahPriceCommand); setMode(Mode.SELL_PRICE_READ); }
            case SELL_PRICE_READ -> {
                GenericContainerScreenHandler g = menu(c);
                if (!timedOut(now)) {
                    if (g == null || title(c).startsWith("orders") || !settled(c, g)) return;
                    // Every listing's tooltip on the page: the cheapest stack is the one to beat.
                    int end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
                    for (int i = 0; i < end; i++) {
                        ItemStack st = g.getSlot(i).getStack();
                        long[] r = st.isOf(Product.product) ? lorePrice(st, null) : null;
                        if (r == null) continue;
                        long perStack = Math.round(r[0] * (double) Product.stack() / st.getCount());
                        if (marketCheapestStack < 0 || perStack < marketCheapestStack) marketCheapestStack = perStack;
                    }
                    Service.recordStackPrice(marketCheapestStack);
                }
                setMode(Mode.SELL_AH_OPEN);
            }
            case SELL_AH_OPEN -> {
                // Highest return first. /sell is checked when its price is unknown/old, or when it looks at least as good
                // as an AH listing; the final call is made in the Sell chest with the price it shows right then.
                if (!shopTriedThisTrip && fullGoldenSlot(c) >= 0) {
                    long ahStack = estimateAhStack(), shopStack = settings.lastShopPayEach * Product.stack();
                    boolean fresh = settings.lastShopPayEach > 0 && now - settings.lastShopReadAt < SHOP_PRICE_MAX_AGE;
                    if (!fresh || (ahStack > 0 && shopStack >= ahStack)) {
                        shopTriedThisTrip = true; shopCompare = true; shopToAh = false;
                        say(c, fresh ? "/sell pays $" + Settings.fmt(shopStack) + "/stack vs about $" + Settings.fmt(ahStack) + " on the AH - checking /sell."
                                     : "Checking what /sell pays right now (compared with about $" + Settings.fmt(ahStack) + "/stack on the AH)...", false);
                        setMode(Mode.SHOP_OPEN);
                        return;
                    }
                }
                closeMenu(c); ahPages = 0; c.getNetworkHandler().sendChatCommand("ah"); setMode(Mode.SELL_AH_MAIN);
            }
            case SELL_AH_MAIN -> {
                if (timedOut(now)) { stop(c, "/ah didn't open, so free listing slots couldn't be checked. Nothing listed."); return; }
                GenericContainerScreenHandler g = menu(c);
                String t = title(c);
                if (g == null || !t.startsWith("auction") || t.contains("->") || !settled(c, g)) return;
                int yours = slotNamed(g, "Your Items");
                if (yours < 0) { stop(c, "Couldn't find Your Items in /ah. Nothing listed."); return; }
                queue.add(new Click(yours, 0, SlotActionType.PICKUP));
                setMode(Mode.SELL_AH_YOURS);
            }
            case SELL_AH_YOURS -> {
                if (timedOut(now)) { stop(c, "Your Items didn't open. Nothing listed."); return; }
                GenericContainerScreenHandler g = menu(c);
                if (g == null || !title(c).contains("your") || !settled(c, g)) return;
                int free = 0, end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
                for (int i = 0; i < end; i++) {
                    ItemStack st = g.getSlot(i).getStack();
                    if (st.isOf(Items.GRAY_STAINED_GLASS_PANE) || st.isOf(Items.LIGHT_GRAY_STAINED_GLASS_PANE)) free++;
                    else if (st.isOf(Product.product)) { long[] r = lorePrice(st, null); if (r != null) ourListings.add(Math.round(r[0] * (double) Product.stack() / st.getCount())); }
                }
                { long v = 0; for (long l : ourListings) v += l; Service.listedValue = v; Service.listedStacksNow = ourListings.size(); Service.listedAt = now; }
                if (free > 0) {
                    ahFree = free; pickListPrice(c);
                    long listStack; try { listStack = listPriceNow > 0 ? listPriceNow : Settings.money(settings.sellPrice); } catch (Exception e) { listStack = -1; }
                    long floor = marginFloorStack();
                    if (listStack <= 0 || (floor > 0 && listStack < floor)) {
                        holdProduct(c, "AH price $" + Settings.fmt(listStack) + "/stack is below your " + settings.appliedMargin() + "% margin floor ($" + Settings.fmt(floor) + ") - not listing.", now);
                        return;
                    }
                    say(c, free + " free /ah listing slots.", true); closeMenu(c); setMode(Mode.SELL_SETTLE); return;
                }
                int next = g.getRows() * 9 - 1;
                if (g.getSlot(next).getStack().isOf(Items.ARROW) && ahPages++ < 20) { queue.add(new Click(next, 0, SlotActionType.PICKUP)); stableTicks = 0; lastFingerprint = ""; stepStart = now; return; }
                closeMenu(c);
                shopFallback(c, "Your /ah listing slots are full.");
            }
            case SELL_SETTLE -> {
                // The server can reopen a parent menu after we close Your Items - keep closing until nothing is open.
                if (c.currentScreen != null) { closeMenu(c); stableTicks = 0; if (now - stepStart > 8000) stop(c, "A menu keeps reopening - can't type /ah sell. Nothing listed."); return; }
                if (++stableTicks >= 6) setMode(Mode.SELL_HOLD);
            }
            case SELL_HOLD -> {
                // List EVERY full golden apple stack, so the inventory is free for gold and apples.
                int slot = fullGoldenSlot(c);
                if (slot < 0) { sellFinished(c, "All full " + Product.name() + " stacks sold or listed."); return; }
                if (ahFree <= 0) { setMode(Mode.SELL_AH_OPEN); return; } // used up the free slots we saw: look again
                if (slot < 9) {
                    // Already on the hotbar: just select it (scrolls through the stacks moved there).
                    invTrips = 0;
                    c.player.getInventory().setSelectedSlot(slot);
                    c.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(slot));
                    cooldown = SETTLE_DELAY;
                    setMode(Mode.SELL_COMMAND);
                    return;
                }
                // In the main inventory: open the inventory once and move stacks onto every EMPTY hotbar slot,
                // then sell them by scrolling the hotbar. No empty slot: swap one stack onto a non-tool slot.
                if (++invTrips > 4) { stop(c, "Couldn't move " + Product.name() + " onto the hotbar (the server keeps undoing it)."); return; }
                hotbarMoves.clear();
                var inv = c.player.getInventory();
                List<Integer> stacks = new ArrayList<>();
                for (int i = 9; i < 36; i++) { ItemStack st = inv.getStack(i); if (st.isOf(Product.product) && st.getCount() == Product.stack()) stacks.add(i); }
                int k = 0;
                for (int h = 0; h < 9 && k < stacks.size(); h++) if (inv.getStack(h).isEmpty()) hotbarMoves.add(new int[]{stacks.get(k++), h});
                if (hotbarMoves.isEmpty()) hotbarMoves.add(new int[]{slot, hotbarTarget(c)});
                setMode(Mode.SELL_OPEN_INV);
            }
            case SELL_OPEN_INV -> {
                c.setScreen(new net.minecraft.client.gui.screen.ingame.InventoryScreen(c.player));
                cooldown = 4;
                setMode(Mode.SELL_SWAP);
            }
            case SELL_SWAP -> {
                if (!(c.currentScreen instanceof net.minecraft.client.gui.screen.ingame.InventoryScreen)) {
                    if (now - stepStart > 3000) stop(c, "Couldn't open your inventory to move " + Product.name() + ".");
                    return;
                }
                // Player inventory menu: main slots 9-35 keep their index; the SWAP button is the hotbar slot (0-8).
                int[] mv = hotbarMoves.poll();
                if (mv != null) c.interactionManager.clickSlot(c.player.playerScreenHandler.syncId, mv[0], mv[1], SlotActionType.SWAP, c.player);
                cooldown = 5;
                if (hotbarMoves.isEmpty()) setMode(Mode.SELL_CLOSE_INV);
            }
            case SELL_CLOSE_INV -> {
                c.player.closeHandledScreen();
                c.setScreen(null);
                cooldown = SETTLE_DELAY;
                setMode(Mode.SELL_HOLD); // picks the first full stack now on the hotbar and selects it
            }
            case SELL_COMMAND -> {
                if (c.currentScreen != null) { setMode(Mode.SELL_SETTLE); return; }
                if (!holdingFullGolden(c)) { if (now - stepStart > 3000) stop(c, "Couldn't get a full stack of " + Product.name() + " into your hand."); return; }
                goldenBeforeSell = invCount(c, Product.product);
                listedConfirmed = false;
                tooManyListed = false;
                c.getNetworkHandler().sendChatCommand("ah sell " + listArg());
                setMode(Mode.SELL_CONFIRM);
            }
            case SELL_CONFIRM -> {
                if (timedOut(now)) { stop(c, "No sell confirmation appeared (auction limit reached?). Check chat."); return; }
                if (c.currentScreen instanceof HandledScreen<?> && !(c.currentScreen instanceof DialogScreen<?>)) {
                    // A chest menu opened instead of the Yes dialog: close it and type /ah sell once more (same stack, not sold yet).
                    if (!resentSell && invCount(c, Product.product) == goldenBeforeSell) { resentSell = true; say(c, "A menu got in the way - retrying /ah sell once.", true); setMode(Mode.SELL_SETTLE); return; }
                    stop(c, "A menu keeps opening instead of the sell confirmation. Nothing more listed."); return;
                }
                if (tooManyListed) { shopFallback(c, "Too many listed items on /ah."); return; }
                if (!(c.currentScreen instanceof DialogScreen<?> dialog)) return;
                String t = dialog.getTitle().getString().toLowerCase();
                if (!t.contains("sure you want to sell")) { stop(c, "Unexpected dialog: \"" + dialog.getTitle().getString() + "\". Nothing clicked."); return; }
                if (!holdingFullGolden(c)) { stop(c, "Held item changed before confirming. Nothing clicked."); return; }
                ButtonWidget yes = findButton(dialog.children(), "Yes");
                if (yes == null) return;
                press(yes);
                setMode(Mode.SELL_WAIT);
            }
            case SELL_WAIT -> {
                if (tooManyListed && !(c.currentScreen instanceof DialogScreen<?>)) { shopFallback(c, "Too many listed items on /ah."); return; }
                if ((listedConfirmed || invCount(c, Product.product) <= goldenBeforeSell - Product.stack()) && !(c.currentScreen instanceof DialogScreen<?>)) {
                    listedConfirmed = false;
                    sold++; ahFree--; resentSell = false;
                    try { Service.noteListed(listPriceNow > 0 ? listPriceNow : Settings.money(settings.sellPrice)); } catch (Exception ignored) {}
                    say(c, "Listed a stack of " + Product.name() + " for $" + listShown() + " (" + sold + " this run).", false);
                    cooldown = 10;
                    setMode(Mode.SELL_HOLD);
                } else if (timedOut(now)) stop(c, "Listing wasn't confirmed by the server. Check chat and /ah.");
            }
            default -> {}
        }
    }

    // ================================================================ dialog helpers

    static String label(ClickableWidget w) { return w.getMessage().getString().replaceAll("^[^A-Za-z0-9$]+", "").strip(); }

    /** Item buttons in the Choose Item dialog start with an icon, so match the end of the label ("Block of Raw Gold" does not match). */
    static ButtonWidget findItemButton(List<? extends Element> elements, String itemName) {
        // Several names can end the same way ("Apple", "Golden Apple"): the shortest label is the exact item.
        List<ButtonWidget> all = new ArrayList<>();
        collectButtons(elements, all);
        String want = itemName.toLowerCase();
        ButtonWidget best = null;
        for (ButtonWidget b : all) {
            String l = b.getMessage().getString().strip().toLowerCase();
            if (!l.endsWith(want)) continue;
            String before = l.substring(0, l.length() - want.length()).strip();
            if (!before.isEmpty() && Character.isLetter(before.charAt(before.length() - 1)) && before.matches(".*[a-z]{3,}$")) continue; // "golden apple" isn't "apple"
            if (best == null || l.length() < best.getMessage().getString().strip().length()) best = b;
        }
        return best;
    }

    static void collectButtons(List<? extends Element> elements, List<ButtonWidget> out) {
        for (Element e : elements) {
            if (e instanceof ButtonWidget b && b.visible && b.active) out.add(b);
            if (e instanceof ParentElement p) collectButtons(p.children(), out);
        }
    }

    static ButtonWidget findButton(List<? extends Element> elements, String text) {
        for (Element e : elements) {
            if (e instanceof ButtonWidget b && b.visible && b.active && label(b).equalsIgnoreCase(text)) return b;
            if (e instanceof ParentElement p) { ButtonWidget b = findButton(p.children(), text); if (b != null) return b; }
        }
        return null;
    }

    static TextFieldWidget findField(List<? extends Element> elements) {
        for (Element e : elements) {
            if (e instanceof TextFieldWidget f && f.visible) return f;
            if (e instanceof ParentElement p) { TextFieldWidget f = findField(p.children()); if (f != null) return f; }
        }
        return null;
    }

    /** Every piece of text shown by the dialog's widgets (labels, body lines, buttons). */
    static void collectTexts(List<? extends Element> elements, StringBuilder out) {
        for (Element e : elements) {
            if (e instanceof ClickableWidget w && !(e instanceof TextFieldWidget)) out.append(w.getMessage().getString()).append('\n');
            if (e instanceof ParentElement p) collectTexts(p.children(), out);
        }
    }

    static void press(ButtonWidget b) { b.onPress(new KeyInput(GLFW.GLFW_KEY_ENTER, 0, 0)); }

    static DialogScreen<?> dialog(MinecraftClient c, String titleStart) {
        return c.currentScreen instanceof DialogScreen<?> d && d.getTitle().getString().toLowerCase().startsWith(titleStart) ? d : null;
    }

    // ================================================================ gold buy orders

    static String lastWaitMessage = "";

    /** Only read prices (/ah golden apples and the top gold order), then stop. Used by the dashboard. */
    static boolean priceOnly;

    static void priceCheck(MinecraftClient c) {
        settings = Settings.load();
        running = true; priceOnly = true; queue.clear(); target = 0; cooldown = 0; sold = 0; ordersPlaced = 0;
        orderItem = Product.primaryBuy(); orderRound.clear(); roundNext = false; runStartedAt = System.currentTimeMillis();
        goldenAtStart = invCount(c, Product.product);
        setMode(Mode.ORDER_AH_COMMAND);
    }

    /** Read /bal, the money in your buy orders and your AH listings together, then stop (dashboard button). */
    static void worthRefresh(MinecraftClient c) {
        settings = Settings.load();
        running = true; priceOnly = true; queue.clear(); target = 0; cooldown = 0; sold = 0; ordersPlaced = 0;
        goldenAtStart = invCount(c, Product.product); runStartedAt = System.currentTimeMillis();
        Service.checkBalance(c);
        setMode(Mode.WORTH_ORDERS);
    }

    static void waitForGold(MinecraftClient c, String why) {
        closeMenu(c);
        waitUntil = System.currentTimeMillis() + settings.orderRecheckSeconds * 1000L;
        if (!why.equals(lastWaitMessage)) say(c, why + " Re-checking every " + settings.orderRecheckSeconds + "s (F7 to stop).", false);
        else say(c, "Still waiting: re-checking in " + settings.orderRecheckSeconds + "s.", true);
        lastWaitMessage = why;
        setMode(Mode.WAIT_FOR_GOLD);
    }

    /** Done with the order step (placed one or decided not to): craft if possible, otherwise wait for deliveries. */
    static void orderStepDone(MinecraftClient c, String why) {
        fromWait = false;
        if (priceOnly) { closeMenu(c); stop(c, why == null ? "Price check done." : why); return; }
        if (!orderRound.isEmpty()) {
            // Next short ingredient in this round (e.g. apples after gold).
            if (why != null) say(c, why, false);
            orderItem = orderRound.poll(); roundNext = true;
            say(c, "Now checking " + Product.name(orderItem) + " orders...", true);
            setMode(Mode.ORDER_AH_COMMAND);
            return;
        }
        if (Product.readyToCraft(c)) { if (why != null) say(c, why, false); setMode(Mode.REOPEN_TABLE); }
        else waitForGold(c, why == null ? "Waiting for deliveries." : why);
    }

    /** What this order round is buying (Block of Gold, Apple, ...). */
    static Item orderItem = Items.GOLD_BLOCK;
    /** Items still to order in this round after `orderItem` (main ingredient first, then e.g. apples). */
    static final Deque<Item> orderRound = new ArrayDeque<>();
    /** Continuing a round with its next item; whether the round started after a wait (for re-bidding). */
    static boolean roundNext, roundFromWait;
    /** Nobody else has an order for the item: the price to open with (0 = there is competition). */
    static long openingBid;
    /** Pages turned on the /order search, and the page we were on when "next" was clicked. */
    static int orderPages;
    static String pagePrint;
    static final int MAX_ORDER_PAGES = 30;
    /** Top order price seen per item (HUD / dashboard). */
    static final java.util.Map<Item, Long> topSeen = new java.util.HashMap<>();
    /** Delivered totals of our active orders, per item, the last time Your Orders was read ("177/1.9K Delivered"). */
    static final java.util.Map<Item, Long> deliveredSeen = new java.util.HashMap<>();
    static final java.util.Set<Item> fetchedItems = new java.util.HashSet<>();

    static boolean orderPrimary() { return orderItem == Product.primaryBuy(); }
    static String orderCommand() { return orderPrimary() ? settings.orderCommand : "order " + Product.path(orderItem); }
    static long lastPrice() { return orderPrimary() ? settings.lastOrderPrice : settings.lastOtherPrices.getOrDefault(Product.id(orderItem), 0L); }
    static void setLastPrice(long v) { if (orderPrimary()) settings.lastOrderPrice = v; else settings.lastOtherPrices.put(Product.id(orderItem), v); }

    /** Max bid for the item being ordered: the main ingredient uses the margin cap; others their own max and the margin left over. */
    static long orderMaxBid() {
        if (orderPrimary()) return maxBid();
        Product.Need n = null;
        for (Product.Need x : Product.needs) if (x.buy() == orderItem) n = x;
        long userMax = Settings.money(settings.maxOtherPrice);
        if (n == null) return userMax;
        double sell = settings.sellPerApple();
        if (System.currentTimeMillis() - ahFullAt < 30 * 60_000L && settings.lastShopPayEach > 0) sell = Math.min(sell, settings.lastShopPayEach);
        double perItem = (double) n.perCraft() / n.ratio() / Product.perCraft;          // bought units per product item
        double primaryCost = settings.costBasis() * settings.primaryPerUnit;
        long fromMargin = (long) Math.floor((sell * (1 - settings.appliedMargin() / 100) - primaryCost) / perItem);
        return Math.min(userMax, fromMargin);
    }

    /** Start an order round for `item`. */
    static void orderFor(MinecraftClient c, Item item) { orderItem = item; setMode(Mode.ORDER_AH_COMMAND); }

    static void orderTick(MinecraftClient c, long now) {
        switch (mode) {
            case WAIT_FOR_GOLD -> {
                // Something craftable turned up in the inventory (delivered, or you added it): use it before anything else.
                if (Product.readyToCraft(c) && !sellReturnToWait) { say(c, "You have enough to craft - using your inventory first.", true); fromWait = false; setMode(Mode.REOPEN_TABLE); return; }
                if (settings.autoSell && !sellReturnToWait && now >= sellRetryAt && fullGoldenSlot(c) >= 0) {
                    // Use the wait: list (or /sell) the golden apples, then come back here.
                    sellReturnToWait = true; sellNeedFree = 0; restockAfterSell = false;
                    say(c, "Selling " + Product.name() + " while waiting for deliveries...", true);
                    setMode(Mode.SELL_CLOSE);
                    return;
                }
                if (outbid) { outbid = false; checkOrdersNow = false; fromWait = true; restock(c, "One of your orders was outbid - re-checking."); }
                else if (checkOrdersNow) { checkOrdersNow = false; fromWait = false; restock(c, "Done selling - checking your orders."); }
                else if (now >= waitUntil) { fromWait = true; restock(c, "Re-checking your orders."); }
            }
            case WORTH_ORDERS -> { closeMenu(c); c.getNetworkHandler().sendChatCommand("orders"); setMode(Mode.WORTH_ORDERS_MAIN); }
            case WORTH_ORDERS_MAIN, WORTH_YOURS, WORTH_AH_MAIN, WORTH_AH_YOURS -> {
                if (timedOut(now)) { closeMenu(c); stop(c, "Net worth refresh: a menu didn't open (" + mode + ")."); return; }
                GenericContainerScreenHandler g = menu(c);
                String t = title(c);
                if (g == null || !settled(c, g)) return;
                switch (mode) {
                    case WORTH_ORDERS_MAIN -> {
                        if (!t.startsWith("orders") || t.contains("->")) return;
                        int chest = bottomRowChest(g);
                        if (chest < 0) { closeMenu(c); stop(c, "Net worth refresh: couldn't find Your Orders."); return; }
                        queue.add(new Click(chest, 0, SlotActionType.PICKUP)); setMode(Mode.WORTH_YOURS);
                    }
                    case WORTH_YOURS -> { if (!t.contains("your")) return; Service.noteOrders(g); setMode(Mode.WORTH_AH); }
                    case WORTH_AH_MAIN -> {
                        if (!t.startsWith("auction") || t.contains("->")) return;
                        int yours = slotNamed(g, "Your Items");
                        if (yours < 0) { closeMenu(c); stop(c, "Net worth refresh: couldn't find Your Items in /ah."); return; }
                        queue.add(new Click(yours, 0, SlotActionType.PICKUP)); setMode(Mode.WORTH_AH_YOURS);
                    }
                    default -> {
                        if (!t.contains("your")) return;
                        long v = 0; int n = 0, end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
                        for (int i = 0; i < end; i++) {
                            ItemStack st = g.getSlot(i).getStack();
                            if (!st.isOf(Product.product)) continue;
                            long[] r = lorePrice(st, null);
                            if (r != null) { v += Math.round(r[0] * (double) Product.stack() / st.getCount()); n++; }
                        }
                        Service.listedValue = v; Service.listedStacksNow = n; Service.listedAt = now;
                        closeMenu(c);
                        stop(c, "Net worth refreshed: buy orders $" + Settings.fmt(Math.max(0, Service.ordersReserved)) + ", " + n + " AH listings $" + Settings.fmt(v) + ".");
                    }
                }
            }
            case WORTH_AH -> { closeMenu(c); c.getNetworkHandler().sendChatCommand("ah"); setMode(Mode.WORTH_AH_MAIN); }
            case ORDER_EDIT_CHECK -> {
                if (timedOut(now)) { orderStepDone(c, "Edit Order didn't respond - trying again next check."); return; }
                if (chestProbed && title(c).contains("coll")) { fromWait = false; restock(c, Product.name(orderItem) + " is waiting in your order - collecting it."); return; }
                GenericContainerScreenHandler g = menu(c);
                if (g == null || !title(c).contains("edit") || !settled(c, g)) return;
                int cancel = slotNamed(g, "Cancel"), chest = findInMenu(g, Items.CHEST, false, 0);
                if (chest >= 0 && !nothingToCollect) {
                    // The chest shows even for empty orders: click it once. "You have no items to collect" = empty.
                    if (!chestProbed) { chestProbed = true; nothingToCollect = false; queue.add(new Click(chest, 0, SlotActionType.PICKUP)); stableTicks = 0; lastFingerprint = ""; return; }
                    if (now - stepStart < 4000) return; // still waiting for the chat reply
                    orderStepDone(c, "Your " + Product.name(orderItem) + " order still has items in it - collecting next check, not outbidding yet.");
                    return;
                }
                if (cancel < 0) { orderStepDone(c, "Your " + Product.name(orderItem) + " order is empty but there's no Cancel button - not outbidding."); return; }
                queue.add(new Click(cancel, 0, SlotActionType.PICKUP));
                setMode(Mode.ORDER_CANCEL_CONFIRM);
            }
            case ORDER_CANCEL_CONFIRM -> {
                if (timedOut(now)) { stop(c, "The cancel screen didn't open. Nothing was cancelled."); return; }
                GenericContainerScreenHandler g = menu(c);
                if (g == null || !title(c).contains("cancel") || !settled(c, g)) return;
                int confirm = slotNamed(g, "Confirm");
                if (confirm < 0) { stop(c, "Couldn't find Confirm on the cancel screen. Nothing was cancelled."); return; }
                cancelConfirmAt = now;
                queue.add(new Click(confirm, 0, SlotActionType.PICKUP));
                setMode(Mode.ORDER_CANCEL_DONE);
            }
            case ORDER_CANCEL_DONE -> {
                if (!title(c).contains("cancel") && (c.currentScreen == null || title(c).contains("your") || title(c).contains("edit"))) {
                    cancels++; Service.cancelsTotal++; Service.noteOrderCancelled(cancelRefund);
                    settings.orderSpent = Math.max(0, settings.orderSpent - cancelRefund); settings.save();
                    refundsThisRound += cancelRefund; roundRefunds.add(new long[]{cancelConfirmAt, cancelRefund});
                    say(c, "Cancelled your " + Product.name(orderItem) + " order" + (cancelPrice != null ? " ($" + Settings.fmt(cancelPrice[0]) + "+ each)" : "")
                        + (cancelRefund > 0 ? ", ~$" + Settings.fmt(cancelRefund) + " returned" : "") + ".", false);
                    setMode(Mode.ORDER_COMMAND); // re-read the top price, then cancel the next empty order or place the new one
                } else if (now - stepStart > 5000) stop(c, "Cancel wasn't confirmed. Check /orders.");
            }
            case ORDER_AH_COMMAND -> {
                cancels = 0; goldOrdersBeforeCancel = -1; refundsThisRound = 0; roundRefunds.clear(); escalateFloor = 0; openingBid = 0;
                if (roundNext) fromWait = roundFromWait; else roundFromWait = fromWait;
                closeMenu(c);
                // Balance first: orders may only spend money above your minimum. The live scoreboard balance is used
                // when the server shows one; otherwise a fresh /bal.
                balanceAsked = now;
                if (!Service.scoreFresh()) Service.checkBalance(c);
                setMode(Mode.ORDER_BALANCE);
            }
            case ORDER_BALANCE -> {
                if (!Service.scoreFresh() && Service.balanceAt < balanceAsked && now - stepStart < 6000) return;
                boolean second = roundNext; roundNext = false;
                if (!settings.readAhPrice || second) { setMode(Mode.ORDER_COMMAND); return; } // AH price was read for the first item
                closeMenu(c);
                c.getNetworkHandler().sendChatCommand(settings.ahPriceCommand);
                setMode(Mode.ORDER_AH_READ);
            }
            case ORDER_AH_READ -> {
                GenericContainerScreenHandler g = menu(c);
                if (timedOut(now)) { say(c, "Couldn't read the /ah " + Product.name() + " price - using the saved one.", false); setMode(Mode.ORDER_COMMAND); return; }
                if (g == null || title(c).startsWith("orders") || !settled(c, g)) return;
                long stack = -1;
                int endAh = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
                for (int i = 0; i < endAh; i++) { // cheapest listing on the page, per stack
                    ItemStack st = g.getSlot(i).getStack();
                    long[] r = st.isOf(Product.product) ? lorePrice(st, null) : null;
                    if (r != null) { long per = Math.round(r[0] * (double) Product.stack() / st.getCount()); if (stack < 0 || per < stack) stack = per; }
                }
                if (stack > 0) {
                    settings.goldenStackPrice = String.valueOf(stack); settings.save();
                    Service.recordStackPrice(stack);
                    say(c, Product.name() + " stack price on /ah: $" + Settings.fmt(stack), true);
                }
                setMode(Mode.ORDER_COMMAND);
            }
            case ORDER_COMMAND -> {
                closeMenu(c);
                orderPages = 0; pagePrint = null;
                c.getNetworkHandler().sendChatCommand(orderCommand());
                setMode(Mode.ORDER_READ);
            }
            case ORDER_READ -> {
                if (timedOut(now)) { stop(c, "The " + Product.name(orderItem) + " orders page didn't open. Nothing was bought."); return; }
                GenericContainerScreenHandler g = menu(c);
                String t = title(c);
                if (g == null || !t.startsWith("orders") || t.contains("->") || !settled(c, g)) return;
                boolean lastPage = false;
                if (pagePrint != null && pagePrint.equals(lastFingerprint)) {
                    // Clicked "next page" but the page hasn't changed yet; after 8 s treat it as the last page.
                    if (now - stepStart < 8000) return;
                    lastPage = true;
                }
                pagePrint = null;
                // The search also lists other items (e.g. Enchanted Golden Apple and Golden Apple under "apple"), often for
                // several pages: page through until the exact item shows up, then take its highest order on that page.
                long[] r = topOrderOnPage(g, orderItem);
                if (r == null && !lastPage) {
                    int next = nextPageSlot(g);
                    if (next >= 0 && orderPages < MAX_ORDER_PAGES) {
                        orderPages++;
                        pagePrint = lastFingerprint;
                        if (orderPages == 1 || orderPages % 5 == 0) say(c, "No " + Product.name(orderItem) + " orders on this page - next page (" + (orderPages + 1) + ")...", true);
                        queue.add(new Click(next, 0, SlotActionType.PICKUP)); // the page arrow only - never an order
                        stableTicks = 0; stepStart = now;
                        return;
                    }
                }
                if (r != null && orderPages > 0) say(c, "Found " + Product.name(orderItem) + " orders on page " + (orderPages + 1) + ".", true);
                openingBid = 0;
                if (r == null) {
                    // Nobody else is buying it: open the market at your last price (apples: your apple price), capped later.
                    long open = lastPrice();
                    if (!orderPrimary() && Product.classic() && orderItem == Items.APPLE) try { open = Math.max(open, settings.apple()); } catch (Exception ignored) {}
                    if (open <= 0 || priceOnly) { orderStepDone(c, "No " + Product.name(orderItem) + " orders listed to compare against - place the first one yourself."); return; }
                    openingBid = open; topLow = 0; topHigh = 0;
                    say(c, "No other " + Product.name(orderItem) + " orders - opening at $" + Settings.fmt(open) + ".", false);
                } else { topLow = r[0]; topHigh = r[1]; Service.recordOrderPrice(orderItem, topLow); }
                topSeen.put(orderItem, topLow);
                if (priceOnly) {
                    closeMenu(c);
                    String stack = settings.goldenStackPrice;
                    try { stack = Settings.fmt(Settings.money(stack)); } catch (Exception ignored) {}
                    stop(c, "Prices: top gold order $" + Settings.fmt(topLow) + "+ each, golden apple stack $" + stack + ".");
                    return;
                }
                int chest = bottomRowChest(g);
                if (chest < 0) { setMode(Mode.ORDER_OPEN_ORDERS); return; } // not on this page: go through /orders
                // Only the chest is clicked here: clicking an order on this page would deliver items to it.
                queue.add(new Click(chest, 0, SlotActionType.PICKUP));
                setMode(Mode.ORDER_YOURS);
            }
            case ORDER_OPEN_ORDERS -> { closeMenu(c); c.getNetworkHandler().sendChatCommand("orders"); setMode(Mode.ORDER_MAIN); }
            case ORDER_MAIN -> {
                if (timedOut(now)) { stop(c, "/orders didn't open. Nothing was bought."); return; }
                GenericContainerScreenHandler g = menu(c);
                String t = title(c);
                if (g == null || !t.startsWith("orders") || t.contains("->") || !settled(c, g)) return;
                int chest = bottomRowChest(g);
                if (chest < 0) { stop(c, "Couldn't find the Your Orders chest. Nothing was bought."); return; }
                queue.add(new Click(chest, 0, SlotActionType.PICKUP));
                setMode(Mode.ORDER_YOURS);
            }
            case ORDER_YOURS -> {
                if (timedOut(now)) { stop(c, "Your Orders didn't open. Nothing was bought."); return; }
                GenericContainerScreenHandler g = menu(c);
                String t = title(c);
                if (g == null || !t.contains("your") || !settled(c, g)) return;
                int end = g.getRows() * 9 - (g.getRows() == 6 ? 9 : 0);
                // No gold delivered during a whole wait: re-bid above our own order even if it is on top.
                boolean escalate = fromWait && !fetchedItems.contains(orderItem) && orderOldEnough(orderItem);
                long myHigh = 0;
                for (int i = 0; i < end; i++) {
                    ItemStack st = g.getSlot(i).getStack();
                    long[] mine = st.isOf(orderItem) && !completedOrder(st) ? lorePrice(st, "each") : null;
                    if (mine != null) myHigh = Math.max(myHigh, mine[1]);
                }
                boolean haveOrder = activeOrders(g, orderItem) > 0;
                Service.noteOrders(g);
                // Double-check deliveries from the order tooltips: if the Delivered count went up, items are waiting - collect them first.
                long delivered = deliveredSum(g, orderItem);
                Long before = deliveredSeen.put(orderItem, delivered);
                if (before != null && delivered > before && cancels == 0) {
                    fromWait = false;
                    restock(c, Product.name(orderItem) + " was delivered to your order (" + (delivered - before) + "+ more) - collecting it first.");
                    return;
                }
                if (myHigh == 0 && haveOrder) myHigh = lastPrice();
                long capNow;
                try { capNow = orderMaxBid(); } catch (Exception e) { stop(c, "Check your F10 settings: " + e.getMessage()); return; }
                // Our order costs more than the margin now allows (e.g. the AH is full and /sell pays less): replace it lower.
                long step = orderPrimary() ? 100 : 1; // gold rounds to $100; cheap items like apples don't
                boolean overpriced = haveOrder && myHigh > capNow + step;
                if (!escalate && !overpriced && haveOrder && myHigh >= topLow) { orderStepDone(c, "Your " + Product.name(orderItem) + " order is already the top one ($" + Settings.fmt(myHigh) + " each)."); return; }
                if (escalate) escalateFloor = Math.max(escalateFloor, Math.max(myHigh, haveOrder ? lastPrice() : 0));
                if (!settings.pendingOrder.isEmpty()) { stop(c, "A previous order's outcome is unknown - check /orders, then clear it in F10."); return; }
                long max, total, keep, outbid;
                try { max = orderMaxBid(); total = orderPrimary() ? Settings.money(settings.maxOrderTotal) : Long.MAX_VALUE; keep = Settings.money(settings.minBalance); outbid = Settings.money(orderPrimary() ? settings.outbidBy : settings.otherOutbidBy); }
                catch (Exception e) { stop(c, "Check your F10 settings: " + e.getMessage()); return; }
                bid = (long) Math.ceil((Math.max(topHigh, escalate ? escalateFloor : 0) + outbid) / (double) step) * step;
                if (openingBid > 0 && !escalate) bid = openingBid;
                if (escalate && cancels == 0 && haveOrder) say(c, "No " + Product.name(orderItem) + " delivered in the last wait - replacing your order with a higher one ($" + Settings.fmt(bid) + " each).", false);
                if (bid > max && settings.capOrders && max >= step) {
                    // Can't beat the top without breaking the margin: bid the most that still keeps it.
                    long capped = max / step * step;
                    if (haveOrder && !overpriced && myHigh >= capped - step) { orderStepDone(c, "Top order $" + Settings.fmt(topLow) + " is above your margin limit; your capped order at $" + Settings.fmt(myHigh) + " is in place."); return; }
                    if (cancels == 0) say(c, "Top order $" + Settings.fmt(topLow) + "+ is above what keeps your " + settings.appliedMargin() + "% margin ($" + Settings.fmt(max)
                        + ") - ordering at $" + Settings.fmt(capped) + (capped <= topLow ? " (not the top order, so it may fill slower)." : "."), false);
                    bid = capped;
                }
                if (bid > max) {
                    long userMax = orderPrimary() ? Settings.money(settings.maxGoldPrice) : Settings.money(settings.maxOtherPrice);
                    String why = max < userMax ? "the " + settings.appliedMargin() + "% margin limit ($" + Settings.fmt(max) + " at a $" + Settings.fmt(Settings.money(settings.goldenStackPrice)) + " stack price)"
                                                                    : (orderPrimary() ? "your max gold price" : "your max price for other ingredients") + " ($" + Settings.fmt(max) + ")";
                    orderStepDone(c, "Top " + Product.name(orderItem) + " order is $" + Settings.fmt(topLow) + " (someone else's). Outbidding needs $" + Settings.fmt(bid) + ", above " + why + ". Not bidding.");
                    return;
                }
                // Outbid: first cancel our existing gold orders that have nothing in them (refunds the reserved money).
                int goldOrders = activeOrders(g, orderItem);
                if (goldOrdersBeforeCancel >= 0 && goldOrders >= goldOrdersBeforeCancel) {
                    stop(c, "Cancelled a " + Product.name(orderItem) + " order but it's still listed in Your Orders - not placing a new bid. Check /orders.");
                    return;
                }
                goldOrdersBeforeCancel = -1;
                int existing = firstActiveOrder(g, orderItem);
                if (existing >= 0) {
                    if (cancels >= 10) { stop(c, "Cancelled 10 orders this round - stopping to be safe."); return; }
                    ItemStack st = g.getSlot(existing).getStack();
                    cancelPrice = lorePrice(st, "each"); cancelRefund = reservedIn(st);
                    goldOrdersBeforeCancel = goldOrders;
                    chestProbed = false; nothingToCollect = false;
                    queue.add(new Click(existing, 0, SlotActionType.PICKUP));
                    setMode(Mode.ORDER_EDIT_CHECK);
                    return;
                }
                orderAmount = orderPrimary() ? (int) Math.min(1_000_000, total / bid) : Math.max(1, settings.otherOrderAmount);
                if (orderAmount < 1) { stop(c, "Max total per order is below one " + Product.name(orderItem) + "."); return; }
                // Keep the minimum balance: only money above it may go into an order.
                boolean live = Service.scoreFresh();
                long base = live ? Service.scoreBalance : (Service.balanceNow >= 0 && Service.balanceAt >= balanceAsked - 1000 ? Service.balanceNow : -1);
                if (base < 0) { orderStepDone(c, "Couldn't read your balance (scoreboard or /bal), so not ordering (keeps your $" + settings.minBalance + " minimum safe)."); return; }
                // /bal: refunds it can't include yet (cancelled after it was asked for) are added on top.
                // Scoreboard: it's live, so nothing is added (if a refund hasn't shown yet, that only spends less).
                long refundsAfter = 0;
                if (!live) for (long[] rf : roundRefunds) if (rf[0] > Service.balanceReadingAskedAt) refundsAfter += rf[1];
                long spendable = base + refundsAfter - keep;
                if (orderAmount * bid > spendable) {
                    orderAmount = (int) Math.max(0, spendable / bid);
                    if (orderAmount < 64) { orderStepDone(c, "Balance $" + Settings.fmt(Service.balanceNow) + " - keeping your $" + settings.minBalance + " minimum, so not ordering " + Product.name(orderItem) + "."); return; }
                }
                int newOrder = -1;
                for (int i = 0; i < end; i++) if (g.getSlot(i).getStack().getName().getString().strip().equalsIgnoreCase("New Order")) { newOrder = i; break; }
                if (newOrder < 0) { stop(c, "Couldn't find the New Order button (too many orders?)."); return; }
                say(c, "Placing order: " + orderAmount + " " + Product.name(orderItem) + " at $" + Settings.fmt(bid) + " (top was $" + Settings.fmt(topLow) + "+).", false);
                queue.add(new Click(newOrder, 0, SlotActionType.PICKUP));
                setMode(Mode.DIALOG_SEARCH);
            }
            case DIALOG_SEARCH -> {
                if (timedOut(now)) { stop(c, "The Choose Item screen didn't open. Nothing was bought."); return; }
                DialogScreen<?> d = dialog(c, "choose item");
                if (d == null) return;
                if (findItemButton(d.children(), Product.name(orderItem)) != null) { setMode(Mode.DIALOG_RESULTS); return; }
                TextFieldWidget f = findField(d.children());
                ButtonWidget search = findButton(d.children(), "Search");
                if (f == null || search == null) return;
                f.setText(Product.name(orderItem).toLowerCase());
                press(search);
                setMode(Mode.DIALOG_RESULTS);
            }
            case DIALOG_RESULTS -> {
                if (timedOut(now)) { stop(c, Product.name(orderItem) + " didn't appear in the search. Nothing was bought."); return; }
                DialogScreen<?> d = dialog(c, "choose item");
                if (d == null) return;
                ButtonWidget gold = findItemButton(d.children(), Product.name(orderItem));
                if (gold == null) return;
                press(gold);
                setMode(Mode.DIALOG_AMOUNT);
            }
            case DIALOG_AMOUNT -> {
                if (timedOut(now)) { stop(c, "The amount screen didn't open. Nothing was bought."); return; }
                DialogScreen<?> d = dialog(c, "how many");
                if (d == null) return;
                TextFieldWidget f = findField(d.children());
                ButtonWidget next = findButton(d.children(), "Next");
                if (f == null || next == null) return;
                f.setText(String.valueOf(orderAmount));
                press(next);
                setMode(Mode.DIALOG_PRICE);
            }
            case DIALOG_PRICE -> {
                if (timedOut(now)) { stop(c, "The price screen didn't open. Nothing was bought."); return; }
                DialogScreen<?> d = dialog(c, "price per item");
                if (d == null) return;
                StringBuilder texts = new StringBuilder(); collectTexts(d.children(), texts);
                if (!texts.toString().replace(",", "").contains("Amount: " + orderAmount)) { stop(c, "Amount on the price screen doesn't match " + orderAmount + ". Nothing was bought."); return; }
                TextFieldWidget f = findField(d.children());
                ButtonWidget review = findButton(d.children(), "Review Order");
                if (f == null || review == null) return;
                f.setText(String.valueOf(bid));
                press(review);
                setMode(Mode.DIALOG_REVIEW);
            }
            case DIALOG_REVIEW -> {
                if (timedOut(now)) { stop(c, "The review screen didn't open. Nothing was bought."); return; }
                DialogScreen<?> d = dialog(c, "review order");
                if (d == null) return;
                ButtonWidget create = findButton(d.children(), "Create Order");
                if (create == null) return;
                StringBuilder sb = new StringBuilder(); collectTexts(d.children(), sb);
                String problem;
                try { problem = Settings.checkReview(sb.toString(), orderAmount, bid, Settings.money(settings.maxOrderTotal), Product.name(orderItem)); } catch (Exception e) { problem = "bad max total setting"; }
                if (problem != null) { stop(c, "Review screen check failed (" + problem + "). Nothing was bought - press Cancel."); return; }
                settings.pendingOrder = LocalDateTime.now().withNano(0) + ": " + orderAmount + " " + Product.name(orderItem) + " at $" + Settings.fmt(bid) + " (total $" + Settings.fmt(orderAmount * bid) + ")";
                settings.save();
                press(create);
                setMode(Mode.DIALOG_DONE);
            }
            case DIALOG_DONE -> {
                if (!(c.currentScreen instanceof DialogScreen<?>)) {
                    settings.orderSpent += orderAmount * bid; setLastPrice(bid);
                    Service.noteOrderPlaced(orderAmount * bid);
                    if (orderPrimary()) { settings.goldPaidTotal += orderAmount * bid; settings.goldPaidCount += orderAmount; }
                    else if (Product.classic()) settings.applePrice = String.valueOf(bid); // apples: what you now pay is the cost basis
                    settings.pendingOrder = ""; settings.save();
                    ordersPlaced++; fromWait = false; orderPlacedAt.put(orderItem, System.currentTimeMillis());
                    orderStepDone(c, "Order placed: " + orderAmount + " " + Product.name(orderItem) + " at $" + Settings.fmt(bid) + " each. Spent on orders: $" + Settings.fmt(settings.orderSpent) + ".");
                } else if (timedOut(now)) stop(c, "Create Order wasn't confirmed. Check /orders, then clear the pending note in F10.");
            }
            default -> {}
        }
    }

    // ================================================================ F6 menu dump

    static void dumpMenu(MinecraftClient c, HandledScreen<?> screen) {
        try {
            ScreenHandler h = screen.getScreenHandler();
            StringBuilder b = new StringBuilder("=== " + LocalDateTime.now() + " | title: " + screen.getTitle().getString()
                + " | handler: " + h.getClass().getSimpleName() + " | slots: " + h.slots.size() + "\n");
            for (Slot s : h.slots) {
                ItemStack st = s.getStack();
                if (st.isEmpty()) continue;
                b.append("slot ").append(s.id).append(isPlayerSlot(c, s) ? " (inv)" : "").append(": ")
                    .append(Registries.ITEM.getId(st.getItem())).append(" x").append(st.getCount())
                    .append(" | ").append(st.getName().getString()).append("\n");
                for (String line : lore(st)) b.append("      ").append(line).append("\n");
            }
            Path file = FabricLoader.getInstance().getConfigDir().resolve("goldcrafter-menu-dump.txt");
            Files.writeString(file, b.append("\n").toString(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            say(c, "Saved this menu to config/goldcrafter-menu-dump.txt", false);
        } catch (Exception e) {
            say(c, "Could not save menu: " + e.getMessage(), false);
        }
    }
}
