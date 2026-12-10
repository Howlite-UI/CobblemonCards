package com.howlite.cobblemoncards.menu;

import com.howlite.cobblemoncards.component.CardData;
import com.howlite.cobblemoncards.component.CardStat;
import com.howlite.cobblemoncards.util.BinderLocator;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class BinderMenuPersistenceTest {
    private static DataComponentType<List<ItemStack>> testBinderContents;
    private static DataComponentType<CardData> testCardData;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        testBinderContents = DataComponentType.<List<ItemStack>>builder()
                .persistent(ItemStack.OPTIONAL_CODEC.listOf())
                .build();
        testCardData = DataComponentType.<CardData>builder()
                .persistent(CardData.CODEC)
                .build();
    }

    private static ItemStack makeBinder() {
        return new ItemStack(Items.BOOK);
    }

    private static ItemStack makeCard(String pokemonId, String rarity) {
        ItemStack stack = new ItemStack(Items.PAPER);
        stack.set(testCardData, new CardData(
                pokemonId, false, rarity, CardStat.MOVEMENT_SPEED, 0.5f, 0,
                Optional.empty(), Optional.empty()
        ));
        return stack;
    }

    private static String cardId(ItemStack stack) {
        CardData data = stack.get(testCardData);
        return data == null ? null : data.pokemonId();
    }

    private static BinderMenu openMenu(Inventory inventory, BinderLocator locator, ItemStack binderStack, boolean serverSide) {
        return new BinderMenu(
                null,
                1,
                inventory,
                locator,
                binderStack,
                serverSide,
                testBinderContents,
                testCardData,
                stack -> !stack.isEmpty() && stack.is(Items.BOOK),
                stack -> stack.is(Items.PAPER)
        );
    }

    @Test
    void insertingCardsPersistsImmediatelyBeforeMenuCloses() {
        Inventory inventory = new Inventory(null);
        inventory.selected = 0;
        ItemStack binder = makeBinder();
        inventory.items.set(0, binder);

        ItemStack pikachu = makeCard("pikachu", "common");
        ItemStack charizard = makeCard("charizard", "rare");
        inventory.items.set(9, charizard);

        BinderMenu menu = openMenu(inventory, BinderLocator.hand(InteractionHand.MAIN_HAND), binder, true);

        // Place one card directly into page 0 slot 0 and shift-click another from inventory.
        menu.slots.get(0).set(pikachu);
        // Inventory slot 9 is the first main-inventory slot (menu index 12 = SLOTS_PER_PAGE).
        menu.quickMoveStack(null, BinderMenu.SLOTS_PER_PAGE);

        // Simulate server shutdown / PlayerList.saveAll() BEFORE removed() is ever called.
        List<ItemStack> saved = binder.get(testBinderContents);
        assertNotNull(saved, "Binder contents must be written immediately on slot changes");
        assertEquals(2, saved.size());
        assertEquals("pikachu", cardId(saved.get(0)));
        assertEquals("charizard", cardId(saved.get(1)));
        assertTrue(inventory.items.get(9).isEmpty(), "Shift-clicked card should have left player inventory");
    }

    @Test
    void removingCardUpdatesBinderImmediatelyWithoutCorruptingPriorSnapshot() {
        Inventory inventory = new Inventory(null);
        inventory.selected = 2;
        ItemStack binder = makeBinder();
        binder.set(testBinderContents, List.of(
                makeCard("bulbasaur", "common"),
                makeCard("mewtwo", "legendary")
        ));
        inventory.items.set(2, binder);

        List<ItemStack> beforeOpenSnapshot = binder.get(testBinderContents);
        assertNotNull(beforeOpenSnapshot);

        BinderMenu menu = openMenu(inventory, BinderLocator.hand(InteractionHand.MAIN_HAND), binder, true);

        // Remove slot 0 via Slot.remove (which calls split() on the container stack).
        ItemStack taken = menu.slots.get(0).remove(1);
        assertEquals("bulbasaur", cardId(taken));

        // Previous snapshot must remain intact (no shared mutable ItemStack reference).
        assertFalse(beforeOpenSnapshot.get(0).isEmpty());
        assertEquals("bulbasaur", cardId(beforeOpenSnapshot.get(0)));

        // Live binder item must already reflect the removal without closing the menu.
        List<ItemStack> afterRemove = binder.get(testBinderContents);
        assertNotNull(afterRemove);
        assertEquals(2, afterRemove.size());
        assertTrue(afterRemove.get(0).isEmpty());
        assertEquals("mewtwo", cardId(afterRemove.get(1)));
    }

    @Test
    void sortingPersistsSortedOrderImmediatelyWithoutClosingMenu() {
        Inventory inventory = new Inventory(null);
        inventory.selected = 1;
        ItemStack binder = makeBinder();
        binder.set(testBinderContents, List.of(
                makeCard("zapdos", "legendary"),
                makeCard("abra", "common"),
                makeCard("mew", "mythic")
        ));
        inventory.items.set(1, binder);

        BinderMenu menu = openMenu(inventory, BinderLocator.hand(InteractionHand.MAIN_HAND), binder, true);
        menu.sort(1); // Sort by pokemonId ascending

        List<ItemStack> saved = binder.get(testBinderContents);
        assertNotNull(saved);
        assertEquals(List.of("abra", "mew", "zapdos"), saved.stream().map(BinderMenuPersistenceTest::cardId).toList());
    }

    @Test
    void legacyVanillaContainerMigratesAndClearsLegacyComponentOnChange() {
        Inventory inventory = new Inventory(null);
        inventory.selected = 0;
        ItemStack binder = makeBinder();
        binder.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(makeCard("eevee", "uncommon"))));
        inventory.items.set(0, binder);

        BinderMenu menu = openMenu(inventory, BinderLocator.hand(InteractionHand.MAIN_HAND), binder, true);
        menu.slots.get(1).set(makeCard("gengar", "rare"));

        assertNull(binder.get(DataComponents.CONTAINER), "Legacy CONTAINER component should be cleared on save");
        List<ItemStack> saved = binder.get(testBinderContents);
        assertNotNull(saved);
        assertEquals(List.of("eevee", "gengar"), saved.stream().map(BinderMenuPersistenceTest::cardId).toList());
    }

    @Test
    void lockedSlotStaysLockedAfterClientSyncAndBlocksHotbarAndOffhandSwaps() {
        Inventory inventory = new Inventory(null);
        inventory.selected = 3;
        ItemStack binder = makeBinder();
        inventory.items.set(3, binder);

        BinderMenu menu = openMenu(inventory, BinderLocator.hand(InteractionHand.MAIN_HAND), binder, false);

        // Hotbar slot 3 is at menu index: 12 (binder) + 27 (main inv) + 3 = 42.
        Slot binderSlot = menu.slots.get(BinderMenu.SLOTS_PER_PAGE + 27 + 3);
        assertFalse(binderSlot.mayPickup(null));
        assertFalse(binderSlot.mayPlace(makeCard("pikachu", "common")));

        // Simulate ClientboundContainerSetSlotPacket replacing the client stack with a new instance.
        ItemStack syncedCopy = binder.copy();
        inventory.items.set(3, syncedCopy);
        assertNotSame(binder, inventory.items.get(3));
        assertFalse(binderSlot.mayPickup(null), "Locked slot must stay locked even after client stack sync");

        // Swapping hotbar slot 3 into another slot must be blocked.
        ItemStack otherCard = makeCard("lucario", "rare");
        inventory.items.set(9, otherCard);
        menu.clicked(BinderMenu.SLOTS_PER_PAGE, 3, ClickType.SWAP, null);
        assertSame(syncedCopy, inventory.items.get(3), "Hotbar swap must not move the open binder");
        assertSame(otherCard, inventory.items.get(9));

        // Offhand binder must block offhand swap (button 40).
        Inventory offhandInv = new Inventory(null);
        ItemStack offhandBinder = makeBinder();
        offhandInv.offhand.set(0, offhandBinder);
        offhandInv.items.set(9, otherCard);
        BinderMenu offhandMenu = openMenu(offhandInv, BinderLocator.hand(InteractionHand.OFF_HAND), offhandBinder, false);
        offhandMenu.clicked(BinderMenu.SLOTS_PER_PAGE, 40, ClickType.SWAP, null);
        assertSame(offhandBinder, offhandInv.offhand.get(0), "Offhand swap must not move the open binder");
        assertSame(otherCard, offhandInv.items.get(9));
    }
}
