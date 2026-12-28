package faygolover.rptime.core;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Кому сколько «лишнего» времени ускоренной ночи причитается, без Minecraft. Независимые счета: у игрока в сети —
 * проспанное и прожитое без сна, у вышедших — один общий. Что из этого сон, решается при начислении, и между счетами
 * ничего не переходит. Наружу время уходит целыми секундами, дробь ждёт следующей выдачи с того же счёта.
 * <p>
 * Общая дробь при входе и выходе не делится: событие Core для вышедших одно на всех, личного остатка в нём нет.
 * Погрешность — docs/MAP.md, раздел 9.
 */
public final class SleepLedger {
    private static final double SECOND = 20;

    private final Map<UUID, Double> slept = new HashMap<>();
    private final Map<UUID, Double> awake = new HashMap<>();
    /** Общая копилка вышедших: событие для них одно на всех. */
    private double offline;

    /** Прошло {@code ticks} лишних тиков: их проспали {@code sleepers}, прожили без сна {@code resting} и все вышедшие. */
    public void accrue(double ticks, Collection<UUID> sleepers, Collection<UUID> resting) {
        if (!(ticks > 0)) return;
        for (UUID id : sleepers) slept.merge(id, ticks, Double::sum);
        for (UUID id : resting) awake.merge(id, ticks, Double::sum);
        offline += ticks;
    }

    /** Забрать целые секунды, которые игрок проспал. */
    public long takeSlept(UUID id) {
        return take(slept, id);
    }

    /** Забрать целые секунды, которые игрок прожил без сна. */
    public long takeAwake(UUID id) {
        return take(awake, id);
    }

    private static long take(Map<UUID, Double> account, UUID id) {
        double t = account.getOrDefault(id, 0.0);
        if (t < SECOND) return 0;
        long seconds = (long) Math.floor(t / SECOND);
        double rest = t - seconds * SECOND;
        if (rest > 0) account.put(id, rest);
        else account.remove(id);
        return seconds;
    }

    /** Забрать целые секунды вышедших. */
    public long takeOffline() {
        long seconds = (long) Math.floor(offline / SECOND);
        offline -= seconds * SECOND;
        return seconds;
    }

    /** Забыть дробные остатки игрока при выходе. */
    public void forget(UUID id) {
        slept.remove(id);
        awake.remove(id);
    }

    public void clear() {
        slept.clear();
        awake.clear();
        offline = 0;
    }
}
