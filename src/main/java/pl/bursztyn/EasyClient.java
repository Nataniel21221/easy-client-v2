package pl.bursztyn;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.block.Blocks;
import net.minecraft.block.ShapeContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.Camera;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.*;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.minecraft.client.gui.PlayerSkinDrawer;
import net.minecraft.util.ActionResult;
import java.util.*;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

public class EasyClient implements ClientModInitializer {
    static final String[] NAMES = {"KillAura", "AutoTrap", "Tracers", "NameTags", "ESP"};
    static final int[] KEYS = {GLFW.GLFW_KEY_R, GLFW.GLFW_KEY_Y, GLFW.GLFW_KEY_U, GLFW.GLFW_KEY_I, GLFW.GLFW_KEY_O};
    final boolean[] on = new boolean[NAMES.length];
    final KeyBinding[] binds = new KeyBinding[NAMES.length];
    int trapDelay;
    double range = 3.0;          // zasięg aury w blokach
    boolean trapMobs = true;     // AutoTrap także na moby (do testów w singlu)
    int tab, color;
    static final int[] COLORS = {0xFFB000, 0x40D0FF, 0xFF4080, 0x60FF60};
    KeyBinding menuKey;
    record Effect(Vec3d pos, long start, boolean star) {}
    final List<Effect> effects = new ArrayList<>();
    final Map<LivingEntity, Long> hit = new HashMap<>(); // ostatnio uderzone cele
    boolean wasOnGround;

    @Override
    public void onInitializeClient() {
        for (int i = 0; i < NAMES.length; i++)
            binds[i] = KeyBindingHelper.registerKeyBinding(
                new KeyBinding(NAMES[i], InputUtil.Type.KEYSYM, KEYS[i], "Easy Client"));
        menuKey = KeyBindingHelper.registerKeyBinding(
            new KeyBinding("Menu", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, "Easy Client"));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientTickEvents.END_CLIENT_TICK.register(this::watch);
        AttackEntityCallback.EVENT.register((player, world, hand, entity, result) -> {
            if (world.isClient && entity instanceof LivingEntity l) hit.put(l, System.currentTimeMillis());
            return ActionResult.PASS;
        });
        HudRenderCallback.EVENT.register((ctx, counter) -> hud(ctx, counter.getTickDelta(true)));
    }

    void tick(MinecraftClient mc) {
        for (int i = 0; i < NAMES.length; i++)
            while (binds[i].wasPressed()) {
                on[i] = !on[i];
                if (mc.player != null)
                    mc.player.sendMessage(Text.literal(NAMES[i] + (on[i] ? " ON" : " OFF")), true);
            }
        while (menuKey.wasPressed())
            if (mc.currentScreen == null) mc.setScreen(new Menu());
        if (mc.player == null || mc.world == null || mc.interactionManager == null
                || mc.currentScreen != null || mc.player.isSpectator()) return;
        if (on[0]) aura(mc);
        if (on[1]) trap(mc);
    }

    void watch(MinecraftClient mc) {
        if (mc.player == null) { hit.clear(); effects.clear(); return; }
        long now = System.currentTimeMillis();
        hit.entrySet().removeIf(e -> {
            LivingEntity l = e.getKey();
            if (l.isDead()) { // zginął niedługo po naszym ciosie
                effects.add(new Effect(l.getPos().add(0, l.getHeight() / 2, 0), now, true));
                return true;
            }
            return now - e.getValue() > 3000 || l.isRemoved();
        });
        boolean ground = mc.player.isOnGround();
        if (wasOnGround && !ground && mc.player.getVelocity().y > 0)
            effects.add(new Effect(new Vec3d(mc.player.getX(), mc.player.prevY + 0.05, mc.player.getZ()), now, false));
        wasOnGround = ground;
        effects.removeIf(e -> now - e.start() > 1000);
    }

    void drawEffects(MinecraftClient mc, DrawContext ctx, int w, int h) {
        long now = System.currentTimeMillis();
        for (Effect e : effects) {
            float t = Math.min((now - e.start()) / 1000f, 1f);
            int color = ((int) (255 * (1 - t * 0.9f)) << 24) | (e.star() ? 0xFFE040 : 0x40D0FF);
            if (e.star()) {
                for (int i = 0; i < 16; i++) {
                    double a = i * Math.PI / 8, r = t * 2;
                    Vector3f s = project(mc, e.pos().add(Math.cos(a) * r, (i % 3) * t, Math.sin(a) * r), w, h);
                    if (s.z > 0) ctx.drawCenteredTextWithShadow(mc.textRenderer, "★", (int) s.x, (int) s.y, color);
                }
            } else {
                Vector3f prev = null;
                double r = 0.3 + t * 1.2;
                for (int i = 0; i <= 32; i++) {
                    double a = i * Math.PI / 16;
                    Vector3f s = project(mc, e.pos().add(Math.cos(a) * r, 0, Math.sin(a) * r), w, h);
                    if (prev != null && s.z > 0 && prev.z > 0) line(ctx, prev.x, prev.y, s.x, s.y, color);
                    prev = s;
                }
            }
        }
    }

