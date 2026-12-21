package pl.buildbot;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;

public class BuildScreen extends Screen {

    private static final int W = 200, H = 250;
    private TextFieldWidget field;
    private int px, py;

    public BuildScreen() {
        super(Text.literal("BuildBot"));
    }

    @Override
    protected void init() {
        BuildBot.refreshRemaining();
        px = (this.width - W) / 2;
        py = Math.max(4, (this.height - H) / 2);

        // siatka ekwipunku: rząd 0 = pasek szybki, potem 3 rzędy ekwipunku
        for (int i = 0; i < 36; i++) {
            final int idx = i;
            int col = i % 9, row = i / 9;
            addDrawableChild(ButtonWidget.builder(Text.empty(), b -> BuildBot.pickFromSlot(idx))
                    .dimensions(px + 10 + col * 20, py + 94 + row * 20, 20, 20).build());
        }

        field = new TextFieldWidget(this.textRenderer, px + 10, py + 180, 136, 20, Text.literal("id bloku"));
        field.setMaxLength(64);
        field.setPlaceholder(Text.literal("id bloku, np. stone"));
        addDrawableChild(field);
        addDrawableChild(ButtonWidget.builder(Text.literal("Ustaw"), b -> BuildBot.setBlockById(field.getText()))
                .dimensions(px + 150, py + 180, 40, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Start"), b -> BuildBot.begin())
                .dimensions(px + 10, py + 206, 58, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Stop"), b -> BuildBot.stop("BuildBot STOP"))
                .dimensions(px + 70, py + 206, 58, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal(shiftLabel()), b -> {
            BuildBot.sneak = !BuildBot.sneak;
            b.setMessage(Text.literal(shiftLabel()));
        }).dimensions(px + 130, py + 206, 62, 20).build());
    }

    private String shiftLabel() {
        return "Shift: " + (BuildBot.sneak ? "TAK" : "NIE");
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    // Własne tło bez rozmycia (żeby panel nie był rozmywany)
    @Override
    public void renderBackground(DrawContext ctx, int mouseX, int mouseY, float delta) {
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        ctx.fill(0, 0, this.width, this.height, 0x66000000);
        ctx.fill(px, py, px + W, py + H, 0xE0101018);
        ctx.fill(px, py, px + W, py + 1, 0xFF55AAFF);

        super.render(ctx, mouseX, mouseY, delta);

        long sec = BuildBot.runTicks / 20;
        line(ctx, "BuildBot", px + 10, py + 8, 0xFF55AAFF);

        ctx.drawItem(new ItemStack(BuildBot.block), px + 10, py + 20);
        line(ctx, BuildBot.block.getName().getString(), px + 32, py + 24, 0xFFFFFFFF);

        line(ctx, "Stan: " + (BuildBot.running ? "buduje" : "zatrzymany"), px + 10, py + 42, 0xFFFFFFFF);
        line(ctx, String.format("Czas pracy: %02d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60), px + 10, py + 54, 0xFFFFFFFF);
        line(ctx, "Postawiono: " + BuildBot.placed + "   Zostało: " + (BuildBot.remaining < 0 ? "?" : BuildBot.remaining),
                px + 10, py + 66, 0xFFFFD84A);
        line(ctx, "Kliknij blok z ekwipunku:", px + 10, py + 82, 0xFFAAAAAA);

        // ikony w siatce + podświetlenie wybranego bloku
        if (this.client != null && this.client.player != null) {
            for (int i = 0; i < 36; i++) {
                int x = px + 10 + (i % 9) * 20, y = py + 94 + (i / 9) * 20;
                ItemStack st = this.client.player.getInventory().getStack(i);
                if (st.isEmpty()) continue;
                ctx.drawItem(st, x + 2, y + 2);
                if (st.isOf(BuildBot.block)) {
                    int c = 0xFF55FF55;
                    ctx.fill(x, y, x + 20, y + 1, c);
                    ctx.fill(x, y + 19, x + 20, y + 20, c);
                    ctx.fill(x, y, x + 1, y + 20, c);
                    ctx.fill(x + 19, y, x + 20, y + 20, c);
                }
            }
        }
        line(ctx, "Bot jest wstrzymany przy otwartym oknie.", px + 10, py + 234, 0xFF999999);
    }

    private void line(DrawContext ctx, String s, int x, int y, int color) {
        ctx.drawTextWithShadow(this.textRenderer, Text.literal(s), x, y, color);
    }
}
