import faygolover.rptime.core.DayCycle;

import java.util.Random;

/** Лёгкая проверка хода времени на настоящем DayCycle, без Minecraft. Запуск — docs/MAP.md, раздел 10. */
public final class DayCycleCheck {
    private static int checks;

    public static void main(String[] args) {
        DayCycle c = new DayCycle(23500, 12500, 144000, 72000, 1, 0);

        // Чуть ниже 12500 из-за округления: время не должно прыгать назад.
        for (int day = 0; day < 400; day += 57)
            for (double d : new double[]{1e-7, 1e-9, 0, -1e-7}) {
                for (int edge : new int[]{12500, 23500}) {
                    double t = day * 24000.0 + edge - d, n = c.advance(t, 1);
                    ok(n > t && n - t < 1, "edge " + t + " -> " + n);
                }
            }
        ok(c.isDay(12499) && !c.isDay(12500) && !c.isDay(23499) && c.isDay(23500), "phases");

        // Полные сутки тик за тиком, как TimeService: целая часть и дробь отдельно.
        for (int start = 0; start < 13; start++) {
            long whole = start;
            double frac = 0;
            for (int i = 0; i < 216000; i++) {
                double next = c.advance(whole + frac, 1);
                ok(next > whole + frac, "monotonic at " + (whole + frac));
                whole = (long) Math.floor(next);
                frac = next - whole;
            }
            near(start + 24000, whole + frac, 1e-3, "full day");
        }

        // Единицы: отрезок времени суток в тиках обычного хода.
        near(144000, c.baseTicks(-500, 12500), 1e-3, "day");
        near(72000, c.baseTicks(12500, 23500), 1e-3, "night");
        // Как CoreBridge.secondsBetween: ночь — ровно час и на сотые сутки, через 24000 — без скачка.
        near(3600, c.baseTicks(12500, 23500) / 20.0, 1e-6, "night seconds");
        near(3600, c.baseTicks(2412500, 2423500) / 20.0, 1e-6, "night seconds, day 100");
        near(1000 / c.dayRate() + 500 / c.nightRate(), c.baseTicks(23000, 24500), 1e-3, "over 24000");
        near(216000 * 2, c.baseTicks(777, 48777), 1e-3, "two days");
        near(10 / c.dayRate() + 10 / c.nightRate(), c.baseTicks(12490, 12510), 1e-3, "dusk");
        near(10 / c.dayRate() + 10 / c.nightRate(), c.baseTicks(23490, 23510), 1e-3, "dawn");
        near(0, c.baseTicks(100, 50), 0, "back");

        // Сон: добавка + прожитое телом = то, что показали часы.
        for (double speed : new double[]{0.01, 0.5, 1, 4, 19}) {
            DayCycle s = new DayCycle(23500, 12500, 144000, 72000, speed, 11000 / 3600.0);
            double t = 12500, extra = 0;
            for (int i = 0; i < 3600; i++) {
                double n = s.advance(t, 1);
                extra += s.sleepExtra(t, n);
                t = n;
            }
            near(72000, extra + 3600 * speed, 0.1, "sleep speed " + speed);
        }
        // Сон медленнее обычного хода, пауза, не спят — ноль, а не минус.
        DayCycle slow = new DayCycle(23500, 12500, 144000, 72000, 100, 11000 / 3600.0);
        near(0, slow.sleepExtra(15000, slow.advance(15000, 1)), 0, "slow sleep");
        DayCycle zero = new DayCycle(23500, 12500, 144000, 72000, 0, 11000 / 3600.0);
        near(15000, zero.advance(15000, 1), 0, "zero speed");
        near(0, zero.sleepExtra(15000, 15003), 0, "zero speed extra");
        near(0, c.sleepExtra(15000, 15003), 0, "awake");

        ok(!c.nearDawn(12500) && !c.nearDawn(12541) && c.nearDawn(23460) && !c.nearDawn(23500), "nearDawn");

        // Случайные сутки: advance и baseTicks обратны друг другу.
        Random r = new Random(28);
        for (int i = 0; i < 100000; i++) {
            int a = r.nextInt(24000), b = (a + 1 + r.nextInt(23999)) % 24000;
            DayCycle x = new DayCycle(a, b, 200 + r.nextInt(200000), 200 + r.nextInt(200000), 1, 0);
            double from = r.nextInt(1000000) + r.nextDouble(), ticks = r.nextDouble() * 400;
            near(ticks, x.baseTicks(from, x.advance(from, ticks)), 0.05, "inverse " + x + " from " + from);
        }
        System.out.println("DayCycleCheck OK, " + checks);
    }

    private static void near(double want, double got, double eps, String what) {
        ok(Math.abs(want - got) <= eps, what + ": " + want + " / " + got);
    }

    private static void ok(boolean v, String what) {
        checks++;
        if (!v) throw new AssertionError(what);
    }
}
