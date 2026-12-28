import faygolover.rptime.core.DayCycle;
import faygolover.rptime.core.SleepLedger;

import java.util.*;

/** Лёгкая проверка раздачи времени сна на настоящих SleepLedger и DayCycle, без Minecraft. Запуск — docs/MAP.md, раздел 10. */
public final class SleepLedgerCheck {
    private static int checks;
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);

    public static void main(String[] args) {
        // Выход посреди секунды: хвост уходящему, копилка вышедшим — только до него.
        SleepLedger l = new SleepLedger();
        l.accrue(190, List.of(A, B), List.of());
        eq(9, l.takeSlept(A), "leaver tail");
        eq(9, l.takeOffline(), "old offline");
        l.accrue(10, List.of(B), List.of());
        eq(10, l.takeSlept(B), "stayed, fraction kept");
        eq(1, l.takeOffline(), "offline after leave");
        eq(0, l.takeSlept(A), "leaver has no more");
        eq(0, l.takeSlept(A) + l.takeSlept(B) + l.takeOffline(), "repeat is empty");

        // Вход: старое — вышедшим, вошедшему ничего; бодрствующий дальше не копит.
        l.clear();
        l.accrue(400, List.of(A), List.of());
        eq(20, l.takeOffline(), "entrant gets it as offline");
        eq(0, l.takeSlept(C), "entrant online");
        l.accrue(400, List.of(A), List.of());
        eq(0, l.takeSlept(C), "entrant awake");
        eq(40, l.takeSlept(A), "sleeper keeps all");

        // Два выхода при пустой общей копилке и возврата при 11 тиках, в сети A не спит: было 22 тика ложного сна.
        l.clear();
        for (int i = 0; i < 2; i++) {
            eq(0, l.takeSlept(A), "awake before leave " + i);
            l.accrue(11, List.of(B), List.of());
            eq(0, l.takeOffline(), "offline at rejoin " + i);
            eq(0, l.takeSlept(A), "awake at rejoin " + i);
            l.accrue(9, List.of(B), List.of());
            eq(1, l.takeOffline(), "offline second " + i);
            eq(0, l.takeSlept(A), "awake after rejoin " + i);
        }
        eq(2, l.takeSlept(B), "sleeper meanwhile");
        // Уснул после возврата: ровно свои секунды, без надбавки и без вычета.
        l.accrue(19, List.of(A), List.of());
        eq(0, l.takeSlept(A), "asleep 19");
        l.accrue(1, List.of(A), List.of());
        eq(1, l.takeSlept(A), "asleep 20");

        // Дробь своего сна переживает выход и возврат.
        l.clear();
        l.accrue(15, List.of(A), List.of());
        eq(0, l.takeSlept(A), "own fraction");
        l.accrue(40, List.of(), List.of());
        l.accrue(5, List.of(A), List.of());
        eq(1, l.takeSlept(A), "own fraction after rejoin");

        // Смена спящих внутри интервала: каждому своё.
        l.clear();
        l.accrue(100, List.of(A), List.of());
        l.accrue(60, List.of(B), List.of());
        eq(5, l.takeSlept(A), "woke");
        eq(3, l.takeSlept(B), "fell asleep");

        // Лежал наяву, потом уснул: остаток бодрствования сном не становится, и наоборот.
        l.clear();
        l.accrue(35, List.of(B), List.of(A));
        l.accrue(15, List.of(A, B), List.of());
        eq(0, l.takeSlept(A), "awake rest is not sleep");
        eq(1, l.takeAwake(A), "awake seconds");
        l.accrue(5, List.of(A), List.of());
        eq(1, l.takeSlept(A), "own sleep only");
        eq(0, l.takeAwake(A), "sleep is not awake");
        l.accrue(5, List.of(), List.of(A));
        eq(1, l.takeAwake(A), "awake fraction kept");
        eq(2, l.takeSlept(B), "sleeper beside");

        // Пауза и обычный ход ничего не добавляют, накопленное не портят.
        DayCycle paused = new DayCycle(23500, 12500, 144000, 72000, 0, 11000 / 3600.0);
        l.clear();
        l.accrue(30, List.of(A), List.of());
        for (int i = 0; i < 1000; i++) l.accrue(paused.sleepExtra(15000, paused.advance(15000, 1)), List.of(A), List.of());
        l.accrue(-5, List.of(A), List.of());
        l.accrue(Double.NaN, List.of(A), List.of());
        eq(1, l.takeSlept(A), "pause");
        l.accrue(10, List.of(A), List.of());
        eq(1, l.takeSlept(A), "fraction over pause");

        // Случайные входы, выходы, подъёмы: спящий получает ровно целые секунды своего сна,
        // вышедший — своё отсутствие с погрешностью меньше секунды.
        Random r = new Random(28);
        DayCycle s = new DayCycle(23500, 12500, 144000, 72000, 1, 11000 / 3517.0);
        for (int run = 0; run < 200; run++) {
            l.clear();
            UUID[] ids = new UUID[5];
            boolean[] on = new boolean[5], sleep = new boolean[5];
            double[] slept = new double[5], away = new double[5];
            long[] got = new long[5], gotAway = new long[5];
            for (int i = 0; i < 5; i++) ids[i] = new UUID(run, i);
            double t = 12500;
            for (int tick = 0; tick < 3000; tick++) {
                double n = s.advance(t, 1), extra = s.sleepExtra(t, n);
                t = n;
                List<UUID> asleep = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    if (!on[i]) away[i] += extra;
                    else if (sleep[i]) {
                        asleep.add(ids[i]);
                        slept[i] += extra;
                    }
                }
                l.accrue(extra, asleep, List.of());
                int who = r.nextInt(5);
                boolean change = r.nextInt(15) == 0;
                if (change || tick == 2999) {
                    for (int i = 0; i < 5; i++) if (on[i]) got[i] += l.takeSlept(ids[i]);
                    long off = l.takeOffline();
                    for (int i = 0; i < 5; i++) if (!on[i]) gotAway[i] += off;
                } else if (tick % 20 == 0) {
                    for (int i = 0; i < 5; i++) if (on[i]) got[i] += l.takeSlept(ids[i]);
                }
                if (change) {
                    if (!on[who]) {
                        ok(Math.abs(away[who] / 20 - gotAway[who]) < 1, "away " + run + ": " + away[who] / 20 + " / " + gotAway[who]);
                        away[who] = gotAway[who] = 0;
                    }
                    on[who] = !on[who];
                }
                if (r.nextInt(10) == 0) sleep[r.nextInt(5)] ^= true;
            }
            for (int i = 0; i < 5; i++) {
                double rest = slept[i] / 20 - got[i];
                ok(rest > -1e-6 && rest < 1 + 1e-6, "slept " + run + ": " + slept[i] / 20 + " / " + got[i]);
            }
        }
        System.out.println("SleepLedgerCheck OK, " + checks);
    }

    private static void eq(long want, long got, String what) {
        ok(want == got, what + ": " + want + " / " + got);
    }

    private static void ok(boolean v, String what) {
        checks++;
        if (!v) throw new AssertionError(what);
    }
}
