package faygolover.rptime.integration;

import faygolover.rpcore.api.RpCoreAPI;
import faygolover.rpcore.api.event.RpSleepCountEvent;
import faygolover.rpcore.api.event.RpTimeBoundaryEvent;
import faygolover.rpcore.api.event.RpTimeSkipEvent;
import faygolover.rpcore.api.event.RpTimeSkipOfflineEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;

/** Вызовы RP Core. Грузится, только если Core стоит ({@link CoreLink#present}). */
final class CoreBridge {
    private CoreBridge() {}

    /** Сообщить Core, что пауза, длина суток, скорость и границы ночи — наши. */
    static void registerSource() {
        java.util.function.BooleanSupplier running =
                () -> faygolover.rptime.server.TimeService.server() == null || !faygolover.rptime.server.TimeService.state().paused();
        java.util.function.Consumer<Boolean> set = r -> faygolover.rptime.server.TimeService.setPaused(!r);
        try {
            RpCoreAPI.registerTimeSource(new faygolover.rpcore.api.TimeSource() {
                @Override
                public boolean running() {
                    return running.getAsBoolean();
                }

                @Override
                public void setRunning(boolean value) {
                    set.accept(value);
                }

                @Override
                public double dayLengthSeconds() {
                    return faygolover.rptime.api.RpTimeAPI.dayLengthSeconds();
                }

                @Override
                public double speed() {
                    return faygolover.rptime.api.RpTimeAPI.speed();
                }

                @Override
                public boolean isNight(long dayTime) {
                    return !faygolover.rptime.server.TimeService.cycle().isDay(dayTime);
                }

                /** Без {@code /time speed} и сна, как и {@link #dayLengthSeconds}. Старый Core метод не зовёт. */
                @Override
                public double secondsBetween(long from, long to) {
                    return faygolover.rptime.server.TimeService.cycle().baseTicks(from, to) / 20.0;
                }
            });
        } catch (NoClassDefFoundError | NoSuchMethodError old) {
            try {
                RpCoreAPI.registerTimeSource(running, set, faygolover.rptime.api.RpTimeAPI::dayLengthSeconds,
                        faygolover.rptime.api.RpTimeAPI::speed);
            } catch (NoSuchMethodError older) {
                RpCoreAPI.registerTimeSource(running, set, faygolover.rptime.api.RpTimeAPI::dayLengthSeconds);
            }
        }
    }

    /** Закрывать интервал сна перед командами {@code /rptime} (Core 0.18.1+, на старом события нет). */
    static void listenBoundary() {
        try {
            MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, false, RpTimeBoundaryEvent.class,
                    e -> faygolover.rptime.server.SleepService.onTimeBoundary(e.server()));
        } catch (NoClassDefFoundError old) {
            faygolover.rptime.RpTime.LOGGER.info("RP Time: RP Core старше 0.18.1, перед командами /rptime интервал сна не закрывается.");
        }
    }

    static boolean timeRunning() {
        return RpCoreAPI.timeRunning();
    }

    static boolean timeControlEnabled() {
        return RpCoreAPI.timeControlEnabled();
    }

    static boolean setTimeRunning(boolean running) {
        return RpCoreAPI.setTimeRunning(running);
    }

    static CoreLink.Count count(ServerPlayer player, CoreLink.Count initial) {
        RpSleepCountEvent e = new RpSleepCountEvent(player, RpSleepCountEvent.Count.valueOf(initial.name()));
        MinecraftForge.EVENT_BUS.post(e);
        return CoreLink.Count.valueOf(e.count().name());
    }

    /** Есть ли в Core {@code asleep} (0.14.0+). */
    private static boolean asleepKnown = true;

    static boolean asleep(ServerPlayer player) {
        if (RpCoreAPI.unconscious(player)) return false;
        if (asleepKnown) {
            try {
                return RpCoreAPI.asleep(player);
            } catch (NoSuchMethodError old) {
                asleepKnown = false;
            }
        }
        return player.isSleeping() || RpCoreAPI.postureSleeping(player);
    }

    static void wakeUp(ServerPlayer player) {
        try {
            if (RpCoreAPI.postureSleeping(player)) RpCoreAPI.wakeFromPosture(player);
        } catch (NoSuchMethodError ignored) {
        }
    }

    static void nightSkip(ServerPlayer player, long seconds, boolean sleeping) {
        MinecraftForge.EVENT_BUS.post(new RpTimeSkipEvent(player, seconds, sleeping, RpTimeSkipEvent.Scope.ALL));
    }

    static void sleepSkipOffline(MinecraftServer server, long seconds) {
        MinecraftForge.EVENT_BUS.post(new RpTimeSkipOfflineEvent(server, seconds, true, RpTimeSkipEvent.Scope.ALL));
    }
}
