package com.jinxed.goldcrafter;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** F10: settings for buying gold, the margin calculator and selling. */
final class GoldConfigScreen extends Screen {
    private final Settings draft = Settings.GSON.fromJson(Settings.GSON.toJson(GoldCrafter.settings), Settings.class);
    private final Map<String, TextFieldWidget> fields = new LinkedHashMap<>();
    private final Map<String, String> labels = new LinkedHashMap<>();
    private String message = "";
    private boolean reviewedPending;
    private int left, top, panel, colWidth;
    /** Row pitch of the text fields, and how many rows there are. */
    private static final int ROW = 25, ROWS = 8;

    GoldConfigScreen() { super(Text.literal("Gold Crafter - Settings  (product: " + Product.name() + ", F4 to change)")); }

    private void field(String key, String label, String value, int col, int row) {
        int x = left + col * (colWidth + 10), y = top + row * ROW;
        TextFieldWidget f = new TextFieldWidget(textRenderer, x, y + 9, colWidth, 16, Text.literal(label));
        f.setMaxLength(60); f.setText(value);
        f.setChangedListener(s -> message = "");
        fields.put(key, f); labels.put(key, label); addDrawableChild(f);
    }

    private ButtonWidget button(String text, int x, int y, int w, ButtonWidget.PressAction action) {
        return addDrawableChild(ButtonWidget.builder(Text.literal(text), action).dimensions(x, y, w, 20).build());
    }

    private void toggle(String name, Supplier<Boolean> get, Consumer<Boolean> set, int x, int y, int w) {
        button(name + ": " + (get.get() ? "ON" : "OFF"), x, y, w, b -> { set.accept(!get.get()); b.setMessage(Text.literal(name + ": " + (get.get() ? "ON" : "OFF"))); });
    }

