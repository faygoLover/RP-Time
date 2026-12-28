package faygolover.rptime.server;

import faygolover.rptime.TimeConfig;
import faygolover.rptime.core.DayCycle;
import faygolover.rptime.core.SleepLedger;
import faygolover.rptime.integration.CoreLink;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameRules;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerWakeUpEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Сон вместо ванильного пропуска ночи (план §5). Ночь идёт со скоростью сна, только когда за это все игроки в выживании
 * и приключении и хотя бы один из них спит на самом деле; ГМы (творческий, наблюдатель), мёртвые, исключённые на ночь и те, кого моды семейства велят не считать
 * (клиническая смерть Medicine), в счёт не входят. Кто-то встал — сразу обычный ход.
 * <p>
 * Голос и сон — разное: больничная койка голосует «спит» и наяву. Голос — {@code RpSleepCountEvent}, сон —
 * {@link CoreLink#asleep}. Лежащему наяву время ночи прокручивается как обычное, без сна.
 * <p>
 * Пока ускорено, раз в секунду голосовавшим прокручивается «лишнее» время (раны, голод, мышцы — через RP Core); вышедшим
 * (тела Medicine) — одним разом, когда ускорение кончится или сменится состав (вход, выход, подъём, остановка). Ванилла сама будит спящих утром; если утро настало, а они
 * ещё спят (гроза), будим сами.
 */
public final class SleepService {
    private SleepService() {}

    private static final Set<UUID> EXCLUDED = new HashSet<>();
    /** Голосуют за ночь и спят. */
    private static final List<ServerPlayer> SLEEPERS = new ArrayList<>();
    /** Голосуют за ночь, но не спят (больничная койка наяву). */
    private static final List<ServerPlayer> RESTING = new ArrayList<>();
    private static final List<ServerPlayer> BLOCKERS = new ArrayList<>();
    private static final SleepLedger LEDGER = new SleepLedger();

    private static final int DAY_STORM_SKIP_TICKS = 100;

    private static boolean accelerating;
    private static boolean dayStormSleep;
    private static int dayStormTicks;
    private static boolean wasDay = true;
    private static int lastSleepers = -1, lastTotal = -1;
    private static boolean lastAll;
    private static int flushTimer;
    private static int notifyTimer;
    /** Идёт рассылка: слушатель прокрутки может разбудить игрока, и граница придёт внутри. */
    private static boolean delivering;
    /** После онлайна отдать и вышедшим: интервал закрывают, снаружи или вложенной границей. */
    private static boolean closeOffline;
    /** Вложенная граница начислила новое время, нужен ещё проход. */
    private static boolean accrued;

    public static void onServerTick(TickEvent.ServerTickEvent e) {
        MinecraftServer server = e.getServer();
        if (e.phase == TickEvent.Phase.START) {
            recheck(server);
            return;
        }
        TimeService.tick();
        if (TimeService.server() == null) return;
        accrue();
        ServerLevel overworld = server.overworld();
        DayCycle cycle = TimeService.cycle();
        long dayTime = overworld.getDayTime();
        boolean day = cycle.isDay(dayTime);
        boolean morning = day && !wasDay;
        wasDay = day;
        if (morning) EXCLUDED.clear();

        if (!TimeConfig.SLEEP_ENABLED.get()) {
            if (accelerating) stop(server, false);
            return;
        }
        if (morning && accelerating) {
            stop(server, true);
            return;
        }

        tally(server);
        boolean all = agreed(server);
        if (all) {
            if (!accelerating) {
                accelerating = true;
                dayStormSleep = day && overworld.isThundering();
                dayStormTicks = 0;
                flushTimer = 0;
                TimeService.takeExtraTicks();
            }
            if (dayStormSleep) {
                if (!day) {
                    dayStormSleep = false;
                    TimeService.setSleeping(true);
                } else {
                    TimeService.setSleeping(false);
                    if (!overworld.isThundering() || ++dayStormTicks >= DAY_STORM_SKIP_TICKS) {
                        stop(server, true);
                        return;
                    }
                }
            } else {
                TimeService.setSleeping(true);
            }
        } else if (!all && accelerating) {
            // Ванилла будит на рассвете чуть раньше начала дня. Само начало дня поймано выше, а днём (гроза) и вечером
            // после 12500, пока светло, отказ — это не утро (кроме случая, когда днём уже кончилась гроза).
            boolean finished = dayStormSleep ? !overworld.isThundering() : (overworld.isDay() && cycle.nearDawn(dayTime));
            stop(server, finished);
        }
        if (accelerating && ++flushTimer >= 20) {
            flushTimer = 0;
            deliver(server, false);
        }
        announce(all);
        notifyInactive(server, all);
    }

    /**
     * Перед ходом времени: между тиками могли разбудить, войти, выйти или прокрутить время командой. Состав считаем
     * заново, чтобы тик достался тем, кто его проживёт, а несогласная ночь не прошла ещё один быстрый тик. Конец
     * ускорения (утро, погода) — по-прежнему в конце тика.
     */
    private static void recheck(MinecraftServer server) {
        if (!accelerating || TimeService.server() == null) return;
        accrue();
        tally(server);
        TimeService.setSleeping(!dayStormSleep && TimeConfig.SLEEP_ENABLED.get() && agreed(server));
    }

    /** Можно ли ускорять ночь при последнем подсчёте. Как в ванилле: спать до утра — только ночью или в грозу. */
    private static boolean agreed(MinecraftServer server) {
        ServerLevel overworld = server.overworld();
        return !SLEEPERS.isEmpty() && BLOCKERS.isEmpty() && !TimeService.paused()
                && server.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)
                && (!TimeService.cycle().isDay(overworld.getDayTime()) || overworld.isThundering());
    }

    /** Кто как считается сейчас — в {@link #SLEEPERS}, {@link #RESTING} и {@link #BLOCKERS}. */
    private static void tally(MinecraftServer server) {
        SLEEPERS.clear();
        RESTING.clear();
        BLOCKERS.clear();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.isSpectator() || p.isCreative() || p.isDeadOrDying() || EXCLUDED.contains(p.getUUID())) continue;
            CoreLink.Count c = CoreLink.count(p, p.isSleepingLongEnough() ? CoreLink.Count.SLEEPING : CoreLink.Count.BLOCKS);
            if (c == CoreLink.Count.SLEEPING) (CoreLink.asleep(p) ? SLEEPERS : RESTING).add(p);
            else if (c == CoreLink.Count.BLOCKS) BLOCKERS.add(p);
        }
    }

    /** Лишнее время с прошлого раза — по последнему подсчёту: спавшим, лежавшим наяву и вышедшим. Звать до смены состава. */
    private static boolean accrue() {
        double ticks = TimeService.takeExtraTicks();
        if (ticks <= 0) return false;
        LEDGER.accrue(ticks, ids(SLEEPERS), ids(RESTING));
        return true;
    }

    private static List<UUID> ids(List<ServerPlayer> players) {
        List<UUID> ids = new ArrayList<>(players.size());
        for (ServerPlayer p : players) ids.add(p.getUUID());
        return ids;
    }

    /**
     * Единственная рассылка, без рекурсии: граница из слушателя прокрутки только отмечается в {@link #closeInterval}.
     * Вышедшим — после всего онлайна и только если интервал закрывают. Второй проход — лишь когда по ходу начислено новое.
     */
    private static void deliver(MinecraftServer server, boolean close) {
        delivering = true;
        closeOffline = close;
        try {
            do {
                do {
                    accrued = false;
                    for (ServerPlayer p : List.copyOf(server.getPlayerList().getPlayers())) give(p);
                } while (accrued);
                if (closeOffline) CoreLink.sleepSkipOffline(server, LEDGER.takeOffline());
            } while (accrued);
        } finally {
            delivering = false;
            closeOffline = false;
            accrued = false;
        }
    }

    /**
     * Целые секунды — тому, кто их прожил, во сне или наяву, даже если уже встал. Мёртвому тело не крутим. Каждый счёт
     * списан до своего события: игрок, вышедший из слушателя, второй раз не получит, а остаток заберёт в onLogout.
     */
    private static void give(ServerPlayer p) {
        long slept = LEDGER.takeSlept(p.getUUID());
        if (!p.isDeadOrDying()) CoreLink.nightSkip(p, slept, true);
        long awake = LEDGER.takeAwake(p.getUUID());
        if (!p.isDeadOrDying()) CoreLink.nightSkip(p, awake, false);
    }

    /**
     * Закрыть интервал старому составу: каждому — его секунды, вышедшим — копилку. Из слушателя прокрутки не рассылает:
     * начисляет и просит идущую рассылку закрыть вышедших после онлайна.
     */
    static void closeInterval(MinecraftServer server) {
        boolean fresh = accrue();
        if (delivering) {
            accrued |= fresh;
            closeOffline = true;
            return;
        }
        deliver(server, true);
    }

    /**
     * Ведущий сейчас прокрутит или остановит время либо спящий в позе проснётся или сменит её: прожитое до этого отдать
     * сейчас ({@code RpTimeBoundaryEvent} Core).
     */
    public static void onTimeBoundary(MinecraftServer server) {
        if (TimeService.server() != null) closeInterval(server);
    }

    /** HIGHEST: до того как Medicine снимет заглушку, а Needs сверит отметку ночи. */
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || TimeService.server() == null) return;
        closeInterval(p.server);
    }

    /** HIGHEST: до того как Medicine оставит заглушку, а Needs запомнит отметку ночи. */
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || TimeService.server() == null) return;
        closeInterval(p.server);
        give(p); // выход из слушателя прокрутки: идущая рассылка до него могла не дойти
        LEDGER.forget(p.getUUID());
        SLEEPERS.removeIf(s -> s.getUUID().equals(p.getUUID()));
        RESTING.removeIf(s -> s.getUUID().equals(p.getUUID()));
    }

    /** HIGHEST: встаёт с кровати (рассвет, удар, выход) — хвост отдать, пока он для всех ещё спит. */
    public static void onWakeUp(PlayerWakeUpEvent e) {
        if (accelerating && e.getEntity() instanceof ServerPlayer p) closeInterval(p.server);
    }

    /** HIGHEST: до сохранения игроков и мира. */
    public static void onServerStopping(ServerStoppingEvent e) {
        if (TimeService.server() != null) closeInterval(e.getServer());
    }

    /** Конец ускорения: остаток спавшим, копилку вышедшим; утро — разбудить, погода, событие конца сна. */
    private static void stop(MinecraftServer server, boolean morning) {
        accelerating = false;
        dayStormSleep = false;
        dayStormTicks = 0;
        TimeService.setSleeping(false);
        closeInterval(server);
        if (!morning) return;
        ServerLevel overworld = server.overworld();
        for (ServerPlayer p : List.copyOf(server.getPlayerList().getPlayers())) {
            if (p.isSleeping()) p.stopSleepInBed(false, true);
            else CoreLink.wakeUp(p);
        }
        ForgeEventFactory.onSleepFinished(overworld, overworld.getDayTime(), overworld.getDayTime());
        if (TimeConfig.CLEAR_WEATHER.get() && server.getGameRules().getBoolean(GameRules.RULE_WEATHER_CYCLE) && overworld.isRaining())
            overworld.setWeatherParameters(0, 0, false, false);
    }

    /** Строка над хотбаром: «Спят: 2 из 3» или «Все спят — ночь идёт быстрее». Только при смене. */
    private static void announce(boolean all) {
        int sleepers = SLEEPERS.size(), total = sleepers + RESTING.size() + BLOCKERS.size();
        if (sleepers == lastSleepers && total == lastTotal && all == lastAll) return;
        lastSleepers = sleepers;
        lastTotal = total;
        lastAll = all;
        if (sleepers == 0) return;
        Component msg = all ? Component.translatable("rptime.sleep.all")
                : Component.translatable("rptime.sleep.status", sleepers, total);
        for (ServerPlayer p : SLEEPERS) p.displayClientMessage(msg, true);
        for (ServerPlayer p : RESTING) p.displayClientMessage(msg, true);
        for (ServerPlayer p : BLOCKERS) p.displayClientMessage(msg, true);
    }

    /** Все спят, а ночь держат только неактивные — ГМам раз в минуту, с подсказкой «проспать до утра» ({@code /rptime sleep set 6:00}). */
    private static void notifyInactive(MinecraftServer server, boolean all) {
        if (all || SLEEPERS.isEmpty() || BLOCKERS.isEmpty()) {
            notifyTimer = 0;
            return;
        }
        long idleMs = Math.round(TimeConfig.INACTIVE_MINUTES.get() * 60_000);
        long now = Util.getMillis();
        for (ServerPlayer p : BLOCKERS) {
            if (now - p.getLastActionTime() < idleMs) {
                notifyTimer = 0;
                return;
            }
        }
        if (notifyTimer-- > 0) return;
        notifyTimer = 20 * 60;
        MutableComponent msg = Component.translatable("rptime.sleep.inactive").withStyle(ChatFormatting.GOLD);
        for (ServerPlayer p : BLOCKERS) {
            String name = p.getGameProfile().getName();
            msg.append(" ").append(Component.literal(name).withStyle(ChatFormatting.WHITE)).append(" ")
                    .append(Component.translatable("rptime.sleep.exclude_button").withStyle(Style.EMPTY
                            .withColor(ChatFormatting.GREEN).withUnderlined(true)
                            .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/rptime sleep set 6:00"))
                            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.translatable("rptime.sleep.exclude_hover", name)))));
        }
        for (ServerPlayer gm : server.getPlayerList().getPlayers()) {
            if (gm.hasPermissions(2)) gm.sendSystemMessage(msg);
        }
    }

    /** {@code /time exclude}: не считать до утра. */
    public static boolean exclude(ServerPlayer p) {
        return EXCLUDED.add(p.getUUID());
    }

    public static int clearExcluded() {
        int n = EXCLUDED.size();
        EXCLUDED.clear();
        return n;
    }

    public static boolean accelerating() {
        return accelerating;
    }

    public static void onServerStopped(ServerStoppedEvent e) {
        EXCLUDED.clear();
        SLEEPERS.clear();
        RESTING.clear();
        BLOCKERS.clear();
        accelerating = false;
        dayStormSleep = false;
        dayStormTicks = 0;
        wasDay = true;
        lastSleepers = lastTotal = -1;
        lastAll = false;
        LEDGER.clear();
        notifyTimer = 0;
    }
}
