package me.aleksilassila.litematica.printer.interfaces.compat;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.ShulkerSource;
import me.aleksilassila.litematica.printer.utils.ModUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;

/**
 * Quarantines the old screen-based Quick Shulker and plugin integration.
 * Nothing outside {@link QuickShulkerCompat} should depend on this state machine.
 */
final class QuickShulkerLegacySession {
    private static final Minecraft MC = Minecraft.getInstance();

    private static final LinkedList<ReturnRequest> itemsToReturn = new LinkedList<>();
    private static final List<TrackedShulker> trackedShulkers = new ArrayList<>();

    private static LegacyShulkerTransfer active;
    private static int cooldown;
    private static Item requestedItem;
    private static Item failedItem;
    private static ReturnRequest activeReturnRequest;
    private static TrackedShulker activeShulker;

    private QuickShulkerLegacySession() {
    }

    static boolean request(LocalPlayer player, Item[] items, ShulkerSource source) {
        if (player == null || items == null || items.length == 0 || source == ShulkerSource.TAKE_IT_OUT
                || (source == ShulkerSource.MOD && !ModUtils.isQuickShulkerLoaded())
                || isBusy() || cooldown > 0) {
            return false;
        }

        // Yield once to the normal UNAVAILABLE path instead of restarting the same blocked job.
        Item failed = failedItem;
        failedItem = null;
        if (failed != null && failed == items[0]) return false;

        Inventory inventory = player.getInventory();
        discardReturnsWithoutMaterial(inventory);

        if (QuickShulkerInventory.isInventoryFull(inventory) && !itemsToReturn.isEmpty()) {
            ReturnRequest request = itemsToReturn.getFirst();
            boolean original = Configs.Print.RETURN_TO_SHULKER_WHEN_FULL.getBooleanValue();
            int boxSlot = original ? findReturnShulker(inventory, request)
                    : QuickShulkerInventory.findAnyShulker(inventory);
            return boxSlot >= 0 && start(player, source, boxSlot, items[0], request.item(),
                    original ? request.shulker() : null, request);
        }

        for (Item item : items) {
            int boxSlot = QuickShulkerInventory.findShulkerWithItem(inventory, item);
            if (boxSlot < 0) continue;
            ItemStack box = inventory.getItem(boxSlot);
            TrackedShulker tracked = findTrackedShulker(box);
            if (tracked == null) {
                tracked = new TrackedShulker(box.getItem(), QuickShulkerInventory.contents(box));
            }
            if (!start(player, source, boxSlot, items[0], item, tracked, null)) return false;
            tracked.setLastKnownSlot(boxSlot);
            if (!trackedShulkers.contains(tracked)) trackedShulkers.add(tracked);
            return true;
        }
        return false;
    }

    private static boolean start(LocalPlayer player, ShulkerSource source, int slot, Item key,
                                 Item material, TrackedShulker tracked, ReturnRequest toReturn) {
        var transfer = new LegacyShulkerTransfer(source, material, toReturn != null, slot,
                player.getInventory().getItem(slot));
        if (!transfer.open(player)) return false;
        active = transfer;
        requestedItem = key;
        activeReturnRequest = toReturn;
        activeShulker = tracked;
        cooldown = Configs.Print.SHULKER_COOLDOWN.getIntegerValue();
        return true;
    }

    static void tick() {
        if (cooldown > 0) cooldown--;
        if (active != null) finish(active.tick(MC.player));
    }

    static boolean isBusy() {
        return active != null;
    }

    static int cooldown() {
        return cooldown;
    }

    static boolean captureScreen(AbstractContainerScreen<?> screen) {
        if (active == null) return false;
        if (active.capture(screen)) return true;
        finish(LegacyShulkerTransfer.Result.FAILED);
        return false;
    }

    static void handleContainerContent(int menuId) {
        if (active != null && MC.player != null) finish(active.content(MC.player, menuId));
    }

