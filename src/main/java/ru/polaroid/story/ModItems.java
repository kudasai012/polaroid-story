package ru.polaroid.story;

import net.minecraft.item.Item;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Rarity;
import ru.polaroid.story.item.AlbumItem;
import ru.polaroid.story.item.CameraItem;

public final class ModItems {
    public static final Item CAMERA = Registry.register(Registries.ITEM,
            PolaroidStoryMod.id("camera"), new CameraItem(new Item.Settings().maxCount(1).rarity(Rarity.UNCOMMON)));
    public static final Item ALBUM = Registry.register(Registries.ITEM,
            PolaroidStoryMod.id("album"), new AlbumItem(new Item.Settings().maxCount(1).rarity(Rarity.UNCOMMON)));

    private ModItems() {}
    public static void register() { /* Forces static registration. */ }
}
