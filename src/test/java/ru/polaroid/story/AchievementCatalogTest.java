package ru.polaroid.story;

import org.junit.jupiter.api.Test;
import ru.polaroid.story.album.AchievementCatalog;
import ru.polaroid.story.album.PhotoMetadata;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AchievementCatalogTest {
    private static final UUID PHOTOGRAPHER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FRIEND = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID NEW_FRIEND = UUID.fromString("33333333-3333-3333-3333-333333333333");

    @Test
    void friendsEpisodeUsesFixedAchievementCopyOnlyForSharedPhoto() {
        PhotoMetadata photo = photo(AchievementCatalog.FRIENDS_PAGE, PHOTOGRAPHER, FRIEND);

        AchievementCatalog.Achievement achievement = AchievementCatalog.forPhoto(photo);

        assertEquals("Мы друзья?", achievement.name());
        assertEquals("Мы друзья?", achievement.title());
        assertTrue(achievement.summary().contains("общий кадр"));
        assertTrue(achievement.description().contains("истории"));
    }

    @Test
    void soloSelfieIsOrdinaryEvenIfLegacyPageSayFriends() {
        PhotoMetadata selfie = photo(AchievementCatalog.SELFIE_PAGE, PHOTOGRAPHER);
        assertEquals("Селфи", AchievementCatalog.forPhoto(selfie).title());
        assertEquals("Кадр из альбома", AchievementCatalog.forPhoto(selfie).name());
        assertFalse(AchievementCatalog.isSharedPhoto(selfie));

        PhotoMetadata malformedLegacy = photo(AchievementCatalog.FRIENDS_PAGE, PHOTOGRAPHER);
        assertFalse(AchievementCatalog.isSharedPhoto(malformedLegacy));
        assertEquals("Кадр из альбома", AchievementCatalog.forPhoto(malformedLegacy).name());
        assertTrue(AchievementCatalog.firstSharedRecipients(malformedLegacy, List.of()).isEmpty());
    }

    @Test
    void firstSharedPhotoNotifiesEachParticipantExactlyOnce() {
        PhotoMetadata first = photo(AchievementCatalog.FRIENDS_PAGE, PHOTOGRAPHER, FRIEND);
        assertEquals(List.of(PHOTOGRAPHER, FRIEND),
                AchievementCatalog.firstSharedRecipients(first, List.of()));

        PhotoMetadata second = photo(AchievementCatalog.FRIENDS_PAGE, PHOTOGRAPHER, FRIEND);
        assertTrue(AchievementCatalog.firstSharedRecipients(second, List.of(first)).isEmpty());

        PhotoMetadata laterWithNewFriend = photo(AchievementCatalog.FRIENDS_PAGE,
                PHOTOGRAPHER, FRIEND, NEW_FRIEND);
        assertEquals(List.of(NEW_FRIEND),
                AchievementCatalog.firstSharedRecipients(laterWithNewFriend, List.of(first)));
    }

    @Test
    void anEarlierShutterWinsEvenIfItsUploadFinishesAfterALaterPhoto() {
        PhotoMetadata earlier = photo(AchievementCatalog.FRIENDS_PAGE, PHOTOGRAPHER, FRIEND);
        earlier.timestamp = 1_700_000_000_000L;
        PhotoMetadata laterFinishedFirst = photo(AchievementCatalog.FRIENDS_PAGE, PHOTOGRAPHER, FRIEND);
        laterFinishedFirst.timestamp = earlier.timestamp + 1_000L;

        assertEquals(List.of(PHOTOGRAPHER, FRIEND),
                AchievementCatalog.firstSharedRecipients(earlier, List.of(laterFinishedFirst)));
        assertTrue(AchievementCatalog.firstSharedRecipients(laterFinishedFirst, List.of(earlier)).isEmpty());
    }

    @Test
    void earlierSoloPhotoDoesNotConsumeFirstSharedAchievement() {
        PhotoMetadata solo = photo(AchievementCatalog.SELFIE_PAGE, PHOTOGRAPHER);
        PhotoMetadata shared = photo(AchievementCatalog.FRIENDS_PAGE, PHOTOGRAPHER, FRIEND);
        assertEquals(List.of(PHOTOGRAPHER, FRIEND),
                AchievementCatalog.firstSharedRecipients(shared, List.of(solo)));
    }

    @Test
    void unknownPageGetsSafeFallback() {
        PhotoMetadata photo = new PhotoMetadata();
        photo.page = "future";
        photo.caption = "Дом у океана";

        AchievementCatalog.Achievement achievement = AchievementCatalog.forPhoto(photo);

        assertEquals("Дом у океана", achievement.title());
        assertFalse(achievement.description().isBlank());
    }

    @Test
    void sleepEpisodeUsesRareSlotFourAndRequiresTwoParticipants() {
        PhotoMetadata sleep = photo(AchievementCatalog.SLEEP_PAGE, PHOTOGRAPHER, FRIEND);
        assertTrue(AchievementCatalog.isSharedSleepPhoto(sleep));
        assertEquals(AchievementCatalog.SLEEP_SLOT_INDEX, AchievementCatalog.storySlotFor(sleep));
        assertEquals(4, AchievementCatalog.SLEEP_SLOT_INDEX);
        assertEquals(AchievementCatalog.SLEEP_TITLE, AchievementCatalog.forPhoto(sleep).title());
        assertEquals("Поспите рядом", AchievementCatalog.SLEEP_HINT);

        PhotoMetadata soloSleep = photo(AchievementCatalog.SLEEP_PAGE, PHOTOGRAPHER);
        assertFalse(AchievementCatalog.isSharedSleepPhoto(soloSleep));
        assertEquals("Кадр из альбома", AchievementCatalog.forPhoto(soloSleep).name());

        PhotoMetadata friends = photo(AchievementCatalog.FRIENDS_PAGE, PHOTOGRAPHER, FRIEND);
        assertEquals(AchievementCatalog.FRIENDS_SLOT_INDEX, AchievementCatalog.storySlotFor(friends));
        assertEquals(0, AchievementCatalog.FRIENDS_SLOT_INDEX);
    }

    @Test
    void missingCaptionDoesNotBreakOldAlbumEntries() {
        PhotoMetadata photo = new PhotoMetadata();
        photo.page = "legacy";
        photo.caption = "";

        assertEquals("Момент без названия", AchievementCatalog.forPhoto(photo).title());
        assertEquals("Момент без названия", AchievementCatalog.forPhoto(null).title());
    }

    private static PhotoMetadata photo(String page, UUID photographer, UUID... friends) {
        List<PhotoMetadata.Participant> participants = new ArrayList<>();
        participants.add(new PhotoMetadata.Participant(photographer, "Фотограф"));
        for (UUID friend : friends) participants.add(new PhotoMetadata.Participant(friend, "Друг"));
        return new PhotoMetadata(UUID.randomUUID(),
                AchievementCatalog.FRIENDS_PAGE.equals(page) ? "Мы друзья?" : "Селфи", page,
                photographer, "Фотограф", participants, 1760000000000L,
                "minecraft:overworld", 0, 64, 0, 512, 384);
    }
}
