package ru.helperbot;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.List;

public class HelperBotMod implements ModInitializer {
    public static final String ID = "helperbot";

    public static final RegistryKey<EntityType<?>> BOT_KEY =
            RegistryKey.of(RegistryKeys.ENTITY_TYPE, Identifier.of(ID, "bot"));

    public static final EntityType<CompanionEntity> BOT = Registry.register(
            Registries.ENTITY_TYPE, BOT_KEY,
            EntityType.Builder.create(CompanionEntity::new, SpawnGroup.CREATURE)
                    .dimensions(0.6f, 1.8f)
                    .maxTrackingRange(10)
                    .build(BOT_KEY));

    @Override
    public void onInitialize() {
        FabricDefaultAttributeRegistry.register(BOT, CompanionEntity.createAttributes());

        // Палка: ПКМ по земле -> бот идёт туда.
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClient || hand != Hand.MAIN_HAND) return ActionResult.PASS;
            if (!player.getStackInHand(hand).isOf(Items.STICK)) return ActionResult.PASS;
            if (!(player instanceof ServerPlayerEntity sp)) return ActionResult.PASS;
            CompanionEntity bot = findBot(sp);
            if (bot == null) {
                sp.sendMessage(Text.literal("У тебя нет бота. Напиши /bot spawn"), true);
                return ActionResult.FAIL;
            }
            bot.commandGoto(hit.getBlockPos().up(), true);
            return ActionResult.SUCCESS;
        });

        // ПКМ по боту: отдать предмет из руки / (Shift) забрать всё / узнать статус. Палка — как раньше, посылает бота.
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (hand != Hand.MAIN_HAND || !(entity instanceof CompanionEntity bot) || !bot.belongsTo(player)) return ActionResult.PASS;
            if (player.getMainHandStack().isOf(Items.STICK)) return ActionResult.PASS;
            if (world.isClient || !(player instanceof ServerPlayerEntity sp)) return ActionResult.SUCCESS;
            bot.onRightClick(sp);
            return ActionResult.SUCCESS;
        });

        // Чат: команды боту начинаются со слова «бот».
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            String text = message.getContent().getString();
            sender.getServer().execute(() -> {
                CompanionEntity bot = findBot(sender);
                if (bot != null) bot.onOwnerChat(sender, text);
            });
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, env) ->
                dispatcher.register(CommandManager.literal("bot")
                        .then(CommandManager.literal("spawn").executes(ctx -> {
                            ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                            if (findBot(p) != null) {
                                ctx.getSource().sendFeedback(() -> Text.literal("Бот уже рядом."), false);
                                return 0;
                            }
                            ServerWorld w = p.getServerWorld();
                            CompanionEntity bot = new CompanionEntity(BOT, w);
                            Vec3d look = p.getRotationVec(1f);
                            bot.refreshPositionAndAngles(p.getX() + look.x * 2, p.getY(), p.getZ() + look.z * 2, p.getYaw() + 180f, 0f);
                            bot.setOwner(p.getUuid());
                            w.spawnEntity(bot);
                            bot.sayBirth();
                            return 1;
                        }))
                        .then(CommandManager.literal("version").executes(ctx -> {
                            ctx.getSource().sendFeedback(() -> Text.literal("Helper Bot " + CompanionEntity.VERSION), false);
                            return 1;
                        }))
                        .then(CommandManager.literal("dismiss").executes(ctx -> {
                            ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                            CompanionEntity bot = findBot(p);
                            if (bot == null) return 0;
                            bot.say("Пока! Зови, если что.");
                            bot.discard();
                            return 1;
                        }))));
    }

    static CompanionEntity findBot(ServerPlayerEntity p) {
        List<CompanionEntity> list = p.getServerWorld().getEntitiesByClass(
                CompanionEntity.class, p.getBoundingBox().expand(300), b -> b.belongsTo(p));
        return list.isEmpty() ? null : list.get(0);
    }
}
