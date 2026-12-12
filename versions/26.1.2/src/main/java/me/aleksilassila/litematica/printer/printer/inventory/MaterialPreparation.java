package me.aleksilassila.litematica.printer.printer.inventory;

import java.util.List;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.network.HandConfirmationGate;
import me.aleksilassila.litematica.printer.core.status.PrinterWaitReason;
import me.aleksilassila.litematica.printer.interfaces.compat.QuickShulkerCompat;
import me.aleksilassila.litematica.printer.printer.MissingMaterialTracker;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.PlayerUtils;
import me.aleksilassila.litematica.printer.utils.ServuxHandItemConfirmation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/** Material acquisition and hand confirmation policy, separate from inventory packet operations. */
public final class MaterialPreparation {
    private static final Minecraft client = Minecraft.getInstance();

    private MaterialPreparation() {}

    /**
     * Result of preparing the main hand for a print action.
     * Waiting results retain the block job for a later tick and carry the reason
     * so the HUD can distinguish item preparation from a Servux response.
     */
    public enum Result {
        READY,
        WAITING,
        WAITING_FOR_CONFIRMATION,
        UNAVAILABLE;

        public boolean isWaiting() {
            return this == WAITING || this == WAITING_FOR_CONFIRMATION;
        }

        public PrinterWaitReason waitingReason() {
            return switch (this) {
                case WAITING -> PrinterWaitReason.ITEM_SWITCH;
                case WAITING_FOR_CONFIRMATION -> PrinterWaitReason.SERVUX_HAND_CONFIRMATION;
                default -> throw new IllegalStateException("Result is not waiting: " + this);
            };
        }
    }

    public static Result prepare(LocalPlayer player, Item[] items) {
        // 包含潜影盒延迟关闭窗口在内，只要当前仍是非玩家背包容器，就必须保留作业等待。
        if (player.containerMenu != player.inventoryMenu) {
            return Result.WAITING;
        }
        if (items == null || items.length == 0) {
            return Result.READY;
        }

        // 已经手持任一允许物品时无需制造额外的等待 tick。
        ItemStack currentMainHand = player.getMainHandItem();
        for (Item item : items) {
            if (currentMainHand.is(item)) {
                return confirmHand(player, items);
            }
        }

        if (PlayerUtils.getAbilities(player).instabuild) {
            ServuxHandItemConfirmation.beginSwitch(player);
            boolean switched = InventoryUtils.setPickedItemToHand(new ItemStack(items[0]), client);
            return switched || player.getMainHandItem().is(items[0])
                    ? Result.WAITING
                    : Result.UNAVAILABLE;
        }
        for (Item item : items) {
            int slot = findItemInInventory(player.getInventory(), item);
            if (slot != -1) return switchToSlot(player, slot);
        }
        return requestFromShulker(player, items);
    }

    public static boolean canHarvest(LocalPlayer player, BlockState state) {
        return PlayerUtils.getAbilities(player).instabuild || player.hasCorrectToolForDrops(state);
    }

    public static Result prepareHarvestTool(LocalPlayer player, BlockState state) {
        if (player.containerMenu != player.inventoryMenu) return Result.WAITING;
        if (PlayerUtils.getAbilities(player).instabuild || !state.requiresCorrectToolForDrops()) {
            return Result.READY;
        }
        if (player.hasCorrectToolForDrops(state)) {
            return confirmHand(player, new Item[]{player.getMainHandItem().getItem()});
        }

        // 工具组件可以逐栈不同。先检查采收资格，只在合格的物品栈之间比较速度。
        Inventory inventory = player.getInventory();
        int bestSlot = -1;
        float bestSpeed = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !stack.isCorrectToolForDrops(state)) continue;
            float speed = stack.getDestroySpeed(state);
            if (bestSlot < 0 || speed > bestSpeed) {
                bestSlot = slot;
                bestSpeed = speed;
            }
        }
        if (bestSlot >= 0) return switchToSlot(player, bestSlot);

        // 潜影盒接口按物品类型取物，取出后仍须用实际物品栈重新校验。
        Item[] candidates = DefaultTools.STACKS.stream()
                .filter(stack -> stack.isCorrectToolForDrops(state))
                .map(ItemStack::getItem).toArray(Item[]::new);
        if (candidates.length == 0) return Result.UNAVAILABLE;
        Result result = requestFromShulker(player, candidates);
        if (result == Result.UNAVAILABLE) {
            MissingMaterialTracker.getInstance().recordMissing(
                    candidates[0], candidates[0].getDefaultInstance().getHoverName());
        }
        return result;
    }

    private static final class DefaultTools {
        static final List<ItemStack> STACKS = BuiltInRegistries.ITEM.stream()
                .map(Item::getDefaultInstance)
                .filter(stack -> stack.has(DataComponents.TOOL))
                .toList();
    }

    private static Result confirmHand(LocalPlayer player, Item[] items) {
        HandConfirmationGate.Status confirmation = ServuxHandItemConfirmation.verify(player, items);
        if (confirmation == HandConfirmationGate.Status.MISMATCH) {
            ServuxHandItemConfirmation.retrySwitch(player);
        }
        return confirmation == HandConfirmationGate.Status.CONFIRMED
                ? Result.READY : Result.WAITING_FOR_CONFIRMATION;
    }

    private static Result switchToSlot(LocalPlayer player, int slot) {
        ItemStack stack = player.getInventory().getItem(slot);
        ServuxHandItemConfirmation.beginSwitch(player);
        InventoryUtils.setOrderlyStoreItem(stack.copy());
        return InventoryUtils.setPickedItemToHand(slot, stack, client)
                ? Result.WAITING : Result.UNAVAILABLE;
    }

    private static Result requestFromShulker(LocalPlayer player, Item[] items) {
        boolean requestStarted = QuickShulkerCompat.requestShulkerItem(player, items);
        if (requestStarted
                || QuickShulkerCompat.isBusy()
                || (Configs.Print.USE_QUICK_SHULKER.getBooleanValue()
                    && QuickShulkerCompat.getCooldown() > 0)) {
            return Result.WAITING;
        }
        return Result.UNAVAILABLE;
    }

    private static int findItemInInventory(Inventory inventory, Item item) {
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).getItem().equals(item)) {
                return i;
            }
        }
        return -1;
    }
}
