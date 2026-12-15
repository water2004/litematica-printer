package me.aleksilassila.litematica.printer.gametest;

import org.edtp.networkchaos.api.ChaosConfig;
import org.edtp.networkchaos.api.ExactDropRule;
import org.edtp.networkchaos.api.NetworkChaos;
import org.edtp.networkchaos.api.TrafficDirection;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.data.EntityDataManager;
import fi.dy.masa.litematica.selection.AreaSelection;
import fi.dy.masa.litematica.selection.Box;
import fi.dy.masa.litematica.selection.SelectionMode;
import fi.dy.masa.malilib.util.LayerMode;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.FillBlockModeType;
import me.aleksilassila.litematica.printer.enums.FillModeFacingType;
import me.aleksilassila.litematica.printer.enums.AreaSelectionType;
import me.aleksilassila.litematica.printer.handler.ModuleManager;
import me.aleksilassila.litematica.printer.printer.inventory.MaterialPreparation;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.InventoryUtilsAccessor;
import me.aleksilassila.litematica.printer.utils.ServuxHandItemConfirmation;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

/** Verifies that an unconfirmed server hand can never produce a wrong block. */
@SuppressWarnings("UnstableApiUsage")
public final class ServuxHandConfirmationGameTest implements FabricClientGameTest {
    private static final List<BlockPos> TARGETS = java.util.stream.IntStream
            .rangeClosed(2, 5)
            .mapToObj(x -> new BlockPos(x, 64, 0))
            .toList();
    private static final int MATERIAL_COUNT = 16;
    private static final int PACKET_DROPS = 3;

    @Override
    public void runTest(ClientGameTestContext context) {
        if (GameTestMode.isAnyPerformance()) return;
        if (GameTestMode.isBedrockIntegration()) return;
        if (Boolean.getBoolean("litematica-printer.gametest.quickshulkerStress")) return;
        if (!Boolean.getBoolean("litematica-printer.gametest.servux")) return;

        TestServuxProtocol.register();
        runWithLoss(context, false);
        runWithLoss(context, true);
    }

