package me.aleksilassila.litematica.printer.gametest;

import me.aleksilassila.litematica.printer.interfaces.compat.QuickShulkerCompat;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.edtp.networkchaos.api.ChaosConfig;
import org.edtp.networkchaos.api.ExactDropRule;
import org.edtp.networkchaos.api.NetworkChaos;
import org.edtp.networkchaos.api.TrafficDirection;

import static me.aleksilassila.litematica.printer.gametest.PrinterIntegrationFixture.*;

@SuppressWarnings("UnstableApiUsage")
public final class LegacyRecoveryGameTest implements FabricClientGameTest {
    private static final int BOX = MAIN_INVENTORY_SHULKER_SLOT;

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!"direct-fallback".equals(System.getProperty("litematica-printer.gametest.quickshulker"))
                || GameTestMode.isAnyPerformance() || GameTestMode.isBedrockIntegration()
                || Boolean.getBoolean("litematica-printer.gametest.quickshulkerStress")
                || Boolean.getBoolean("litematica-printer.gametest.quickshulkerLegacyPacketLoss")) return;

        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            prepareWorld(world, true, BOX);
            world.getServer().runCommand("gamemode survival @p");
            world.getServer().runCommand("tp @p 2.5 65 -3.5");
            context.waitTicks(5);
            world.getConnection().waitForChunksDownload();
            for (Loss loss : Loss.values()) {
                if (loss != Loss.OPEN) prepareWorld(world, true, BOX);
                context.waitFor(client -> client.player != null && !client.player.getAbilities().instabuild
                        && client.level.getBlockState(PLACE_TARGET).isAir()
                        && client.level.getBlockState(PLACE_TARGET.below()).is(Blocks.COBBLESTONE)
                        && countLooseStone(client.player.getInventory()) == 0
                        && countStoredStone(client.player.getInventory().getItem(BOX)) == MATERIAL_COUNT, 200);
                context.waitTicks(3);
                runScenario(context, world, loss);
            }
            verifyReturn(context, world);
            verifyManualOpen(context, world);
        } finally {
            context.runOnClient(client -> {
                NetworkChaos.reset();
                disablePrinter();
            });
        }
    }

    private static void runScenario(ClientGameTestContext context, TestSingleplayerContext world, Loss loss) {
        context.runOnClient(client -> {
            configureQuickShulker();
            NetworkChaos.reset();
            NetworkChaos.enable(ChaosConfig.clear().withExactDropRules(loss.rule));
            if (!QuickShulkerCompat.requestShulkerItem(client.player, new Item[]{Items.STONE})) {
                throw new AssertionError(loss + ": failed to start");
            }
        });
        int ticks = 0;
        while (ticks < 150 && context.computeOnClient(client -> QuickShulkerCompat.isBusy())) {
            context.waitTicks(1);
            ticks++;
        }
        var stats = context.computeOnClient(client -> {
            NetworkChaos.disable();
            return NetworkChaos.stats();
        });
        var drops = stats.exactDropRules().stream().mapToLong(rule -> rule.dropped()).sum();
        if (drops != loss.count || ticks == 150) {
            throw new AssertionError(loss + ": ticks=" + ticks + " dropped=" + drops
                    + ", state=" + readPlacementResult(world, BOX));
        }
        context.waitTicks(3);
        PlacementResult result = readPlacementResult(world, BOX);
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            if (player.containerMenu != player.inventoryMenu || !player.containerMenu.getCarried().isEmpty()) {
                throw new AssertionError(loss + ": server kept menu=" + player.containerMenu.containerId
                        + ", cursor=" + player.containerMenu.getCarried());
            }
        });
        if (loss == Loss.EXHAUSTED) {
            if (result.directStone() != 0 || result.boxedStone() != MATERIAL_COUNT
                    || context.computeOnClient(client ->
                        QuickShulkerCompat.requestShulkerItem(client.player, new Item[]{Items.STONE}))) {
                throw new AssertionError("Exhausted attempt did not yield: " + result);
            }
        } else if (result.directStone() != MATERIAL_COUNT || result.boxedStone() != 0) {
            throw new AssertionError(loss + ": transfer not recovered: " + result);
        }
        context.runOnClient(client -> configureFillPrinter());
        context.waitFor(client -> client.level.getBlockState(PLACE_TARGET).is(Blocks.STONE), 160);
        context.runOnClient(client -> disablePrinter());
        context.waitTicks(4);
        PlacementResult placed = readPlacementResult(world, BOX);
        if (!placed.placed() || placed.directStone() != MATERIAL_COUNT - 1
                || placed.boxedStone() != 0 || !placed.boxInOriginalSlot()) {
            throw new AssertionError(loss + ": server inventory or placement mismatch: " + placed);
        }
        System.out.println("[LegacyRecovery] PASS " + loss + " ticks=" + ticks + " dropped=" + drops);
    }

    private static void verifyReturn(ClientGameTestContext context, TestSingleplayerContext world) {
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            var inventory = player.getInventory();
            for (int i = 0; i < inventory.getNonEquipmentItems().size(); i++) {
                if (inventory.getItem(i).isEmpty()) inventory.setItem(i, new ItemStack(Items.DIRT, 64));
            }
            player.inventoryMenu.sendAllDataToRemote();
        });
        context.waitFor(client -> isInventoryFull(client.player.getInventory()), 100);
        context.runOnClient(client -> {
            NetworkChaos.reset();
            NetworkChaos.enable(ChaosConfig.clear().withExactDropRules(Loss.BOTH_CLICKS.rule));
            if (!QuickShulkerCompat.requestShulkerItem(client.player, new Item[]{Items.COBBLESTONE})) {
                throw new AssertionError("Full inventory did not start a return");
            }
        });
        context.waitFor(client -> !QuickShulkerCompat.isBusy(), 150);
        context.waitTicks(3);
        var stats = context.computeOnClient(client -> NetworkChaos.stats());
        context.runOnClient(client -> NetworkChaos.reset());
        PlacementResult result = readPlacementResult(world, BOX);
        if (stats.exactDropRules().stream().mapToLong(rule -> rule.dropped()).sum() != 2
                || result.directStone() != 0 || result.boxedStone() != MATERIAL_COUNT - 1
                || !result.boxInOriginalSlot()) {
            throw new AssertionError("Lost return clicks: " + result + ", " + stats);
        }
        System.out.println("[LegacyRecovery] PASS return to original box after lost clicks");
    }

    private static void verifyManualOpen(ClientGameTestContext context, TestSingleplayerContext world) {
        prepareWorld(world, true, BOX);
        context.waitFor(client -> countLooseStone(client.player.getInventory()) == 0
                && countStoredStone(client.player.getInventory().getItem(BOX)) == MATERIAL_COUNT, 100);
        context.runOnClient(client -> {
            NetworkChaos.reset();
            NetworkChaos.enable(ChaosConfig.clear().withExactDropRules(Loss.OPEN.rule));
            if (!QuickShulkerCompat.requestShulkerItem(client.player, new Item[]{Items.STONE})) {
                throw new AssertionError("Manual takeover fixture did not start");
            }
            client.gui.setScreen(new InventoryScreen(client.player));
            if (!(client.gui.screen() instanceof InventoryScreen) || QuickShulkerCompat.isBusy()) {
                throw new AssertionError("Printer swallowed the player's inventory screen");
            }
        });
        context.waitTicks(2);
        context.runOnClient(client -> NetworkChaos.reset());
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            var other = new SimpleContainer(27);
            other.setItem(0, new ItemStack(Items.STONE, 7));
            player.openMenu(new SimpleMenuProvider(
                    (id, inventory, owner) -> new ShulkerBoxMenu(id, inventory, other),
                    Component.literal("Manual box")));
        });
        context.waitFor(client -> client.player.containerMenu instanceof ShulkerBoxMenu, 100);
        context.waitTicks(25);
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            if (!(player.containerMenu instanceof ShulkerBoxMenu)
                    || player.containerMenu.getSlot(0).getItem().getCount() != 7
                    || countLooseStone(player.getInventory()) != 0) {
                throw new AssertionError("Printer touched a player-opened box");
            }
        });
        context.runOnClient(client -> client.player.closeContainer());
        System.out.println("[LegacyRecovery] PASS manual inventory and separate box left untouched");
    }

    private enum Loss {
        OPEN(TrafficDirection.CLIENT_TO_SERVER, ServerboundCustomPayloadPacket.class, 1),
        SCREEN(TrafficDirection.SERVER_TO_CLIENT, ClientboundOpenScreenPacket.class, 1),
        CONTENT(TrafficDirection.SERVER_TO_CLIENT, ClientboundContainerSetContentPacket.class, 1),
        CLICK(TrafficDirection.CLIENT_TO_SERVER, ServerboundContainerClickPacket.class, 1),
        BOTH_CLICKS(TrafficDirection.CLIENT_TO_SERVER, ServerboundContainerClickPacket.class, 2),
        CLOSE(TrafficDirection.CLIENT_TO_SERVER, ServerboundContainerClosePacket.class, 1),
        EXHAUSTED(TrafficDirection.CLIENT_TO_SERVER, ServerboundCustomPayloadPacket.class, 4);

        final ExactDropRule rule;
        final int count;

        Loss(TrafficDirection direction, Class<?> type, int count) {
            this.rule = ExactDropRule.forPacketClass(direction, type, count);
            this.count = count;
        }
    }
}
