package me.aleksilassila.litematica.printer.gametest;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.malilib.util.LayerMode;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.SelectionType;
import me.aleksilassila.litematica.printer.handler.ModuleManager;
import me.aleksilassila.litematica.printer.interfaces.compat.ChainVeinCompat;
import me.aleksilassila.litematica.printer.printer.inventory.MaterialPreparation;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Survival regression: switch to a real tool, finish the break, then replace the block. */
@SuppressWarnings("UnstableApiUsage")
final class ChainBreakScenario {
    // The preceding server break can still drop dirt. Use independent positions and material.
    private static final BlockPos HARD = new BlockPos(2, 64, -1);
    private static final BlockPos TARGET = HARD.east();

    private ChainBreakScenario() {}

    static void run(ClientGameTestContext context, TestSingleplayerContext world) {
        var server = world.getServer();
        // Only unregister on this connection. The normal server path was tested immediately before.
        server.runOnServer(mc -> {
            var player = mc.getPlayerList().getPlayers().getFirst();
            var mining = ServerPlayNetworking.getReceived(player).stream()
                    .filter(id -> id.getNamespace().equals("chainveinfabric") && id.getPath().startsWith("mine"))
                    .findFirst().orElseThrow();
            ServerPlayNetworking.unregisterReceiver(player.connection, mining);
            var inventory = player.getInventory();
            inventory.clearContent();
            inventory.setSelectedSlot(0);
            inventory.setItem(0, new ItemStack(Items.OAK_PLANKS, 4));
            ItemStack ineffective = new ItemStack(Items.COPPER_PICKAXE);
            ineffective.remove(DataComponents.TOOL);
            inventory.setItem(1, ineffective);
            inventory.setItem(2, new ItemStack(Items.WOODEN_PICKAXE));
            inventory.setItem(9, new ItemStack(Items.COPPER_PICKAXE));
            player.inventoryMenu.sendAllDataToRemote();
            mc.overworld().setBlockAndUpdate(HARD, Blocks.OBSIDIAN.defaultBlockState());
            mc.overworld().setBlockAndUpdate(TARGET, Blocks.STONE.defaultBlockState());
        });
        server.runCommand("tp @p 3.5 64 -3.5");
        context.runOnClient(client -> client.player.getInventory().setSelectedSlot(0));
        context.waitFor(client -> ClientPlayNetworking.getSendable().stream()
                .noneMatch(id -> id.getNamespace().equals("chainveinfabric") && id.getPath().startsWith("mine"))
                && client.level.getBlockState(TARGET).is(Blocks.STONE)
                && client.level.getBlockState(HARD).is(Blocks.OBSIDIAN)
                && client.player.getMainHandItem().is(Items.OAK_PLANKS)
                && client.player.getInventory().getItem(9).is(Items.COPPER_PICKAXE), 200);
        try {
            context.runOnClient(client -> {
                Configs.Print.USE_QUICK_SHULKER.setBooleanValue(false);
                if (MaterialPreparation.prepareHarvestTool(client.player, Blocks.OBSIDIAN.defaultBlockState())
                        != MaterialPreparation.Result.UNAVAILABLE || !client.player.getMainHandItem().is(Items.OAK_PLANKS)) {
                    throw new AssertionError("A low-tier tool qualified for obsidian");
                }
                configure();
            });
            context.waitFor(client -> ChainVeinCompat.hasPendingMineJobs(), 200);
            context.waitFor(client -> {
                if (ChainVeinCompat.hasPendingMineJobs()) {
                    ItemStack hand = client.player.getMainHandItem();
                    if (!hand.is(Items.COPPER_PICKAXE)
                            || !hand.isCorrectToolForDrops(Blocks.STONE.defaultBlockState())) {
                        throw new AssertionError("Wrong hand during client mining: " + hand);
                    }
                }
                return client.level.getBlockState(TARGET).is(Blocks.OAK_PLANKS);
            }, 300);
            context.runOnClient(client -> Configs.Core.WORK_SWITCH.setBooleanValue(false));
            context.waitTicks(4);
            server.runOnServer(mc -> {
                var inventory = mc.getPlayerList().getPlayers().getFirst().getInventory();
                if (!mc.overworld().getBlockState(HARD).is(Blocks.OBSIDIAN)
                        || !mc.overworld().getBlockState(TARGET).is(Blocks.OAK_PLANKS)
                        || inventory.countItem(Items.OAK_PLANKS) != 3
                        || inventory.getNonEquipmentItems().stream().noneMatch(stack ->
                                stack.is(Items.COPPER_PICKAXE) && stack.getDamageValue() == 1)) {
                    throw new AssertionError("Unexpected server state: hard=" + mc.overworld().getBlockState(HARD)
                            + ", target=" + mc.overworld().getBlockState(TARGET)
                            + ", planks=" + inventory.countItem(Items.OAK_PLANKS) + ", hotbar=" + inventory.getSelectedSlot()
                            + ", stacks=" + inventory.getNonEquipmentItems().stream().filter(stack -> !stack.isEmpty())
                                    .map(stack -> stack + " damage=" + stack.getDamageValue()).toList());
                }
            });
            System.out.println("[ChainBreakScenario] PASS client mining, tool tier, exact stack and replacement");
        } finally {
            context.runOnClient(client -> {
                Configs.Core.WORK_SWITCH.setBooleanValue(false);
                Configs.Print.ENABLED.setBooleanValue(false);
                Configs.Print.BREAK_WRONG_BLOCK.setBooleanValue(false);
                ModuleManager.PRINT.resetScanState();
                TestSchematicRegion.clear();
                var schematic = SchematicWorldHandler.getSchematicWorld();
                schematic.setBlock(TARGET, Blocks.AIR.defaultBlockState(), 3);
                schematic.setBlock(HARD, Blocks.AIR.defaultBlockState(), 3);
            });
        }
    }

    private static void configure() {
        var schematic = SchematicWorldHandler.getSchematicWorld();
        schematic.setBlock(HARD, Blocks.OAK_PLANKS.defaultBlockState(), 3);
        schematic.setBlock(TARGET, Blocks.OAK_PLANKS.defaultBlockState(), 3);
        TestSchematicRegion.activate(HARD, TARGET);
        DataManager.getRenderLayerRange().setLayerMode(LayerMode.ALL);
        Configs.Print.PRINT_SELECTION_TYPE.setOptionListValue(SelectionType.LITEMATICA_SELECTION);
        Configs.Print.PRINT_SKIP.setBooleanValue(false);
        Configs.Print.BREAK_WRONG_BLOCK.setBooleanValue(true);
        Configs.Print.BREAK_COOLDOWN.setIntegerValue(3);
        Configs.Placement.PRINT_USE_PACKET.setBooleanValue(true);
        Configs.Placement.PLACE_BLOCKS_PER_TICK.setIntegerValue(8);
        Configs.Print.ENABLED.setBooleanValue(true);
        ModuleManager.PRINT.resetScanState();
        Configs.Core.WORK_SWITCH.setBooleanValue(true);
    }
}
