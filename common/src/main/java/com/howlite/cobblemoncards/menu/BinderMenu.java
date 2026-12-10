package com.howlite.cobblemoncards.menu;

import com.howlite.cobblemoncards.component.CardData;
import com.howlite.cobblemoncards.component.ModDataComponents;
import com.howlite.cobblemoncards.item.custom.CardItem;
import com.howlite.cobblemoncards.item.custom.BinderItem;
import com.howlite.cobblemoncards.item.custom.BinderTier;
import com.howlite.cobblemoncards.util.PlatformHelper;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import com.howlite.cobblemoncards.util.BinderLocator;

public class BinderMenu extends AbstractContainerMenu {
    public static final int SLOTS_PER_PAGE = 12; // 4x3
    private final ItemStack binderStack;
    private final BinderLocator locator;
    private final Player player;
    private final boolean isServerSide;
    private final DataComponentType<List<ItemStack>> contentsComponent;
    private final DataComponentType<CardData> cardDataComponent;
    private final Predicate<ItemStack> binderValidator;
    private final Predicate<ItemStack> cardValidator;
    private final int lockedInventorySlot;
    private final boolean lockedOffhand;
    private final SimpleContainer binderContainer;
    private int currentPage = 0;
    private final BinderTier tier;
    private boolean suppressSave = false;

    public BinderMenu(int containerId, Inventory playerInventory) {
        this(containerId, playerInventory, null, ItemStack.EMPTY);
    }

    public BinderMenu(int containerId, Inventory playerInventory, BinderLocator locator) {
        this(containerId, playerInventory, locator, locator != null ? locator.findItem(playerInventory.player) : ItemStack.EMPTY);
    }

