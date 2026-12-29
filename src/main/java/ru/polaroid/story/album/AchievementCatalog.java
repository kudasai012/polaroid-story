package ru.polaroid.story.album;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Fixed narrative copy for story episodes. Keeping it outside the network
 * payload preserves compatibility with albums created by earlier prototypes.
 */
public final class AchievementCatalog {
    public static final String FRIENDS_PAGE = "friends";
    public static final String SELFIE_PAGE = "selfie";
    public static final String PORTFOLIO_PAGE = "portfolio";
    public static final String SLEEP_PAGE = "sleep";

    /** First story slot (page 1, left page, top-left common card). */
    public static final int FRIENDS_SLOT_INDEX = 0;
    /** First rare (blue) card on page 1 (right page, top-left). */
    public static final int SLEEP_SLOT_INDEX = 4;

    public static final String FIRST_STEP = "Первый шаг";
    public static final String FRIENDS_TITLE = "Мы друзья?";
    public static final String FRIENDS_SUMMARY =
            "Первый общий кадр вы сделали вместе — так началась ваша общая история.";
    public static final String FRIENDS_DESCRIPTION =
            "Сначала это был всего лишь один кадр. Вы остановились рядом, подняли камеру и решили "
            + "сохранить этот миг среди камней, ветра и бескрайней воды. На фотографии теперь есть "
            + "не только место, куда вы однажды добрались, но и человек, который был рядом. Может быть, "
            + "вы знакомы давно, а может, только встретились в этом мире. Пока никто не знает, куда "
            + "приведёт дорога и сколько ещё страниц появится в альбоме. Но у путешествия уже есть "
            + "начало: вы разделили первый кадр, оставили его в этой главе и сможете вернуться к нему, "
            + "когда вокруг изменятся пейзажи, погода и ваши планы. Иногда достаточно одного снимка, "
            + "чтобы простой день стал воспоминанием. Посмотрите на фотографию ещё раз: кто первым "
            + "заметил это место, кто предложил остановиться и кто нажал на спуск? Ответы останутся "
            + "частью вашей истории. Это не конец главы, а её первая строка. Следующий кадр может "
            + "оказаться совсем рядом — за поворотом, на вершине или у нового берега.";

    public static final String SLEEP_TITLE = "Тихая ночь";
    public static final String SLEEP_HINT = "Поспите рядом";
    public static final String SLEEP_HINT_DESCRIPTION =
            "Поставьте две кровати вплотную друг к другу и ложитесь спать вместе, чтобы открыть это воспоминание.";
    public static final String SLEEP_SUMMARY =
            "Вы уснули рядом, и эта ночь стала теплее всех слов.";
    public static final String SLEEP_DESCRIPTION =
            "Когда день стихает и за стенами остаётся только ночной ветер, нет ничего спокойнее, "
            + "чем оказаться рядом. Вы поставили кровати плечом к плечу, повернулись друг к другу "
            + "и просто позволили миру подождать до рассвета. В этом коротком снимке — тихое объятие, "
            + "мягкий свет комнаты и ощущение дома, которое создают не стены и крыша, а человек рядом. "
            + "Камера поймала миг прежде, чем наступило утро, чтобы эта ночь навсегда осталась на "
            + "редкой странице вашего альбома. Просыпаясь, помните: самые тёплые воспоминания "
            + "начинаются не с громких приключений, а с моментов, когда вы просто вместе.";

    public static final long DISPLAY_MS = 5_000L;

    private static final Achievement FRIENDS = new Achievement(
            FRIENDS_TITLE, FRIENDS_TITLE, FRIENDS_SUMMARY, FRIENDS_DESCRIPTION);
    private static final Achievement SLEEP = new Achievement(
            SLEEP_TITLE, SLEEP_TITLE, SLEEP_SUMMARY, SLEEP_DESCRIPTION);

    private AchievementCatalog() {}

    public static Achievement forPhoto(PhotoMetadata photo) {
        if (isSharedPhoto(photo)) return FRIENDS;
        if (isSharedSleepPhoto(photo)) return SLEEP;
        String title = photo == null || photo.caption == null || photo.caption.isBlank()
                ? "Момент без названия" : photo.caption;
        return new Achievement(
                "Кадр из альбома",
                title,
                "Этот момент сохранён в сюжетном альбоме.",
                "Фотография хранит игровой пейзаж и людей, которые были в кадре. "
                + "Откройте личное портфолио, чтобы вернуться к этому моменту.");
    }

    public static Achievement forPage(String page) {
        if (SLEEP_PAGE.equals(page)) return SLEEP;
        return FRIENDS;
    }

    /** A page label alone never turns a solo/legacy record into a friends achievement. */
    public static boolean isSharedPhoto(PhotoMetadata photo) {
        if (photo == null || !FRIENDS_PAGE.equals(photo.page)) return false;
        Set<UUID> people = participantIds(photo);
        return people.size() > 1;
    }

    /** Validates a shared sleep story photo with at least two participants. */
    public static boolean isSharedSleepPhoto(PhotoMetadata photo) {
        if (photo == null || !SLEEP_PAGE.equals(photo.page)) return false;
        Set<UUID> people = participantIds(photo);
        return people.size() > 1;
    }

    /** Maps a story photo to a fixed album slot, or -1 if it should use the next free slot. */
    public static int storySlotFor(PhotoMetadata photo) {
        if (photo == null || photo.page == null) return -1;
        if (SLEEP_PAGE.equals(photo.page)) return SLEEP_SLOT_INDEX;
        if (FRIENDS_PAGE.equals(photo.page)) return FRIENDS_SLOT_INDEX;
        return -1;
    }

    /**
     * Returns each participant for whom this is the first shared photo. History
     * is the persisted album itself, so the decision survives server restarts.
     */
    public static List<UUID> firstSharedRecipients(PhotoMetadata photo, Iterable<PhotoMetadata> history) {
        if (!isSharedPhoto(photo)) return List.of();
        List<UUID> result = new ArrayList<>();
        for (UUID uuid : participantIds(photo)) {
            boolean seen = false;
            if (history != null) {
                for (PhotoMetadata previous : history) {
                    if (isSharedPhoto(previous) && previous.involves(uuid)
                            && previous.timestamp <= photo.timestamp) {
                        seen = true;
                        break;
                    }
                }
            }
            if (!seen) result.add(uuid);
        }
        return result;
    }

    private static Set<UUID> participantIds(PhotoMetadata photo) {
        Set<UUID> result = new LinkedHashSet<>();
        if (photo == null) return result;
        if (photo.photographer != null) result.add(photo.photographer);
        if (photo.participants != null) {
            for (PhotoMetadata.Participant participant : photo.participants) {
                if (participant != null && participant.uuid != null) result.add(participant.uuid);
            }
        }
        return result;
    }

    public record Achievement(String name, String title, String summary, String description) {}
}