    private static void runWithLoss(ClientGameTestContext context, boolean dropSwap) {
        NetworkChaos.reset();
        TestServuxProtocol.resetCounters();
        try (TestDedicatedServerContext server = context.worldBuilder().createServer();
             var connection = server.connect()) {
            server.runCommand("gamemode survival @p");
            prepareWorldAndInventory(context, server);
            server.runCommand("tp @p 3.5 65 -2.5");
            connection.waitForChunksDownload();

            if (!dropSwap) {
                // First connection: enable only after the idle channel is locked.
                // A reconnect may already have negotiated the channel on join.
                context.runOnClient(client ->
                        Configs.Print.SERVUX_HAND_CONFIRMATION.setBooleanValue(false));
                context.waitFor(client -> EntityDataManager.getInstance()
                        .getNetworkHandler().tracker().isLocked(), 200);
            }
            context.runOnClient(client -> {
                Configs.Print.SERVUX_HAND_CONFIRMATION.setBooleanValue(true);
                ServuxHandItemConfirmation.reset();
            });
            try {
                context.waitFor(client -> EntityDataManager.getInstance().hasServuxServer(), 200);
            } catch (AssertionError timeout) {
                String status = context.computeOnClient(client -> {
                    EntityDataManager manager = EntityDataManager.getInstance();
                    return "integrated=" + DataManager.getInstance().hasIntegratedServer()
                            + ", enabled=" + manager.isEnabled()
                            + ", locked=" + manager.getNetworkHandler().tracker().isLocked()
                            + ", protocol=" + TestServuxProtocol.snapshot();
                });
                throw new AssertionError("Servux metadata handshake failed: " + status, timeout);
            }

            context.runOnClient(client -> {
                if (fi.dy.masa.litematica.config.Configs.Generic.ENTITY_DATA_SYNC.getBooleanValue()) {
                    throw new AssertionError("Printer enabled Litematica's entity sync option");
                }
                NetworkChaos.enable(ChaosConfig.clear().withExactDropRules(
                        ExactDropRule.forPacketClass(
                                TrafficDirection.CLIENT_TO_SERVER,
                                dropSwap ? ServerboundContainerClickPacket.class
                                        : ServerboundSetCarriedItemPacket.class,
                                PACKET_DROPS)));
                configurePrinter();
            });

            context.waitFor(client ->
                    exactDroppedPackets()
                            == PACKET_DROPS, 200);
            context.waitTicks(80);
            context.runOnClient(client -> disablePrinter());

            WorldState state = server.computeOnServer(minecraftServer -> {
                var player = minecraftServer.getPlayerList().getPlayers().getFirst();
                return new WorldState(
                        countBlocks(minecraftServer.overworld(), Blocks.STONE),
                        countBlocks(minecraftServer.overworld(), Blocks.DIRT),
                        countItem(player.getInventory().getNonEquipmentItems(), Items.STONE),
                        countItem(player.getInventory().getNonEquipmentItems(), Items.DIRT));
            });
            TestServuxProtocol.Snapshot protocol = TestServuxProtocol.snapshot();

            System.out.println("[Litematica Printer GameTest] Servux hand confirmation: "
                    + (dropSwap ? "droppedSwaps=" : "droppedCarriedItemPackets=")
                    + exactDroppedPackets()
                    + ", protocol=" + protocol + ", server=" + state);

            if (exactDroppedPackets() != PACKET_DROPS) {
                throw new AssertionError("Expected exactly " + PACKET_DROPS
                        + " dropped switch packets, got "
                        + exactDroppedPackets());
            }
            if (protocol.metadataRequests() < 1
                    || protocol.entityRequests() < 2
                    || (!dropSwap && protocol.dirtHandResponses() < 1)
                    || protocol.stoneHandResponses() < 1) {
                throw new AssertionError("The test did not exercise both the mismatched and "
                        + "confirmed authoritative hand states: " + protocol);
            }
            if (state.dirtBlocks() != 0) {
                throw new AssertionError("Wrong blocks reached the server despite confirmation: "
                        + state);
            }
            if (state.stoneBlocks() != TARGETS.size()) {
                throw new AssertionError("Printer did not recover after the finite packet loss: "
                        + state);
            }
            if (state.stoneItems() != MATERIAL_COUNT - TARGETS.size()
                    || state.dirtItems() != MATERIAL_COUNT) {
                throw new AssertionError("Server inventory does not match four correct stone "
                        + "placements and zero dirt placements: " + state);
            }
            if (dropSwap) verifyAlreadyHeldTool(context, server);
        } finally {
            context.runOnClient(client -> {
                disablePrinter();
                Configs.Print.SERVUX_HAND_CONFIRMATION.setBooleanValue(false);
                ServuxHandItemConfirmation.reset();
            });
            NetworkChaos.reset();
            TestServuxProtocol.resetCounters();
        }
    }

    private static void verifyAlreadyHeldTool(
            ClientGameTestContext context, TestDedicatedServerContext server) {
        server.runOnServer(mc -> {
            var player = mc.getPlayerList().getPlayers().getFirst();
            var inventory = player.getInventory();
            inventory.setItem(inventory.getSelectedSlot(), new ItemStack(Items.IRON_PICKAXE));
            player.inventoryMenu.sendAllDataToRemote();
        });
        context.waitFor(client -> client.player.getMainHandItem().is(Items.IRON_PICKAXE), 100);
        int before = TestServuxProtocol.snapshot().entityRequests();
        var stone = Blocks.STONE.defaultBlockState();
        var initial = context.computeOnClient(client ->
                MaterialPreparation.prepareHarvestTool(client.player, stone));
        if (initial != MaterialPreparation.Result.WAITING_FOR_CONFIRMATION) {
            throw new AssertionError("Local tool bypassed Servux confirmation: " + initial);
        }
        context.waitFor(client -> MaterialPreparation.prepareHarvestTool(client.player, stone)
                == MaterialPreparation.Result.READY, 100);
        if (TestServuxProtocol.snapshot().entityRequests() <= before) {
            throw new AssertionError("No Servux query was made for the held tool");
        }
    }

