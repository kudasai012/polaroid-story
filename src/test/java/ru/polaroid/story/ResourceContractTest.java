package ru.polaroid.story;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ResourceContractTest {
    private static final String ROOT = "assets/polaroid_story/";

    @Test
    void cameraUsesItsThreeDimensionalMeshInGuiAndWorld() throws IOException {
        JsonObject gui = json(ROOT + "models/item/camera.json");
        assertEquals("polaroid_story:item/camera_world", gui.get("parent").getAsString());
        assertTrue(gui.getAsJsonObject("display").has("gui"));

        JsonObject world = json(ROOT + "models/item/camera_world.json");
        assertEquals("minecraft:block/block", world.get("parent").getAsString());
        assertEquals(25, world.getAsJsonArray("elements").size());
        assertEquals("polaroid_story:item/camera_world",
                world.getAsJsonObject("textures").get("palette").getAsString());
        JsonObject display = world.getAsJsonObject("display");
        assertTrue(display.has("firstperson_righthand"));
        assertTrue(display.has("firstperson_lefthand"));
        assertTrue(display.has("thirdperson_righthand"));
        assertTrue(display.has("thirdperson_lefthand"));
        assertTrue(display.has("gui"));
        var firstPerson = display.getAsJsonObject("firstperson_righthand");
        assertEquals(0.30, firstPerson.getAsJsonArray("scale").get(0).getAsDouble());
        assertEquals(0.9, firstPerson.getAsJsonArray("translation").get(2).getAsDouble());
        assertEquals(0.78, display.getAsJsonObject("thirdperson_righthand")
                .getAsJsonArray("scale").get(0).getAsDouble());
        assertEquals(0, firstPerson.getAsJsonArray("rotation").get(1).getAsInt(),
                "Selfie shows the flipped lens side, not the old rear screen");

        try (InputStream stream = resource(ROOT + "textures/item/camera_world.png")) {
            var image = ImageIO.read(stream);
            assertNotNull(image);
            assertEquals(16, image.getWidth());
            assertEquals(16, image.getHeight());
        }
        assertNotNull(resource(ROOT + "textures/item/camera_world.png.mcmeta"));
    }

    @Test
    void proceduralAlbumDoesNotShipTheCopiedRasterBook() {
        assertNull(ResourceContractTest.class.getClassLoader()
                .getResource(ROOT + "textures/gui/album_book.png"));
    }

    private static JsonObject json(String path) throws IOException {
        try (InputStream stream = resource(path);
             InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static InputStream resource(String path) {
        InputStream stream = ResourceContractTest.class.getClassLoader().getResourceAsStream(path);
        assertNotNull(stream, "Missing test resource: " + path);
        return stream;
    }
}