    public static BinderLocator findActiveBinderLocator(Player player) {
        // 1. Check accessories
        var equipped = PlatformHelper.INSTANCE.getEquippedAccessories(player);
        for (var acc : equipped) {
            if (acc.stack().getItem() instanceof BinderItem) {
                return BinderLocator.accessory(acc.slotName(), acc.index());
            }
        }
        // 2. Check main hand
        ItemStack mainHand = player.getItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND);
        if (mainHand.getItem() instanceof BinderItem) {
            return BinderLocator.hand(net.minecraft.world.InteractionHand.MAIN_HAND);
        }
        // 3. Check off hand
        ItemStack offHand = player.getItemInHand(net.minecraft.world.InteractionHand.OFF_HAND);
        if (offHand.getItem() instanceof BinderItem) {
            return BinderLocator.hand(net.minecraft.world.InteractionHand.OFF_HAND);
        }
        // 4. Check entire inventory
        for (int i = 0; i < player.getInventory().items.size(); i++) {
            ItemStack stack = player.getInventory().items.get(i);
            if (stack.getItem() instanceof BinderItem) {
                return BinderLocator.inventory(i);
            }
        }
        return null;
    }

    public static ItemStack findActiveBinder(Player player) {
        // 1. Check accessories
        for (var acc : PlatformHelper.INSTANCE.getEquippedAccessories(player)) {
            if (acc.stack().getItem() instanceof BinderItem) {
                return acc.stack();
            }
        }
        // 2. Check main hand
        ItemStack mainHand = player.getItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND);
        if (mainHand.getItem() instanceof BinderItem) {
            return mainHand;
        }
        // 3. Check off hand
        ItemStack offHand = player.getItemInHand(net.minecraft.world.InteractionHand.OFF_HAND);
        if (offHand.getItem() instanceof BinderItem) {
            return offHand;
        }
        // 4. Check entire inventory
        for (ItemStack stack : player.getInventory().items) {
            if (stack.getItem() instanceof BinderItem) {
                return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    public BinderMenu(int containerId, Inventory playerInventory, ItemStack binderStack) {
        this(containerId, playerInventory, null, binderStack);
    }

    private BinderMenu(int containerId, Inventory playerInventory, BinderLocator locator, ItemStack binderStack) {
        this(
                ModMenuTypes.BINDER_MENU,
                containerId,
                playerInventory,
                locator,
                binderStack,
                playerInventory.player != null
                        && playerInventory.player.level() != null
                        && !playerInventory.player.level().isClientSide(),
                ModDataComponents.BINDER_CONTENTS,
                ModDataComponents.CARD_DATA,
                stack -> !stack.isEmpty() && stack.getItem() instanceof BinderItem,
                stack -> stack.getItem() instanceof CardItem
        );
    }

    BinderMenu(
            MenuType<?> menuType,
            int containerId,
            Inventory playerInventory,
            BinderLocator locator,
            ItemStack binderStack,
            boolean isServerSide,
            DataComponentType<List<ItemStack>> contentsComponent,
            DataComponentType<CardData> cardDataComponent,
            Predicate<ItemStack> binderValidator,
            Predicate<ItemStack> cardValidator
    ) {
        super(menuType, containerId);
        this.player = playerInventory.player;
        this.isServerSide = isServerSide;
        this.contentsComponent = contentsComponent;
        this.cardDataComponent = cardDataComponent;
        this.binderValidator = binderValidator;
        this.cardValidator = cardValidator;
        this.locator = locator;
        this.binderStack = binderStack;
        this.tier = (binderStack.getItem() instanceof BinderItem binder) ? binder.getTier() : BinderTier.LEATHER;
        this.lockedInventorySlot = resolveLockedInventorySlot(playerInventory, locator, binderStack);
        this.lockedOffhand = resolveLockedOffhand(playerInventory, locator, binderStack);

        int totalSlots = tier.getMaxSlots(SLOTS_PER_PAGE);
        this.binderContainer = new SimpleContainer(totalSlots);

        this.suppressSave = true;
        try {
            loadStackIntoContainer(binderStack, this.binderContainer, this.contentsComponent);
        } finally {
            this.suppressSave = false;
        }

        // Persist every slot mutation immediately onto the binder stack on the server so a
        // server restart, disconnect, or crash while the GUI is open never loses cards.
        if (this.isServerSide) {
            this.binderContainer.addListener(container -> this.saveToBinderStack());
        }

        // Only register the 12 visible slots for the active page (48 slots total with player inventory)
        // instead of up to 12,000 slots — eliminates server tick lag in broadcastChanges() and client render lag.
        for (int row = 0; row < 3; ++row) {
            for (int col = 0; col < 4; ++col) {
                int localIndex = col + row * 4;
                int xPos = 46 + col * 50;
                int yPos = 35 + row * 65;
                this.addSlot(new PagedCardSlot(this.binderContainer, localIndex, xPos, yPos, this));
            }
        }

        // Inventaire du joueur
        int invY = 229;
        int invX = 49;
        for (int row = 0; row < 3; ++row) {
            for (int col = 0; col < 9; ++col) {
                this.addSlot(new LockedSlot(playerInventory, col + row * 9 + 9, invX + col * 18, invY + row * 18));
            }
        }

        for (int col = 0; col < 9; ++col) {
            this.addSlot(new LockedSlot(playerInventory, col, invX + col * 18, invY + 58));
        }
    }

    private static int resolveLockedInventorySlot(Inventory playerInventory, BinderLocator locator, ItemStack binderStack) {
        if (locator != null) {
            return switch (locator.type()) {
                case HAND -> locator.index() == 0 ? playerInventory.selected : -1;
                case INVENTORY -> locator.index();
                case ACCESSORY -> -1;
            };
        }
        if (!binderStack.isEmpty()) {
            for (int i = 0; i < playerInventory.items.size(); i++) {
                if (playerInventory.items.get(i) == binderStack) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean resolveLockedOffhand(Inventory playerInventory, BinderLocator locator, ItemStack binderStack) {
        if (locator != null) {
            return locator.type() == BinderLocator.Type.HAND && locator.index() != 0;
        }
        return !binderStack.isEmpty()
                && !playerInventory.offhand.isEmpty()
                && playerInventory.offhand.get(0) == binderStack;
    }

    static void loadStackIntoContainer(ItemStack sourceStack, Container container) {
        loadStackIntoContainer(sourceStack, container, ModDataComponents.BINDER_CONTENTS);
    }

    static void loadStackIntoContainer(
            ItemStack sourceStack,
            Container container,
            DataComponentType<List<ItemStack>> contentsComponent
    ) {
        if (sourceStack == null || sourceStack.isEmpty()) {
            return;
        }
        int totalSlots = container.getContainerSize();
        // Read from BINDER_CONTENTS (new, unlimited). Fall back to vanilla CONTAINER for
        // backward-compatibility with saves created before the 256-item fix.
        List<ItemStack> savedItems = sourceStack.get(contentsComponent);
        if (savedItems == null) {
            // Migration path: old binders stored data in DataComponents.CONTAINER (max 256).
            NonNullList<ItemStack> legacy = NonNullList.withSize(Math.min(totalSlots, 256), ItemStack.EMPTY);
            sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).copyInto(legacy);
            savedItems = legacy;
        }
        for (int i = 0; i < Math.min(savedItems.size(), totalSlots); i++) {
            ItemStack saved = savedItems.get(i);
            container.setItem(i, saved.isEmpty() ? ItemStack.EMPTY : saved.copy());
        }
    }

    static void writeContainerToStack(Container container, ItemStack targetStack) {
        writeContainerToStack(container, targetStack, ModDataComponents.BINDER_CONTENTS);
    }

    static void writeContainerToStack(
            Container container,
            ItemStack targetStack,
            DataComponentType<List<ItemStack>> contentsComponent
    ) {
        int lastNonEmpty = -1;
        for (int i = container.getContainerSize() - 1; i >= 0; i--) {
            if (!container.getItem(i).isEmpty()) {
                lastNonEmpty = i;
                break;
            }
        }
        List<ItemStack> items = new ArrayList<>(lastNonEmpty + 1);
        for (int i = 0; i <= lastNonEmpty; i++) {
            ItemStack slotStack = container.getItem(i);
            items.add(slotStack.isEmpty() ? ItemStack.EMPTY : slotStack.copy());
        }
        // Save defensive copies to the unlimited BINDER_CONTENTS component so live container
        // mutations can never corrupt the stored component list.
        targetStack.set(contentsComponent, Collections.unmodifiableList(items));
        // Clear the old vanilla CONTAINER key to avoid confusion on legacy reads.
        targetStack.remove(DataComponents.CONTAINER);
    }

    private void saveToBinderStack() {
        if (!this.isServerSide || this.suppressSave) {
            return;
        }
        if (!this.binderValidator.test(this.binderStack)) {
            return;
        }
        if (this.locator != null && this.player != null && this.locator.findItem(this.player) != this.binderStack) {
            return;
        }
        writeContainerToStack(this.binderContainer, this.binderStack, this.contentsComponent);
        if (this.player != null) {
            this.player.getInventory().setChanged();
        }
    }

    public Container getContainer() {
        return this.binderContainer;
    }

    public void setPage(int page) {
        if (page >= 0 && page < tier.getPages()) {
            this.currentPage = page;
            this.broadcastChanges();
        }
    }
    
    private int getRarityWeight(String rarity) {
        if (rarity == null) return 0;
        return switch (rarity.toLowerCase()) {
            case "common" -> 1;
            case "uncommon" -> 2;
            case "rare" -> 3;
            case "epic" -> 4;
            case "legendary" -> 5;
            case "mythic" -> 6;
            default -> 0;
        };
    }
    
    public void sort(int sortMode) {
        List<ItemStack> cards = new ArrayList<>();
        int totalSlots = tier.getMaxSlots(SLOTS_PER_PAGE);

        Comparator<ItemStack> comparator = (s1, s2) -> {
            CardData d1 = s1.get(this.cardDataComponent);
            CardData d2 = s2.get(this.cardDataComponent);
            if (d1 == null && d2 == null) return 0;
            if (d1 == null) return 1;
            if (d2 == null) return -1;
            
            return switch (sortMode) {
                case 1 -> d1.pokemonId().compareTo(d2.pokemonId());
                case 2 -> Integer.compare(getRarityWeight(d2.rarity()), getRarityWeight(d1.rarity()));
                case 3 -> Integer.compare(d2.grade(), d1.grade());
                case 4 -> {
                    boolean c1 = com.howlite.cobblemoncards.util.CardUtil.isCosmeticCard(d1.pokemonId()) || d1.stat() == null;
                    boolean c2 = com.howlite.cobblemoncards.util.CardUtil.isCosmeticCard(d2.pokemonId()) || d2.stat() == null;
                    if (c1 && c2) yield d1.pokemonId().compareTo(d2.pokemonId());
                    if (c1) yield 1;
                    if (c2) yield -1;
                    int cmp = d1.stat().getSerializedName().compareTo(d2.stat().getSerializedName());
                    if (cmp != 0) yield cmp;
                    yield Float.compare(d2.statValue(), d1.statValue());
                }
                default -> 0;
            };
        };

        this.suppressSave = true;
        try {
            for (int i = 0; i < totalSlots; i++) {
                ItemStack stack = this.binderContainer.getItem(i);
                if (!stack.isEmpty()) {
                    cards.add(stack);
                    this.binderContainer.setItem(i, ItemStack.EMPTY);
                }
            }

            cards.sort(comparator);

            for (int i = 0; i < cards.size() && i < totalSlots; i++) {
                this.binderContainer.setItem(i, cards.get(i));
            }
        } finally {
            this.suppressSave = false;
        }
        this.saveToBinderStack();
        this.broadcastChanges();
    }

    public int getCurrentPage() { return currentPage; }
    public int getMaxPages() { return tier.getPages(); }

    @Override
    public void clicked(int slotId, int button, ClickType clickType, Player player) {
        if (clickType == ClickType.SWAP) {
            if ((this.lockedInventorySlot >= 0 && button == this.lockedInventorySlot)
                    || (this.lockedOffhand && button == 40)) {
                return;
            }
        }
        if (slotId >= 0 && slotId < this.slots.size()) {
            Slot slot = this.slots.get(slotId);
            if (slot instanceof LockedSlot lockedSlot && lockedSlot.isLockedSlot()) {
                return;
            }
        }
        super.clicked(slotId, button, clickType, player);
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        if (player != null && player.level() != null && !player.level().isClientSide()) {
            this.saveToBinderStack();
            PlatformHelper.INSTANCE.refreshEquippedModifiers(player);
        }
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        ItemStack newStack = ItemStack.EMPTY;
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        if (slot instanceof LockedSlot lockedSlot && lockedSlot.isLockedSlot()) {
            return ItemStack.EMPTY;
        }

        ItemStack originalStack = slot.getItem();
        newStack = originalStack.copy();
        boolean binderModified = false;

        this.suppressSave = true;
        try {
            if (index < SLOTS_PER_PAGE) {
                if (!this.moveItemStackTo(originalStack, SLOTS_PER_PAGE, this.slots.size(), true)) {
                    return ItemStack.EMPTY;
                }
                binderModified = true;
            } else {
                if (this.cardValidator.test(originalStack)) {
                    // Try current page first, then fall back to any empty slot in the binder.
                    boolean moved = this.moveItemStackTo(originalStack, 0, SLOTS_PER_PAGE, false);
                    if (!originalStack.isEmpty()) {
                        int totalBinderSlots = tier.getMaxSlots(SLOTS_PER_PAGE);
                        for (int i = 0; i < totalBinderSlots && !originalStack.isEmpty(); i++) {
                            if (this.binderContainer.getItem(i).isEmpty()) {
                                int maxCount = Math.min(this.binderContainer.getMaxStackSize(), originalStack.getMaxStackSize());
                                this.binderContainer.setItem(i, originalStack.split(Math.min(originalStack.getCount(), maxCount)));
                                moved = true;
                            }
                        }
                        if (moved) {
                            this.binderContainer.setChanged();
                        }
                    }
                    if (!moved) {
                        return ItemStack.EMPTY;
                    }
                    binderModified = true;
                } else {
                    return ItemStack.EMPTY;
                }
            }

            if (originalStack.isEmpty()) {
                slot.set(ItemStack.EMPTY);
            } else {
                slot.setChanged();
            }
        } finally {
            this.suppressSave = false;
        }

        if (binderModified) {
            this.saveToBinderStack();
        }
        return newStack;
    }

    @Override
    public boolean stillValid(Player player) {
        if (!this.binderValidator.test(this.binderStack)) {
            return false;
        }
        if (this.locator != null && player != null && player.level() != null && !player.level().isClientSide()) {
            return this.locator.findItem(player) == this.binderStack;
        }
        return true;
    }

    private static class PagedCardSlot extends Slot {
        private final int localIndex;
        private final BinderMenu menu;

        public PagedCardSlot(Container container, int localIndex, int x, int y, BinderMenu menu) {
            super(container, localIndex, x, y);
            this.localIndex = localIndex;
            this.menu = menu;
        }

        private int getBackingIndex() {
            return this.menu.getCurrentPage() * SLOTS_PER_PAGE + this.localIndex;
        }

        @Override
        public ItemStack getItem() {
            int idx = getBackingIndex();
            return idx < this.container.getContainerSize() ? this.container.getItem(idx) : ItemStack.EMPTY;
        }

        @Override
        public void set(ItemStack stack) {
            int idx = getBackingIndex();
            if (idx < this.container.getContainerSize()) {
                this.container.setItem(idx, stack);
                if (!(this.container instanceof SimpleContainer)) {
                    this.setChanged();
                }
            }
        }

        @Override
        public ItemStack remove(int amount) {
            int idx = getBackingIndex();
            return idx < this.container.getContainerSize() ? this.container.removeItem(idx, amount) : ItemStack.EMPTY;
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return this.menu.cardValidator.test(stack);
        }
    }

    private class LockedSlot extends Slot {
        public LockedSlot(Container container, int index, int x, int y) {
            super(container, index, x, y);
        }

        boolean isLockedSlot() {
            return lockedInventorySlot >= 0 && this.getContainerSlot() == lockedInventorySlot;
        }

        @Override
        public boolean mayPickup(Player player) {
            return !isLockedSlot() && this.getItem() != binderStack;
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return !isLockedSlot() && stack != binderStack;
        }
    }
}