    @Override protected void init() {
        fields.clear(); labels.clear();
        panel = Math.min(460, width - 20); colWidth = (panel - 10) / 2; left = (width - panel) / 2;
        top = Math.max(16, (height - 350) / 2 + 10);
        field("maxGold", "Max price: " + Product.name(Product.primaryBuy()), draft.maxGoldPrice, 0, 0);
        field("outbid", "Outbid top " + Product.name(Product.primaryBuy()) + " order by", draft.outbidBy, 1, 0);
        field("orderTotal", "Max total per " + Product.name(Product.primaryBuy()) + " order", draft.maxOrderTotal, 0, 1);
        field("keep", "Keep at least (/bal)", draft.minBalance, 1, 1);
        field("stack", Product.name() + " stack price (market)", draft.goldenStackPrice, 0, 2);
        field("apple", Product.classic() ? "Apple price (each)" : "Other ingredients / item", draft.applePrice, 1, 2);
        field("margin", "Min profit margin %", String.valueOf(draft.minMarginPercent), 0, 3);
        field("sell", "AH list price (if Smart $ off)", draft.sellPrice, 1, 3);
        field("recheck", "Wait for gold (sec, 5-3600)", String.valueOf(draft.orderRecheckSeconds), 0, 4);
        field("orderCmd", "Order search (no /)", draft.orderCommand, 1, 4);
        field("clicks", "Ticks to confirm a click (1-20)", String.valueOf(draft.verifyTicks), 0, 5);
        field("interval", "Ticks between clicks (1-20)", String.valueOf(draft.clickIntervalTicks), 1, 5);
        field("otherMax", "Max price: other ingredients (apple)", draft.maxOtherPrice, 0, 6);
        field("otherAmt", "Order amount: other ingredients", String.valueOf(draft.otherOrderAmount), 1, 6);
        field("otherOutbid", "Outbid other ingredients by", draft.otherOutbidBy, 0, 7);
        field("hudScale", "HUD size (0.5 - 1.5)", String.valueOf(draft.hudScale), 1, 7);
        int y = top + ROWS * ROW + 6;
        int w6 = (panel - 25) / 6;
        toggle("Order", () -> draft.autoOrder, v -> draft.autoOrder = v, left, y, w6);
        toggle("Sell", () -> draft.autoSell, v -> draft.autoSell = v, left + (w6 + 5), y, w6);
        toggle("Margin", () -> draft.marginCap, v -> draft.marginCap = v, left + 2 * (w6 + 5), y, w6);
        toggle("Read AH", () -> draft.readAhPrice, v -> draft.readAhPrice = v, left + 3 * (w6 + 5), y, w6);
        toggle("Smart $", () -> draft.smartPricing, v -> draft.smartPricing = v, left + 4 * (w6 + 5), y, w6);
        toggle("Capped", () -> draft.capOrders, v -> draft.capOrders = v, left + 5 * (w6 + 5), y, w6);
        y += 24;
        toggle("HUD", () -> draft.hudEnabled, v -> draft.hudEnabled = v, left, y, w6);
        toggle("Rejoin", () -> draft.autoRejoin, v -> draft.autoRejoin = v, left + (w6 + 5), y, w6);
        toggle("Resume", () -> draft.autoResume, v -> draft.autoResume = v, left + 2 * (w6 + 5), y, w6);
        toggle("Web", () -> draft.remoteEnabled, v -> draft.remoteEnabled = v, left + 3 * (w6 + 5), y, w6);
        toggle("Mouse", () -> draft.humanClicks, v -> draft.humanClicks = v, left + 4 * (w6 + 5), y, w6);
        toggle("Order others", () -> draft.autoOrderOthers, v -> draft.autoOrderOthers = v, left + 5 * (w6 + 5), y, w6);
        y += 24;
        // One row: save, reset, clear pending, and the two dashboard links (keeps the screen short enough for big GUI scales).
        int w5 = (panel - 20) / 5;
        button("Save / close", left, y, w5, b -> { if (read()) { draft.scoreboardMoneyKey = GoldCrafter.settings.scoreboardMoneyKey; draft.save(); GoldCrafter.settings = draft; close(); } });
        button("Reset spent", left + w5 + 5, y, w5, b -> { draft.orderSpent = 0; message = "Spent-on-orders stat reset (save to keep)."; });
        ButtonWidget pending = button("Clear pending", left + 2 * (w5 + 5), y, w5, b -> {
            if (!reviewedPending) { reviewedPending = true; message = "Check /orders first. Click again to confirm the order outcome is known."; b.setMessage(Text.literal("Yes, clear it")); }
            else { draft.pendingOrder = ""; GoldCrafter.settings.pendingOrder = ""; GoldCrafter.settings.save(); message = "Pending order note cleared."; b.active = false; }
        });
        pending.active = !draft.pendingOrder.isEmpty();
        button("Copy remote", left + 3 * (w5 + 5), y, w5, b -> {
            String remote = RemoteServer.tailscaleUrl();
            if (remote == null) { message = "Tailscale is not connected. Use Copy LAN on your home network."; return; }
            client.keyboard.setClipboard(remote);
            message = "Copied the protected Tailscale link. GitHub is not needed.";
        });
        button("Copy LAN", left + 4 * (w5 + 5), y, w5, b -> {
            String lan = RemoteServer.urls().stream().filter(u -> !u.contains("?token=") && !u.contains("127.0.0.1")).findFirst().orElse(null);
            if (lan == null) { message = "No private LAN address found. Connect this PC to your home network."; return; }
            client.keyboard.setClipboard(lan);
            message = "Copied the LAN dashboard link. No token needed on the same local subnet.";
        });
    }

