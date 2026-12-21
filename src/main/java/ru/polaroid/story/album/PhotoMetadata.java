package ru.polaroid.story.album;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class PhotoMetadata {
    public UUID id;
    public String caption;
    public String description;
    public String page;
    public UUID photographer;
    public String photographerName;
    public List<Participant> participants = new ArrayList<>();
    public long timestamp;
    public String dimension;
    public double x;
    public double y;
    public double z;
    public int width;
    public int height;

    public PhotoMetadata() {}

    public PhotoMetadata(UUID id, String caption, String page, UUID photographer, String photographerName,
                         List<Participant> participants, long timestamp, String dimension,
                         double x, double y, double z, int width, int height) {
        this.id = id;
        this.caption = caption;
        this.page = page;
        this.photographer = photographer;
        this.photographerName = photographerName;
        this.participants = new ArrayList<>(participants);
        this.timestamp = timestamp;
        this.dimension = dimension;
        this.x = x;
        this.y = y;
        this.z = z;
        this.width = width;
        this.height = height;
    }

    public boolean involves(UUID player) {
        if (player == null) return false;
        if (player.equals(photographer)) return true;
        if (participants != null) {
            for (Participant participant : participants) {
                if (participant != null && player.equals(participant.uuid)) return true;
            }
        }
        return false;
    }

    public String participantNames() {
        List<String> names = new ArrayList<>();
        for (Participant participant : participants) names.add(participant.name);
        return String.join(", ", names);
    }

    public NbtCompound toNbt() {
        NbtCompound nbt = new NbtCompound();
        nbt.putUuid("id", id);
        nbt.putString("caption", caption);
        nbt.putString("description", description == null ? "" : description);
        nbt.putString("page", page);
        nbt.putUuid("photographer", photographer);
        nbt.putString("photographerName", photographerName);
        NbtList people = new NbtList();
        for (Participant participant : participants) {
            NbtCompound person = new NbtCompound();
            person.putUuid("uuid", participant.uuid);
            person.putString("name", participant.name);
            people.add(person);
        }
        nbt.put("participants", people);
        nbt.putLong("timestamp", timestamp);
        nbt.putString("dimension", dimension);
        nbt.putDouble("x", x);
        nbt.putDouble("y", y);
        nbt.putDouble("z", z);
        nbt.putInt("width", width);
        nbt.putInt("height", height);
        return nbt;
    }

    public static PhotoMetadata fromNbt(NbtCompound nbt) {
        PhotoMetadata photo = new PhotoMetadata();
        photo.id = nbt.getUuid("id");
        photo.caption = nbt.getString("caption");
        photo.description = nbt.getString("description");
        photo.page = nbt.getString("page");
        photo.photographer = nbt.getUuid("photographer");
        photo.photographerName = nbt.getString("photographerName");
        NbtList people = nbt.getList("participants", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < people.size(); i++) {
            NbtCompound person = people.getCompound(i);
            photo.participants.add(new Participant(person.getUuid("uuid"), person.getString("name")));
        }
        photo.timestamp = nbt.getLong("timestamp");
        photo.dimension = nbt.getString("dimension");
        photo.x = nbt.getDouble("x");
        photo.y = nbt.getDouble("y");
        photo.z = nbt.getDouble("z");
        photo.width = nbt.getInt("width");
        photo.height = nbt.getInt("height");
        return photo;
    }

    public static final class Participant {
        public UUID uuid;
        public String name;
        public Participant() {}
        public Participant(UUID uuid, String name) { this.uuid = uuid; this.name = name; }
    }
}
