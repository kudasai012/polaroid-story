package ru.polaroid.story.album;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Fixed narrative copy for the first episode. Keeping it outside the network
 * payload preserves compatibility with albums created by earlier prototypes.
 */
public final class AchievementCatalog {
    public static final String FRIENDS_PAGE = "friends";
    public static final String SELFIE_PAGE = "selfie";
    public static final String PORTFOLIO_PAGE = "portfolio";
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
    public static final long DISPLAY_MS = 5_000L;

    private static final Achievement FRIENDS = new Achievement(
            FRIENDS_TITLE, FRIENDS_TITLE, FRIENDS_SUMMARY, FRIENDS_DESCRIPTION);

    private AchievementCatalog() {}

    public static Achievement forPhoto(PhotoMetadata photo) {
        if (isSharedPhoto(photo)) return FRIENDS;
        String title = photo == null || photo.caption == null || photo.caption.isBlank()
                ? "Момент без названия" : photo.caption;
        return new Achievement(
                "Кадр из альбома",
                title,
                "Этот момент сохранён в сюжетном альбоме.",
                "Фотография хранит игровой пейзаж и людей, которые были в кадре. "
                + "Откройте личное портфолио, чтобы вернуться к этому моменту.");
    }

    /** A page label alone never turns a solo/legacy record into a friends achievement. */
    public static boolean isSharedPhoto(PhotoMetadata photo) {
        if (photo == null || !FRIENDS_PAGE.equals(photo.page)) return false;
        Set<UUID> people = participantIds(photo);
        return people.size() > 1;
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