    void aura(MinecraftClient mc) {
        if (mc.player.getAttackCooldownProgress(0.5f) < 1f) return;
        LivingEntity best = null;
        double bestDist = range * range;
        for (var e : mc.world.getEntities()) {
            if (e == mc.player || !(e instanceof LivingEntity l) || !l.isAlive()) continue;
            if (!(e instanceof PlayerEntity) && !(e instanceof Monster)) continue;
            double d = e.getBoundingBox().squaredMagnitude(mc.player.getEyePos());
            if (d <= bestDist) { best = l; bestDist = d; }
        }
        if (best == null) return;
        mc.interactionManager.attackEntity(mc.player, best);
        mc.player.swingHand(Hand.MAIN_HAND);
    }

    void trap(MinecraftClient mc) {
        if (trapDelay > 0) { trapDelay--; return; }
        LivingEntity target = null;
        for (var e : mc.world.getEntities()) {
            if (e == mc.player || !(e instanceof LivingEntity l) || !l.isAlive() || l.isSpectator()) continue;
            if (!(l instanceof PlayerEntity) && !(trapMobs && l instanceof Monster)) continue;
            if (mc.player.distanceTo(l) <= 5f
                    && (target == null || mc.player.distanceTo(l) < mc.player.distanceTo(target)))
                target = l;
        }
        if (target == null) return;

        int slot = -1;
        for (int i = 0; i < 9; i++)
            if (mc.player.getInventory().getStack(i).isOf(Items.OBSIDIAN)) { slot = i; break; }
        if (slot == -1) {
            mc.player.sendMessage(Text.literal("AutoTrap: brak obsydianu na hotbarze"), true);
            return;
        }

        BlockPos f = target.getBlockPos();
        BlockPos[] spots = {
            f.north(), f.south(), f.east(), f.west(),
            f.north().up(), f.south().up(), f.east().up(), f.west().up(),
            f.north().up(2), f.up(2)
        };
        for (BlockPos pos : spots) {
            if (!mc.world.getBlockState(pos).isReplaceable()) continue;
            if (!mc.world.canPlace(Blocks.OBSIDIAN.getDefaultState(), pos, ShapeContext.absent())) continue;
            for (Direction dir : Direction.values()) {
                BlockPos support = pos.offset(dir);
                if (mc.world.getBlockState(support).isReplaceable()) continue;
                Direction face = dir.getOpposite();
                Vec3d hit = Vec3d.ofCenter(support).add(Vec3d.of(face.getVector()).multiply(0.5));
                if (mc.player.getEyePos().distanceTo(hit) > 4.5) continue;
                int old = mc.player.getInventory().selectedSlot;
                mc.player.getInventory().selectedSlot = slot;
                mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND,
                    new BlockHitResult(hit, face, support, false));
                mc.player.swingHand(Hand.MAIN_HAND);
                mc.player.getInventory().selectedSlot = old;
                trapDelay = 2;
                return;
            }
        }
    }

    void hud(DrawContext ctx, float delta) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.world == null || mc.options.hudHidden) return;
        int w = ctx.getScaledWindowWidth(), h = ctx.getScaledWindowHeight();

        drawEffects(mc, ctx, w, h);
        PlayerSkinDrawer.draw(ctx, mc.player.getSkinTextures(), w - 28, 4, 24); // główka w prawym rogu

        // visuals: znak wodny i lista włączonych modułów
        ctx.drawTextWithShadow(mc.textRenderer, "Easy Client", 4, 4, 0xFFFFB000);
        for (int i = 0, y = 16; i < NAMES.length; i++)
            if (on[i]) { ctx.drawTextWithShadow(mc.textRenderer, NAMES[i], 4, y, 0xFFFFFFFF); y += 10; }

        if (!on[2] && !on[3] && !on[4]) return;
        for (var p : mc.world.getPlayers()) {
            if (p == mc.player || p.isSpectator()) continue;
            Vec3d base = p.getLerpedPos(delta);
            Vector3f feet = project(mc, base, w, h);
            Vector3f head = project(mc, base.add(0, p.getHeight() + 0.3, 0), w, h);
            if (on[2]) tracer(ctx, feet, w, h);
            if (feet.z <= 0 || head.z <= 0) continue;
            if (on[4]) {
                int bh = (int) (feet.y - head.y), bw = bh / 2;
                ctx.drawBorder((int) head.x - bw / 2, (int) head.y, bw, bh, 0xFFFF4040);
            }
            if (on[3]) {
                String tag = p.getName().getString() + " " + Math.round(p.getHealth() + p.getAbsorptionAmount())
                        + "HP " + Math.round(mc.player.distanceTo(p)) + "m";
                int half = mc.textRenderer.getWidth(tag) / 2 + 2;
                ctx.fill((int) head.x - half, (int) head.y - 12, (int) head.x + half, (int) head.y - 1, 0x90000000);
                ctx.drawCenteredTextWithShadow(mc.textRenderer, tag, (int) head.x, (int) head.y - 10, 0xFFFFFFFF);
            }
        }
    }

    // zwraca x, y na ekranie; z > 0 oznacza, że punkt jest przed kamerą
    Vector3f project(MinecraftClient mc, Vec3d pos, int w, int h) {
        Camera cam = mc.gameRenderer.getCamera();
        Vector3f v = pos.subtract(cam.getPos()).toVector3f();
        v.rotate(new Quaternionf(cam.getRotation()).conjugate());
        float depth = -v.z;
        float scale = (float) (h / 2.0 / Math.tan(Math.toRadians(mc.options.getFov().getValue()) / 2));
        float div = Math.max(Math.abs(depth), 0.1f);
        float x = w / 2f + v.x / div * scale, y = h / 2f - v.y / div * scale;
        if (depth <= 0) { // cel za plecami: linia idzie w stronę krawędzi ekranu
            float len = Math.max((float) Math.hypot(v.x, v.y), 0.01f);
            x = w / 2f + v.x / len * w;
            y = h / 2f - v.y / len * w;
        }
        return new Vector3f(x, y, depth);
    }

    void tracer(DrawContext ctx, Vector3f t, int w, int h) {
        if (t.z > 0 && t.x >= 0 && t.x <= w && t.y >= 0 && t.y <= h) {
            // cienka, półprzezroczysta linia od dołu ekranu
            var m = ctx.getMatrices();
            m.push();
            m.translate(w / 2f, h - 1, 0);
            m.multiply(RotationAxis.POSITIVE_Z.rotation((float) Math.atan2(t.y - h + 1, t.x - w / 2f)));
            m.scale(1, 0.5f, 1);
            ctx.fill(0, 0, (int) Math.hypot(t.x - w / 2f, t.y - h + 1), 1, 0x80000000 | COLORS[color]);
            m.pop();
        } else { // cel poza ekranem: tylko mała kropka przy celowniku
            double a = Math.atan2(t.y - h / 2f, t.x - w / 2f);
            int x = (int) (w / 2f + Math.cos(a) * 40), y = (int) (h / 2f + Math.sin(a) * 40);
            ctx.fill(x - 1, y - 1, x + 2, y + 2, 0xFF000000 | COLORS[color]);
        }
    }

    class Menu extends Screen {
        Menu() { super(Text.literal("Easy Client")); }

        @Override
        protected void init() {
            String[] tabs = {"Combat", "Visuals", "Ustawienia"};
            for (int i = 0; i < 3; i++) {
                int n = i;
                button(width / 2 - 153 + i * 102, 40, 100, (tab == i ? "> " : "") + tabs[i], () -> tab = n);
            }
            int x = width / 2 - 75;
            if (tab == 0) {
                toggle(x, 70, 0);
                addDrawableChild(new SliderWidget(x, 94, 150, 20, Text.empty(), (range - 2) / 2.5) {
                    { updateMessage(); }
                    @Override protected void updateMessage() {
                        setMessage(Text.literal(String.format("Zasięg aury: %.1f", range)));
                    }
                    @Override protected void applyValue() { range = Math.round((2 + value * 2.5) * 10) / 10.0; }
                });
                toggle(x, 118, 1);
                button(x, 142, 150, "Trap na moby: " + (trapMobs ? "TAK" : "NIE"), () -> trapMobs = !trapMobs);
            } else if (tab == 1) {
                for (int i = 2; i < NAMES.length; i++) toggle(x, 70 + (i - 2) * 24, i);
            } else {
                String[] c = {"pomarańczowy", "niebieski", "różowy", "zielony"};
                button(x, 70, 150, "Tracery: " + c[color], () -> color = (color + 1) % COLORS.length);
                button(x, 94, 150, "Wyłącz wszystko", () -> Arrays.fill(on, false));
            }
        }

        void toggle(int x, int y, int i) {
            button(x, y, 150, NAMES[i] + ": " + (on[i] ? "ON" : "OFF"), () -> on[i] = !on[i]);
        }

        void button(int x, int y, int w, String label, Runnable action) {
            addDrawableChild(ButtonWidget.builder(Text.literal(label), b -> { action.run(); clearAndInit(); })
                .dimensions(x, y, w, 20).build());
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
            super.render(ctx, mouseX, mouseY, delta);
            ctx.drawCenteredTextWithShadow(textRenderer, title, width / 2, 24, 0xFF000000 | COLORS[color]);
        }

        @Override
        public boolean shouldPause() { return false; }
    }

    void line(DrawContext ctx, float x1, float y1, float x2, float y2, int color) {
        var m = ctx.getMatrices();
        m.push();
        m.translate(x1, y1, 0);
        m.multiply(RotationAxis.POSITIVE_Z.rotation((float) Math.atan2(y2 - y1, x2 - x1)));
        ctx.fill(0, 0, (int) Math.min(Math.hypot(x2 - x1, y2 - y1), 4000), 1, color);
        m.pop();
    }
}
