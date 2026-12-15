package me.aleksilassila.litematica.printer.interfaces.compat;

import me.aleksilassila.litematica.printer.enums.ShulkerSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;

import java.util.List;

/** One legacy inventory operation. Owns only the menu captured for its current open request. */
final class LegacyShulkerTransfer {
    private static final Minecraft MC = Minecraft.getInstance();
    private static final int TIMEOUT = 20;
    private static final int MAX_RETRIES = 3;

    enum Result { WAITING, SUCCESS, FAILED }

    private enum Phase { OPENING, CONTENT, CLOSING, VERIFYING, REOPEN }

    private final ShulkerSource source;
    private final Item material;
    private final boolean returning;
    private final ItemStack host;
    private int slot;
    private int retries;
    private int ticks;
    private Phase phase;
    private AbstractContainerScreen<?> screen;
    private ItemContainerContents expected;

    LegacyShulkerTransfer(ShulkerSource source, Item material, boolean returning, int slot, ItemStack host) {
        this.source = source;
        this.material = material;
        this.returning = returning;
        this.slot = slot;
        this.host = host.copy();
    }

    Item material() {
        return material;
    }

    List<ItemStack> contents() {
        return expected.nonEmptyItemCopyStream().toList();
    }

    boolean open(LocalPlayer player) {
        if (player.containerMenu != player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty()
                || MC.gui.screen() instanceof AbstractContainerScreen<?>) return false;
        if (source == ShulkerSource.PLUGIN) {
            if (MC.gameMode == null) return false;
            MC.gameMode.handleContainerInput(player.inventoryMenu.containerId,
                    QuickShulkerInventory.inventoryMenuSlot(slot), 1, ContainerInput.PICKUP, player);
        } else if (!QuickShulkerLegacyBridge.open(player.getInventory().getItem(slot), slot)) {
            return false;
        }
        enter(Phase.OPENING);
        return true;
    }

    boolean capture(AbstractContainerScreen<?> candidate) {
        if (phase != Phase.OPENING || MC.player == null || candidate.getMenu() == MC.player.inventoryMenu
                || (source == ShulkerSource.MOD && !(candidate.getMenu() instanceof ShulkerBoxMenu))) {
            return false;
        }
        screen = candidate;
        enter(Phase.CONTENT);
        return true;
    }

    Result content(LocalPlayer player, int menuId) {
        var menu = player.containerMenu;
        if (phase != Phase.CONTENT || menu != screen.getMenu() || menu.containerId != menuId) {
            return Result.WAITING;
        }
        Inventory inventory = player.getInventory();
        int size = menu.slots.size() - QuickShulkerInventory.storageSize(inventory);
        if (size <= 0 || !menu.getCarried().isEmpty() || MC.gameMode == null) return releaseScreen();

        if (source == ShulkerSource.MOD) {
            ItemContainerContents actual = snapshot(menu, size);
            ItemStack current = inventory.getItem(slot);
            // The server may already have applied the clicks before a reply or close was lost.
            if (actual.equals(expected) && current.is(host.getItem())) {
                close(player);
                return Result.SUCCESS;
            }
            if (!ItemStack.matches(current, host)
                    || !actual.equals(host.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY))) {
                return releaseScreen();
            }
        }

        int boxSlot = -1;
        for (int i = 0; i < size; i++) {
            ItemStack stack = menu.getSlot(i).getItem();
            if (returning ? stack.isEmpty() : stack.is(material)) {
                boxSlot = i;
                break;
            }
        }
        int inventorySlot = returning ? QuickShulkerInventory.findItem(inventory, material)
                : QuickShulkerInventory.findEmptySlot(inventory);
        int playerSlot = inventorySlot < 0 ? -1 : menu.findSlot(inventory, inventorySlot).orElse(-1);
        if (boxSlot < 0 || playerSlot < 0) {
            close(player);
            return Result.FAILED;
        }

