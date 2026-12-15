package me.aleksilassila.litematica.printer.gametest;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.RadiusShapeType;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import me.aleksilassila.litematica.printer.utils.PlayerUtils;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

@SuppressWarnings("UnstableApiUsage")
public final class PlacementReachGameTest implements FabricClientGameTest {
    // Issue #4 translated by (-673, 0, -223), retaining the fractional eye position.
    private static final BlockPos FAR = new BlockPos(5, 79, -4);
    private static final BlockPos EDGE = new BlockPos(5, 83, 1);
    private static final BlockPos NEAR = new BlockPos(2, 80, 0);

    @Override
    public void runTest(ClientGameTestContext context) {
        if (!System.getProperty("litematica-printer.gametest.bedrockMiner", "none").equals("none")) return;
        for (String mode : new String[] {"scanPerformance", "fullPrintPerformance",
                "quickshulkerStress", "networkFaults", "quickshulkerIntegrationOnly",
                "quickshulkerPacketLoss", "quickshulkerLegacyPacketLoss"}) {
            if (Boolean.getBoolean("litematica-printer.gametest." + mode)) return;
        }
        double range = context.computeOnClient(c -> Configs.Core.WORK_RANGE.getDoubleValue());
        var shape = context.computeOnClient(c -> Configs.Core.ITERATOR_SHAPE.getOptionListValue());
        boolean air = context.computeOnClient(c -> Configs.Print.PLACE_IN_AIR.getBooleanValue());
        boolean packet = context.computeOnClient(c -> Configs.Placement.PRINT_USE_PACKET.getBooleanValue());
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("fill -1 79 -4 6 84 2 air");
            server.runCommand("fill -1 79 -1 3 79 1 cobblestone");
            server.runCommand("setblock 6 83 1 cobblestone");
            server.runCommand("setblock 5 82 1 cobblestone");
            server.runCommand("gamemode survival @p");
            server.runCommand("tp @p 0.66 80 0.18");
            server.runCommand("item replace entity @p weapon.mainhand with stone 8");
            context.waitFor(c -> c.player != null && !c.player.getAbilities().instabuild
                    && c.player.getMainHandItem().is(Items.STONE)
                    && Math.abs(c.player.getY() - 80) < 0.01
                    && c.level.getBlockState(EDGE.east()).is(Blocks.COBBLESTONE)
                    && c.level.getBlockState(EDGE.below()).is(Blocks.COBBLESTONE), 200);
            context.runOnClient(PlacementReachGameTest::checkSides);
            for (int i = 0; i < 2; i++) {
                boolean packetMode = i == 1;
                BlockPos near = NEAR.east(i);
                context.runOnClient(c -> {
                    Configs.Placement.PRINT_USE_PACKET.setBooleanValue(packetMode);
                    Configs.Core.WORK_RANGE.setDoubleValue(4.5);
                    Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
                    int before = c.player.getMainHandItem().getCount();
                    // A queued click may have become unreachable while waiting for rotation.
                    new Action().queueAction(FAR, Direction.DOWN, false, c.player);
                    ActionManager.INSTANCE.sendQueue(c.player);
                    require(c.level.getBlockState(FAR).isAir()
                            && c.player.getMainHandItem().getCount() == before
                            && ActionManager.INSTANCE.target == null, "unreachable click predicted or retained");
                    Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
                    new Action().queueAction(near, Direction.DOWN, false, c.player);
                    ActionManager.INSTANCE.sendQueue(c.player);
                });
                int remaining = 7 - i;
                context.waitFor(c -> c.level.getBlockState(near).is(Blocks.STONE)
                        && c.player.getMainHandItem().getCount() == remaining, 100);
                context.waitTicks(5);
                server.runOnServer(s -> {
                    require(s.overworld().getBlockState(near).is(Blocks.STONE)
                            && s.overworld().getBlockState(FAR).isAir(), "wrong server placement");
                    require(s.getPlayerList().getPlayers().getFirst().getMainHandItem().getCount() == remaining,
                            "unexpected server material count");
                });
                context.runOnClient(c -> require(c.player.getMainHandItem().getCount() == remaining
                        && c.level.getBlockState(FAR).isAir(), "client disagrees with server"));
            }
            System.out.println("[PlacementReach] PASS survival, support selection, prediction and packet mode");
        } finally {
            context.runOnClient(c -> {
                Configs.Core.WORK_RANGE.setDoubleValue(range);
                Configs.Core.ITERATOR_SHAPE.setOptionListValue(shape);
                Configs.Print.PLACE_IN_AIR.setBooleanValue(air);
                Configs.Placement.PRINT_USE_PACKET.setBooleanValue(packet);
                ActionManager.INSTANCE.clearQueue();
            });
        }
    }

    private static void checkSides(Minecraft client) {
        Configs.Core.ITERATOR_SHAPE.setOptionListValue(RadiusShapeType.CUBE);
        Configs.Core.WORK_RANGE.setDoubleValue(4.5);
        Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
        require(PlayerUtils.canInteracted(FAR), "fixture not in cube");
        require(new Action().getValidSide(client.level, FAR) == null, "out-of-reach air placement");
        Configs.Core.WORK_RANGE.setDoubleValue(0);
        require(new ClickAction().getValidSide(client.level, FAR) == null, "automatic range click");
        Configs.Core.WORK_RANGE.setDoubleValue(8);
        require(new Action().getValidSide(client.level, FAR) != null, "explicit extended range");
        Configs.Core.WORK_RANGE.setDoubleValue(4.5);
        Configs.Core.ITERATOR_SHAPE.setOptionListValue(RadiusShapeType.SPHERE);
        require(PlayerUtils.canInteracted(EDGE), "fixture not in sphere");
        var action = new Action().setRequiresSupport();
        require(action.setSides(Direction.EAST).getValidSide(client.level, EDGE) == null,
                "reachable destination with unreachable support");
        require(action.setSides(Direction.EAST, Direction.DOWN).getValidSide(client.level, EDGE) == Direction.DOWN,
                "reachable alternative support ignored");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
