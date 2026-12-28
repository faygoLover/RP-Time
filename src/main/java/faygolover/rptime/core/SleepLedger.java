package faygolover.rptime.core;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Кому сколько «лишнего» времени сна причитается, без Minecraft. Два независимых счёта: у игрока — только тики, которые
 * он сам проспал в сети, у вышедших — один общий. Наружу время уходит целыми секундами, дробь ждёт следующей выдачи.
 * <p>
 * Общая дробь при входе и выходе не делится: событие Core для вышедших одно на всех, личного остатка в нём нет.
 * Погрешность — docs/MAP.md, раздел 9.
 */
public final class SleepLedger {
    private static final double SECOND = 20;

    private final Map<UUID, Double> online = new HashMap<>();
    /** Общая копилка вышедших: событие для них одно на всех. */
    private double offline;

    /** Прошло {@code ticks} лишних тиков: их проспали {@code sleepers} и прожили все вышедшие. */
    public void accrue(double ticks, Collection<UUID> sleepers) {
        if (!(ticks > 0)) return;
        for (UUID id : sleepers) online.merge(id, ticks, Double::sum);
        offline += ticks;
    }

    /** Забрать целые секунды игрока. */
    public long take(UUID id) {
        double t = online.getOrDefault(id, 0.0);
        if (t < SECOND) return 0;
        long seconds = (long) Math.floor(t / SECOND);
        double rest = t - seconds * SECOND;
        if (rest > 0) online.put(id, rest);
        else online.remove(id);
        return seconds;
    }

    /** Забрать целые секунды вышедших. */
    public long takeOffline() {
        long seconds = (long) Math.floor(offline / SECOND);
        offline -= seconds * SECOND;
        return seconds;
    }

    public void clear() {
        online.clear();
        offline = 0;
    }
}