        // Always plan both clicks from fresh server contents. Never replay a captured click packet.
        MC.gameMode.handleContainerInput(menuId, returning ? playerSlot : boxSlot, 0, ContainerInput.PICKUP, player);
        MC.gameMode.handleContainerInput(menuId, returning ? boxSlot : playerSlot, 0, ContainerInput.PICKUP, player);
        expected = snapshot(menu, size);
        enter(Phase.CLOSING);
        return Result.WAITING;
    }

    Result tick(LocalPlayer player) {
        if (player == null) return Result.FAILED;
        if (screen != null && player.containerMenu != screen.getMenu()) return Result.FAILED;
        if (screen == null && player.containerMenu != player.inventoryMenu) return Result.FAILED;
        ticks++;
        return switch (phase) {
            case OPENING, CONTENT -> ticks >= TIMEOUT ? retry(player) : Result.WAITING;
            case CLOSING -> {
                if (ticks < 2 || (!player.containerMenu.getCarried().isEmpty() && ticks < 10)) {
                    yield Result.WAITING;
                }
                close(player);
                enter(Phase.VERIFYING);
                yield source == ShulkerSource.PLUGIN ? Result.SUCCESS : Result.WAITING;
            }
            case VERIFYING -> {
                // Client menu prediction changes slots, not the shulker's inventory component.
                ItemStack current = player.getInventory().getItem(slot);
                if (current.is(host.getItem()) && expected.equals(current.getOrDefault(
                        DataComponents.CONTAINER, ItemContainerContents.EMPTY))) yield Result.SUCCESS;
                yield ticks >= TIMEOUT ? retry(player) : Result.WAITING;
            }
            case REOPEN -> {
                if (!resolveHost(player.getInventory()) || !open(player)) yield Result.FAILED;
                yield Result.WAITING;
            }
        };
    }

    private Result retry(LocalPlayer player) {
        if (screen != null) {
            close(player);
        } else if (source == ShulkerSource.MOD && player.inventoryMenu.getCarried().isEmpty()
                && !(MC.gui.screen() instanceof AbstractContainerScreen<?>)) {
            // An open-screen packet or our earlier close may have been lost. Vanilla closes
            // the active menu; only then are inventory menu slot numbers meaningful again.
            player.connection.send(new ServerboundContainerClosePacket(player.inventoryMenu.containerId));
        } else {
            return Result.FAILED;
        }
        // A plugin uses a real right-click instead of the mod's open packet. Do not replay it.
        if (source != ShulkerSource.MOD || retries >= MAX_RETRIES) return Result.FAILED;
        retries++;
        enter(Phase.REOPEN);
        return Result.WAITING;
    }

    private boolean resolveHost(Inventory inventory) {
        if (ItemStack.matches(inventory.getItem(slot), host)) return true;
        for (int i = 0; i < QuickShulkerInventory.storageSize(inventory); i++) {
            if (ItemStack.matches(inventory.getItem(i), host)) {
                slot = i;
                return true;
            }
        }
        return false;
    }

    private void close(LocalPlayer player) {
        int menuId = player.containerMenu.containerId;
        screen = null;
        player.closeContainer();
        // Vanilla does not acknowledge a close. The host can already be synced while the
        // server still has the box open. Repeat only this close, before any other menu opens.
        if (source == ShulkerSource.MOD && player.containerMenu == player.inventoryMenu
                && player.inventoryMenu.getCarried().isEmpty()) {
            player.connection.send(new ServerboundContainerClosePacket(menuId));
        }
    }

    private Result releaseScreen() {
        // A different box or a manual interaction: leave its contents and cursor untouched.
        MC.gui.setScreen(screen);
        return Result.FAILED;
    }

    private void enter(Phase next) {
        phase = next;
        ticks = 0;
    }

    private static ItemContainerContents snapshot(AbstractContainerMenu menu, int size) {
        return ItemContainerContents.fromItems(menu.slots.subList(0, size).stream()
                .map(slot -> slot.getItem()).toList());
    }
}
