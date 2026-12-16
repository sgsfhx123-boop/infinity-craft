package molver.stones;

/*
 * Internal creator credit: by Sajjad (Molver)
 * TikTok: @molveramk
 * Java Edition (Fabric 26.1.2) port of the Bedrock "Infinity Craft" add-on (v3.0.4).
 */

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.tree.CommandNode;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.particle.v1.FabricParticleTypes;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.scores.Team;
import net.minecraft.core.Registry;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

public class StonesMod implements ModInitializer {
    public static final String MOD_ID = "stones";

    /** player -> stone whose colour is currently applied to the name (original: currentColor). */
    private static final Map<UUID, Stone> currentColor = new HashMap<>();
    /** dropped stone item entities (original: droppedStones). */
    private static final Map<ItemEntity, Stone> droppedStones = new HashMap<>();
    private static int tickCount = 0;

    // Effects are looked up by id so this works regardless of constant names.
    private static Holder<MobEffect> REGENERATION, STRENGTH, HASTE, SPEED, RESISTANCE;

    private static Holder<MobEffect> effect(String path) {
        return BuiltInRegistries.MOB_EFFECT.get(Identifier.withDefaultNamespace(path)).orElseThrow();
    }

    @Override
    public void onInitialize() {
        // ---- Registration: items + glow particles ----
        for (Stone s : Stone.values()) {
            Identifier itemId = Identifier.fromNamespaceAndPath(MOD_ID, s.key + "_stone");
            Item.Properties props = new Item.Properties()
                .stacksTo(1)
                .setId(ResourceKey.create(Registries.ITEM, itemId))
                .component(DataComponents.ITEM_NAME,
                    Component.translatable("item." + MOD_ID + "." + s.key + "_stone")
                        .withStyle(s.color, ChatFormatting.BOLD));
            s.item = Registry.register(BuiltInRegistries.ITEM, itemId, new StoneItem(props, s));
            s.particle = Registry.register(BuiltInRegistries.PARTICLE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, s.key + "_glow"), FabricParticleTypes.simple());
        }
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.INGREDIENTS).register(output -> {
            for (Stone s : Stone.values()) output.accept(s.item);
        });

        // ---- Stones inside Oh My, Meteors! meteors ----
        MeteorStones.init();

        // ---- Dropped-stone tracking ----
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof ItemEntity ie && ie.getItem().getItem() instanceof StoneItem si) {
                droppedStones.put(ie, si.getStone());
            }
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            if (entity instanceof ItemEntity ie) droppedStones.remove(ie);
        });

        // ---- Main loop: every 4 ticks (same as system.runInterval(..., 4)) ----
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            MeteorManager.tick();
            MeteorStones.tick(server);
            if (server.getTickCount() % 4 == 0) onInterval(server);
        });

        // ---- /stones command (operators) ----
        CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> {
            dispatcher.register(Commands.literal("stones")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .executes(ctx -> {
                    giveStones(ctx.getSource().getPlayerOrException());
                    return Command.SINGLE_SUCCESS;
                })
                .then(Commands.literal("event").executes(ctx -> MeteorStones.cmdEvent(ctx.getSource())))
                .then(Commands.literal("reset").executes(ctx -> MeteorStones.cmdReset(ctx.getSource())))
                .then(Commands.literal("status").executes(ctx -> MeteorStones.cmdStatus(ctx.getSource()))));

            // /meteor [power] : a meteor falls where you are looking (default power 6, max 20)
            dispatcher.register(Commands.literal("meteor")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .executes(ctx -> launchMeteor(ctx.getSource().getPlayerOrException(), 6))
                .then(Commands.argument("power", IntegerArgumentType.integer(1, 20))
                    .executes(ctx -> launchMeteor(ctx.getSource().getPlayerOrException(),
                        IntegerArgumentType.getInteger(ctx, "power")))));
        });

        // ---- "!stones" chat command (operators only), same as the Bedrock version ----
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> {
            if (!message.signedContent().trim().equalsIgnoreCase("!stones")) return true;
            MinecraftServer server = sender.level().getServer();
            CommandNode<CommandSourceStack> node =
                server.getCommands().getDispatcher().getRoot().getChild("stones");
            if (node != null && node.canUse(sender.createCommandSourceStack())) {
                giveStones(sender);
            } else {
                sender.sendSystemMessage(
                    Component.literal("You need Operator permission to use !stones.")
                        .withStyle(ChatFormatting.RED));
            }
            return false; // cancel the chat message
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayer p = handler.getPlayer();
            currentColor.remove(p.getUUID());
            clearTeam(server, p);
        });
    }

    // ------------------------------------------------------------------ meteor

    private static int launchMeteor(ServerPlayer player, int power) {
        net.minecraft.world.phys.Vec3 target = player.pick(100.0, 1.0f, false).getLocation();
        MeteorManager.spawn((ServerLevel) player.level(), target, power);
        player.sendSystemMessage(
            Component.literal("A meteor is coming!").withStyle(ChatFormatting.GOLD));
        return Command.SINGLE_SUCCESS;
    }

    // ------------------------------------------------------------------ inventory

    private static EnumSet<Stone> getOwnedStones(ServerPlayer player) {
        EnumSet<Stone> owned = EnumSet.noneOf(Stone.class);
        // Bedrock "inventory container" = the 36 main slots (hotbar + backpack)
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty() && stack.getItem() instanceof StoneItem si) owned.add(si.getStone());
        }
        return owned;
    }

    private static void giveStones(ServerPlayer player) {
        for (Stone s : Stone.values()) {
            ItemStack stack = new ItemStack(s.item, 1);
            if (!player.getInventory().add(stack)) player.drop(stack, false);
        }
        player.sendSystemMessage(
            Component.literal("You received all 5 stones!").withStyle(ChatFormatting.GREEN));
    }

    // ------------------------------------------------------------------ powers

    private static void apply(ServerPlayer player, Holder<MobEffect> effect, int amplifier) {
        // duration 25 ticks, amplifier, no particles (icon still shown)
        player.addEffect(new MobEffectInstance(effect, 25, amplifier, false, false, true));
    }

    private static void onInterval(MinecraftServer server) {
        if (REGENERATION == null) {
            REGENERATION = effect("regeneration");
            STRENGTH = effect("strength");
            HASTE = effect("haste");
            SPEED = effect("speed");
            RESISTANCE = effect("resistance");
        }
        tickCount += 1;

        showDroppedStoneEffects();

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            EnumSet<Stone> owned = getOwnedStones(player);

            // Powers stack when several stones are held.
            if (owned.contains(Stone.RED)) apply(player, REGENERATION, 1);
            if (owned.contains(Stone.YELLOW)) {
                apply(player, STRENGTH, 1);
                apply(player, HASTE, 0);
            }
            if (owned.contains(Stone.BLUE)) apply(player, SPEED, 1);
            if (owned.contains(Stone.BLACK)) apply(player, RESISTANCE, 1);
            if (owned.contains(Stone.GREEN)) player.getFoodData().setFoodLevel(20);

            // Visual side-lines + coloured name only when exactly one stone is owned.
            if (owned.size() == 1) {
                Stone selected = owned.iterator().next();
                if (currentColor.get(player.getUUID()) != selected) {
                    setNameColor(server, player, selected);
                    currentColor.put(player.getUUID(), selected);
                }
                showPlayerOutline(player, selected);
            } else if (currentColor.containsKey(player.getUUID())) {
                clearTeam(server, player);
                currentColor.remove(player.getUUID());
            }
        }
    }

    // ------------------------------------------------------------------ name colour
    // Java players can't get a custom name tag directly, so a coloured scoreboard
    // team is used (the name is shown in the stone's colour above the head / in tab).

    private static void runCommand(MinecraftServer server, String command) {
        server.getCommands().performPrefixedCommand(
            server.createCommandSourceStack().withSuppressedOutput(), command);
    }

    private static void setNameColor(MinecraftServer server, ServerPlayer player, Stone stone) {
        Team existing = player.getTeam();
        if (existing != null && !existing.getName().startsWith("stones_")) return; // don't override user teams
        String team = "stones_" + stone.key;
        runCommand(server, "team add " + team); // fails silently if it already exists
        runCommand(server, "team modify " + team + " color " + stone.color.getName());
        runCommand(server, "team join " + team + " " + player.getScoreboardName());
    }

    private static void clearTeam(MinecraftServer server, ServerPlayer player) {
        Team t = player.getTeam();
        if (t != null && t.getName().startsWith("stones_")) {
            runCommand(server, "team leave " + player.getScoreboardName());
        }
    }

    // ------------------------------------------------------------------ particles

    private static void glow(ServerLevel level, Stone stone, double x, double y, double z) {
        level.sendParticles(stone.particle, x, y, z, 1, 0.0, 0.0, 0.0, 0.0);
    }

    // Energy flares around a dropped stone, tinted to match that stone.
    private static void showDroppedStoneEffects() {
        Iterator<Map.Entry<ItemEntity, Stone>> it = droppedStones.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<ItemEntity, Stone> entry = it.next();
            ItemEntity e = entry.getKey();
            if (e.isRemoved() || !(e.level() instanceof ServerLevel level)) {
                it.remove();
                continue;
            }
            Stone stone = entry.getValue();
            double px = e.getX(), py = e.getY(), pz = e.getZ();
            double phase = tickCount * 0.16;

            for (int i = 0; i < 12; i++) {
                double a = (Math.PI * 2 * i / 12) + phase;
                double r = 0.34 + 0.035 * Math.sin(phase * 1.7 + i);
                glow(level, stone,
                    px + Math.cos(a) * r,
                    py + 0.12 + 0.035 * Math.sin(phase + i),
                    pz + Math.sin(a) * r);
            }
            for (int i = 0; i < 5; i++) {
                double a = phase * 0.7 + i * (Math.PI * 2 / 5);
                double h = 0.22 + ((tickCount + i * 3) % 8) * 0.045;
                glow(level, stone,
                    px + Math.cos(a) * (0.16 + h * 0.18),
                    py + h,
                    pz + Math.sin(a) * (0.16 + h * 0.18));
            }
        }
    }

    // Four close vertical light-lines tracing the player's body sides.
    private static void showPlayerOutline(ServerPlayer player, Stone stone) {
        ServerLevel level = (ServerLevel) player.level();
        double halfWidth = 0.30, halfDepth = 0.22, bottom = 0.04, top = 1.76;
        int segments = 22;
        for (int sx : new int[]{-1, 1}) {
            for (int sz : new int[]{-1, 1}) {
                for (int j = 0; j <= segments; j++) {
                    double h = bottom + ((top - bottom) * j / segments);
                    glow(level, stone,
                        player.getX() + sx * halfWidth,
                        player.getY() + h,
                        player.getZ() + sz * halfDepth);
                }
            }
        }
    }
}
