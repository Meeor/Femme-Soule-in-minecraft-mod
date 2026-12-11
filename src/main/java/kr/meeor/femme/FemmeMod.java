package kr.meeor.femme;

import kr.meeor.femme.server.FemmeServer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;

public final class FemmeMod implements ModInitializer {
    public static final Item HELL_PASS = pass("hell_pass", false);
    public static final Item REBIRTH_PASS = pass("rebirth_pass", true);
    public static final Block STOOL = stool();
    public static final Block MAT_COUNTER = counter();
    public static final Block BOTTLE_SHELF = bottleShelf();

    private static Block stool() {
        var key = ResourceKey.create(Registries.BLOCK,id("stool"));
        return Registry.register(BuiltInRegistries.BLOCK,key,new Block(BlockBehaviour.Properties.of()
                .sound(SoundType.WOOD).strength(-1,3600000).noOcclusion().setId(key)) {
            @Override protected net.minecraft.world.phys.shapes.VoxelShape getShape(
                    net.minecraft.world.level.block.state.BlockState state, net.minecraft.world.level.BlockGetter world,
                    net.minecraft.core.BlockPos pos, net.minecraft.world.phys.shapes.CollisionContext context) {
                return Block.box(2,0,2,14,8,14);
            }
        });
    }
    private static Block counter() {
        var key = ResourceKey.create(Registries.BLOCK,id("mat_counter"));
        return Registry.register(BuiltInRegistries.BLOCK,key,new Block(BlockBehaviour.Properties.of()
                .sound(SoundType.WOOD).strength(-1,3600000).setId(key)));
    }

    private static Block bottleShelf() {
        var key = ResourceKey.create(Registries.BLOCK, id("bottle_shelf"));
        return Registry.register(BuiltInRegistries.BLOCK, key, new Block(BlockBehaviour.Properties.of()
                .sound(SoundType.GLASS).strength(-1, 3_600_000).noCollision().noOcclusion()
                .lightLevel(state -> 4).setId(key)));
    }

    public static Identifier id(String name) { return Identifier.fromNamespaceAndPath("femme", name); }

    private static Item pass(String name, boolean rebirth) {
        var key = ResourceKey.create(Registries.ITEM, id(name));
        return Registry.register(BuiltInRegistries.ITEM, key, new Item(new Item.Properties().setId(key).stacksTo(1)) {
            @Override public InteractionResult use(Level level, Player player, InteractionHand hand) {
                if (!(player instanceof ServerPlayer serverPlayer)) return InteractionResult.SUCCESS;
                boolean used = rebirth
                        ? Tavern.canGivePass(serverPlayer) && FemmeServer.rebirth(serverPlayer, hand)
                        : FemmeServer.enter(serverPlayer, hand);
                return used ? InteractionResult.SUCCESS_SERVER : InteractionResult.FAIL;
            }
        });
    }

    @Override public void onInitialize() {
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, id("tavern"), FabricCreativeModeTab.builder()
                .title(Component.translatable("itemGroup.femme.tavern"))
                .icon(HELL_PASS::getDefaultInstance)
                .displayItems((parameters, output) -> { output.accept(HELL_PASS); output.accept(REBIRTH_PASS); })
                .build());
        FemmeNet.register();
        FemmeServer.init();
        PlayerBlockBreakEvents.BEFORE.register((level,player,pos,state,entity) -> level.dimension() != Tavern.DIMENSION);
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (player instanceof ServerPlayer visitor && FemmeServer.confined(visitor) && Tavern.contains(visitor)) {
                InteractionResult interaction = Tavern.interact(visitor, hit.getBlockPos(), hand);
                return interaction == InteractionResult.PASS ? InteractionResult.FAIL : interaction;
            }
            return InteractionResult.PASS;
        });
    }
}