    static void reset() {
        clearActive();
        cooldown = 0;
        failedItem = null;
        itemsToReturn.clear();
        trackedShulkers.clear();
    }

    private static void finish(LegacyShulkerTransfer.Result result) {
        if (active == null || result == LegacyShulkerTransfer.Result.WAITING) return;
        if (result == LegacyShulkerTransfer.Result.SUCCESS) {
            if (activeShulker != null) activeShulker.updateContents(active.contents());
            if (activeReturnRequest != null) {
                itemsToReturn.removeFirstOccurrence(activeReturnRequest);
                cooldown = 0;
            } else {
                itemsToReturn.addLast(new ReturnRequest(active.material(), activeShulker));
            }
        } else {
            failedItem = requestedItem;
            cooldown = 0;
            if (activeReturnRequest != null && itemsToReturn.removeFirstOccurrence(activeReturnRequest)) {
                itemsToReturn.addLast(activeReturnRequest);
            }
        }
        clearActive();
        if (itemsToReturn.isEmpty()) trackedShulkers.clear();
    }

    private static void clearActive() {
        active = null;
        requestedItem = null;
        activeReturnRequest = null;
        activeShulker = null;
    }

    private static void discardReturnsWithoutMaterial(Inventory inventory) {
        itemsToReturn.removeIf(request ->
                QuickShulkerInventory.findItem(inventory, request.item()) < 0);
        if (itemsToReturn.isEmpty()) trackedShulkers.clear();
    }

    private static int findReturnShulker(Inventory inventory, ReturnRequest request) {
        TrackedShulker tracked = request.shulker();
        int exact = findTrackedShulker(inventory, tracked);
        if (exact >= 0) return exact;

        int lastSlot = tracked.lastKnownSlot();
        if (lastSlot >= 0 && lastSlot < QuickShulkerInventory.storageSize(inventory)
                && inventory.getItem(lastSlot).is(tracked.boxItem())) {
            return lastSlot;
        }

        for (int slot = 0; slot < QuickShulkerInventory.storageSize(inventory); slot++) {
            ItemStack box = inventory.getItem(slot);
            if (!QuickShulkerInventory.isSingleShulker(box)) continue;
            List<ItemStack> contents = QuickShulkerInventory.contents(box);
            if (contents.size() < 27
                    && contents.stream().anyMatch(stored -> stored.is(request.item()))) {
                return slot;
            }
        }
        return -1;
    }

    private static int findTrackedShulker(Inventory inventory, TrackedShulker tracked) {
        for (int slot = 0; slot < QuickShulkerInventory.storageSize(inventory); slot++) {
            ItemStack box = inventory.getItem(slot);
            if (box.is(tracked.boxItem())
                    && QuickShulkerInventory.sameContents(
                    QuickShulkerInventory.contents(box), tracked.contents())) {
                return slot;
            }
        }
        return -1;
    }

    private static TrackedShulker findTrackedShulker(ItemStack box) {
        List<ItemStack> contents = QuickShulkerInventory.contents(box);
        for (TrackedShulker tracked : trackedShulkers) {
            if (box.is(tracked.boxItem())
                    && QuickShulkerInventory.sameContents(contents, tracked.contents())) {
                return tracked;
            }
        }
        return null;
    }

    private record ReturnRequest(Item item, TrackedShulker shulker) {
    }

    private static final class TrackedShulker {
        private final Item boxItem;
        private List<ItemStack> contents;
        private int lastKnownSlot = -1;

        private TrackedShulker(Item boxItem, List<ItemStack> contents) {
            this.boxItem = boxItem;
            this.contents = contents;
        }

        private Item boxItem() {
            return boxItem;
        }

        private List<ItemStack> contents() {
            return contents;
        }

        private int lastKnownSlot() {
            return lastKnownSlot;
        }

        private void setLastKnownSlot(int slot) {
            lastKnownSlot = slot;
        }

        private void updateContents(List<ItemStack> newContents) {
            contents = newContents;
        }
    }
}