    /** Copy the fields into the draft; shows an error and returns false if something is invalid. */
    private boolean read() {
        try {
            draft.maxGoldPrice = checked("maxGold"); draft.outbidBy = checked("outbid");
            draft.maxOrderTotal = checked("orderTotal"); draft.minBalance = checked("keep");
            draft.goldenStackPrice = checked("stack"); draft.applePrice = checked("apple"); draft.sellPrice = checked("sell");
            draft.minMarginPercent = Double.parseDouble(text("margin").replace("%", ""));
            draft.orderRecheckSeconds = Integer.parseInt(text("recheck"));
            draft.verifyTicks = Integer.parseInt(text("clicks"));
            draft.clickIntervalTicks = Integer.parseInt(text("interval"));
            draft.maxOtherPrice = checked("otherMax");
            draft.otherOrderAmount = Integer.parseInt(text("otherAmt"));
            draft.otherOutbidBy = checked("otherOutbid");
            draft.hudScale = Double.parseDouble(text("hudScale"));
            draft.orderCommand = text("orderCmd");
            draft.sanitize();
            if (Settings.money(draft.outbidBy) > 50_000 || Settings.money(draft.otherOutbidBy) > 50_000) throw new IllegalArgumentException("Outbid amount looks too high (max 50k).");
            return true;
        } catch (NumberFormatException e) {
            message = "Margin, seconds, click and HUD size settings must be numbers."; return false;
        } catch (Exception e) {
            message = e.getMessage(); return false;
        }
    }

    private String text(String key) { return fields.get(key).getText().strip(); }
    private String checked(String key) { String t = text(key); Settings.money(t); return t; }

    @Override public void render(DrawContext draw, int mouseX, int mouseY, float delta) {
        super.render(draw, mouseX, mouseY, delta);
        draw.drawCenteredTextWithShadow(textRenderer, title, width / 2, top - 16, 0xFFFFFFFF);
        for (var e : fields.entrySet()) draw.drawTextWithShadow(textRenderer, labels.get(e.getKey()), e.getValue().getX(), e.getValue().getY() - 9, 0xFFBBBBBB);
        int y = top + ROWS * ROW + 80;
        String info;
        try {
            Settings s = Settings.GSON.fromJson(Settings.GSON.toJson(draft), Settings.class);
            s.goldenStackPrice = text("stack"); s.applePrice = text("apple"); s.maxGoldPrice = text("maxGold");
            s.minMarginPercent = Double.parseDouble(text("margin").replace("%", ""));
            long basis = s.costBasis();
            info = String.format("Sell/apple $%s | Cost/apple $%s at gold $%s | Margin %.1f%%",
                Settings.fmt(Math.round(s.sellPerApple())), Settings.fmt(Math.round(s.costPerApple(basis))), Settings.fmt(basis), s.margin(basis) * 100)
                + String.format("\nMax gold for %.1f%% margin: $%s | Highest bid allowed: $%s | Keeps $%s in /bal (never below 5%% margin)",
                s.appliedMargin(), Settings.fmt(s.marginMaxGold()), Settings.fmt(s.effectiveMaxGold()), text("keep"))
                + "\nSpent on orders: $" + Settings.fmt(draft.orderSpent) + (Service.balanceNow >= 0 ? " | Balance: $" + Settings.fmt(Service.balanceNow) : "");
        } catch (Exception e) { info = "Enter valid prices to see the margin calculator."; }
        if (!draft.pendingOrder.isEmpty()) info += "\nPENDING (outcome unknown): " + draft.pendingOrder;
        if (draft.remoteEnabled) {
            if (RemoteServer.server == null) info += "\nWEB: not running" + (RemoteServer.error.isEmpty() ? " (restart Minecraft after turning it on)" : ": " + RemoteServer.error);
            else {
                String ts = RemoteServer.tailscaleUrl();
                info += ts != null ? "\nWEB (Tailscale, works anywhere): " + ts.replaceFirst("/\\?token=.*$", "")
                                   : "\nWEB: no Tailscale address on this PC - the link only works on your home network. Is Tailscale connected?";
            }
        }
        if (!message.isEmpty()) info = message + "\n" + info;
        String[] parts = info.split("\n");
        for (int i = 0; i < parts.length; i++)
            for (var line : textRenderer.wrapLines(Text.literal(parts[i]), panel)) {
                boolean warn = (i == 0 && !message.isEmpty()) || parts[i].startsWith("PENDING") || parts[i].startsWith("WEB");
                draw.drawTextWithShadow(textRenderer, line, left, y, warn ? 0xFFFFCC88 : 0xFFCCCCCC); y += 10;
            }
    }

    @Override public boolean shouldPause() { return false; }
}
