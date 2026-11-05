package com.jinxed.goldcrafter;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;

/** F4: pick any crafting-table item, see its costs and margins, and make it the product. */
final class PlannerScreen extends Screen {
    private TextFieldWidget item;
    private String message = "";
    private int left, top, panel;

    PlannerScreen() { super(Text.literal("Gold Crafter - Item Planner")); }

    @Override protected void init() {
        panel = Math.min(470, width - 20); left = (width - panel) / 2; top = Math.max(18, height / 8);
        item = new TextFieldWidget(textRenderer, left, top + 12, panel - 170, 18, Text.literal("Item"));
        item.setMaxLength(80);
        item.setText(Planner.target != null ? Registries.ITEM.getId(Planner.target).getPath() : Product.path(Product.product));
        addDrawableChild(item);
        addDrawableChild(ButtonWidget.builder(Text.literal("Held item"), b -> {
            if (client.player != null && !client.player.getMainHandStack().isEmpty()) item.setText(Registries.ITEM.getId(client.player.getMainHandStack().getItem()).getPath());
        }).dimensions(left + panel - 165, top + 11, 75, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Analyze"), b -> { message = Planner.start(client, item.getText()); client.setScreen(null); })
            .dimensions(left + panel - 85, top + 11, 85, 20).build());
        int by = height - 30, w3 = (panel - 10) / 3;
        addDrawableChild(ButtonWidget.builder(Text.literal("Use this item"), b -> message = Planner.useProposal(client)).dimensions(left, by, w3, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Back to golden apples"), b -> message = Planner.useGoldenApples(client)).dimensions(left + w3 + 5, by, w3, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Close"), b -> close()).dimensions(left + 2 * (w3 + 5), by, w3, 20).build());
    }

    @Override public void render(DrawContext d, int mouseX, int mouseY, float delta) {
        super.render(d, mouseX, mouseY, delta);
        d.drawCenteredTextWithShadow(textRenderer, title, width / 2, top - 12, 0xFFFFFFFF);
        d.drawTextWithShadow(textRenderer, "Item to craft (id or name, e.g. golden_carrot)", left, top + 2, 0xFFBBBBBB);
        int y = top + 40;
        d.drawTextWithShadow(textRenderer, "Current product: " + Product.name() + "  (" + Product.recipeText + ")", left, y, 0xFFFFC83D);
        y += 14;
        for (String line : Planner.report) {
            for (var l : textRenderer.wrapLines(Text.literal(line), panel)) { d.drawTextWithShadow(textRenderer, l, left, y, line.contains("BELOW") ? 0xFFFF7A6B : 0xFFDDDDDD); y += 10; }
            y += 2;
        }
        if (!message.isEmpty()) d.drawTextWithShadow(textRenderer, message, left, height - 44, 0xFFFFCC88);
    }

    @Override public boolean shouldPause() { return false; }
}