    private static void prepareWorldAndInventory(
            ClientGameTestContext context,
            TestDedicatedServerContext server) {
        int pickSlot = context.computeOnClient(client ->
                InventoryUtilsAccessor.getEmptyPickBlockableHotbarSlot(
                        client.player.getInventory()));
        if (pickSlot < 0 || pickSlot > 8) {
            throw new AssertionError("No empty Litematica pick-block hotbar slot is available");
        }
        int wrongHandSlot = (pickSlot + 1) % 9;

        server.runOnServer(minecraftServer -> {
            var level = minecraftServer.overworld();
            var player = minecraftServer.getPlayerList().getPlayers().getFirst();
            for (int x = 0; x <= 7; x++) {
                for (int z = -5; z <= 2; z++) {
                    level.setBlockAndUpdate(new BlockPos(x, 63, z),
                            Blocks.COBBLESTONE.defaultBlockState());
                }
            }
            TARGETS.forEach(pos ->
                    level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState()));

            player.getInventory().clearContent();
            player.getInventory().setSelectedSlot(wrongHandSlot);
            player.getInventory().setItem(
                    wrongHandSlot, new ItemStack(Items.DIRT, MATERIAL_COUNT));
            player.getInventory().setItem(
                    9, new ItemStack(Items.STONE, MATERIAL_COUNT));
            player.inventoryMenu.sendAllDataToRemote();
        });
        context.runOnClient(client ->
                client.player.getInventory().setSelectedSlot(wrongHandSlot));
        context.waitFor(client -> client.player != null
                && client.level != null
                && client.player.getInventory().getSelectedSlot() == wrongHandSlot
                && client.player.getMainHandItem().is(Items.DIRT)
                && countItem(client.player.getInventory().getNonEquipmentItems(), Items.STONE)
                == MATERIAL_COUNT, 200);
    }

    private static void configurePrinter() {
        DataManager.getRenderLayerRange().setLayerMode(LayerMode.ALL);
        var selectionManager = DataManager.getSelectionManager();
        if (selectionManager.getSelectionMode() != SelectionMode.SIMPLE) {
            selectionManager.switchSelectionMode();
        }
        AreaSelection selection = DataManager.getSimpleArea();
        Box box = selection.getSubRegionBox(selection.getName());
        if (box == null) box = selection.getSelectedSubRegionBox();
        if (box == null) throw new AssertionError("Litematica simple selection has no box");
        box.setPos1(TARGETS.getFirst());
        box.setPos2(TARGETS.getLast());

        Configs.Core.LAG_CHECK.setBooleanValue(false);
        Configs.Core.WORK_RANGE.setDoubleValue(8.0D);
        Configs.Placement.PRINT_USE_PACKET.setBooleanValue(true);
        Configs.Placement.PLACE_INTERVAL.setIntegerValue(0);
        Configs.Placement.PLACE_BLOCKS_PER_TICK.setIntegerValue(TARGETS.size());
        Configs.Placement.PLACE_COOLDOWN.setIntegerValue(0);
        Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
        Configs.Print.REPLACEABLE_LIST.setStrings(List.of());
        Configs.Print.ENABLED.setBooleanValue(false);
        Configs.Fluid.ENABLED.setBooleanValue(false);
        Configs.Bedrock.ENABLED.setBooleanValue(false);
        Configs.Fill.FILL_SELECTION_TYPE.setOptionListValue(
                AreaSelectionType.ALL);
        Configs.Fill.FILL_BLOCK_MODE.setOptionListValue(FillBlockModeType.BLOCKLIST);
        Configs.Fill.FILL_BLOCK_LIST.setStrings(List.of("minecraft:stone"));
        Configs.Fill.FILL_BLOCK_FACING.setOptionListValue(FillModeFacingType.DOWN);
        Configs.Fill.ENABLED.setBooleanValue(true);
        ModuleManager.FILL.resetScanState();
        Configs.Core.WORK_SWITCH.setBooleanValue(true);
    }

    private static void disablePrinter() {
        Configs.Core.WORK_SWITCH.setBooleanValue(false);
        Configs.Print.ENABLED.setBooleanValue(false);
        Configs.Fill.ENABLED.setBooleanValue(false);
        ModuleManager.FILL.resetScanState();
    }

    private static int countBlocks(Level level, Block block) {
        return (int) TARGETS.stream()
                .filter(pos -> level.getBlockState(pos).is(block))
                .count();
    }

    private static int countItem(List<ItemStack> stacks, Item item) {
        return stacks.stream()
                .filter(stack -> stack.is(item))
                .mapToInt(ItemStack::getCount)
                .sum();
    }

    private static long exactDroppedPackets() {
        return NetworkChaos.stats().exactDropRules().stream()
                .mapToLong(rule -> rule.dropped())
                .sum();
    }

    private record WorldState(
            int stoneBlocks,
            int dirtBlocks,
            int stoneItems,
            int dirtItems) {
    }
}
