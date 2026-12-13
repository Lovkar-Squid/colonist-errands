package me.lovkar.errands.restartprobe;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.jobs.IJob;
import com.minecolonies.api.entity.ai.ITickingStateAI;
import com.minecolonies.api.entity.ai.statemachine.states.CitizenAIState;
import com.minecolonies.api.entity.ai.statemachine.states.IState;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.core.colony.CitizenData;
import com.minecolonies.core.entity.ai.workers.AbstractEntityAIBasic;
import com.minecolonies.core.entity.citizen.EntityCitizen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Headless rig check of Colonist Errands' restart helper (3.0.2: RestartNudge + RestartPolicy)
 * against MineColonies' real citizen AI, in the colony the Voyager colony test builds.
 * <p>
 * Scenarios, one after the other on the same worker (a citizen whose master AI is WORK/WORKING),
 * with a second citizen kept hungry (saturation 0, so its master AI is EATING) the whole time:
 * <ul>
 *   <li>A - restart a worker at work: Errands should pause them once and MineColonies' job AI should
 *       run the restart (MineColonies' AbstractBuilding.onRestart un-pauses them itself); then 60 s
 *       with no further pause;</li>
 *   <li>B - restart the hungry citizen: Errands must never pause them and should post one note;</li>
 *   <li>F - restart the worker while their job AI is kept waiting (setDelay, so MineColonies' own
 *       restart event cannot win): Errands should restart them directly after 60 s at work;</li>
 *   <li>E - the "player" un-pauses the worker Errands paused: Errands should let go for good;</li>
 *   <li>D - the server stops while Errands holds the worker paused: Errands' ServerStoppingEvent
 *       handler should un-pause them before the worlds save (checked from a LOWEST listener).</li>
 * </ul>
 * Prints "[restartprobe] CHECK ...: OK|FAIL ..." lines and, last, "[restartprobe] RESULT ...".
 * Built with build-errands.ps1 -Probe restartprobe, run with run-rig.ps1 -Name restartprobe.
 */
@Mod("restartprobe")
public class RestartProbe {
    private static final Logger LOGGER = LoggerFactory.getLogger("restartprobe");
    private static final String T = "[restartprobe] ";

    private static final long PICK_WAIT_MS = 60_000L;
    private static final long A_TIMEOUT_MS = 300_000L;
    private static final long AFTER_MS = 60_000L;
    private static final long PAUSE_WAIT_MS = 50_000L;
    private static final long F_TIMEOUT_MS = 130_000L;
    private static final long E_WATCH_MS = 30_000L;
    private static final long GAP_MS = 10_000L;
    private static final long D_HOLD_MS = 8_000L;

    private int tick;
    private MinecraftServer server;
    private ServerLevel level;
    private IColony colony;
    private ServerPlayer fake;
    private int stage;
    private long stageStart;
    private long t0 = -1L;
    private Track worker;
    private Track hungry;
    private Req a, b, f, e, d;
    private final List<Track> tracks = new ArrayList<>();
    private final List<Req> reqs = new ArrayList<>();
    private List<String> linesAfterA = List.of();
    private List<String> linesAfterF = List.of();
    private List<String> linesAfterE = List.of();
    private boolean dHeldAtStop;
    private boolean resultLogged;
    private int bad;
    private int checks;

    /** One citizen we watch every tick. */
    private static final class Track {
        final ICitizenData data;
        final String role;
        final String name;
        boolean init;
        boolean paused;
        boolean pending;
        Req open;
        int strayPauses;
        final Map<String, Integer> aiSeen = new TreeMap<>();

        Track(final ICitizenData data, final String role) {
            this.data = data;
            this.role = role;
            this.name = data.getName();
        }
    }

    /** One restart request the probe made. */
    private static final class Req {
        final String label;
        final Track who;
        final long scheduledAt;
        boolean block;
        boolean atWorkAtSchedule;
        String stateAtSchedule = "";
        int pauses;
        long firstPauseAt = -1L;
        String pauseState = "";
        boolean pausedWhileNotAtWork;
        long clearedAt = -1L;
        boolean clearedWhilePaused;
        long unpausedAt = -1L;
        boolean done;
        boolean timedOut;
        boolean probeCleared;
        boolean probeUnpaused;
        boolean pausedAtClose;
        String jobAiAtDone = "";
        int stalls;

        Req(final String label, final Track who, final long at) {
            this.label = label;
            this.who = who;
            this.scheduledAt = at;
        }
    }

    public RestartProbe(final IEventBus bus) {
        NeoForge.EVENT_BUS.addListener(EventPriority.NORMAL, ServerTickEvent.Post.class, this::onTick);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, ServerStoppingEvent.class, this::onStopping);
    }

    // ------------------------------------------------------------------ ticking

    private void onTick(final ServerTickEvent.Post ev) {
        tick++;
        server = ev.getServer();
        final long now = System.currentTimeMillis();
        try {
            if (tick == 900) {
                setUp();
            }
            if (stage >= 1 && stage < 9) {
                if (stage >= 2) {
                    observe(now);
                }
                if (stage >= 2 && tick % 40 == 0) {
                    status(now);
                }
                if (tick % 20 == 0) {
                    advance(now);
                }
            }
        } catch (final Throwable t) {
            LOGGER.error(T + "probe failed at tick {} stage {}", tick, stage, t);
            bad++;
            if (stage < 8) {
                stage = 8;
            }
        }
    }

    private void setUp() {
        level = server.overworld();
        fake = FakePlayerFactory.getMinecraft(level);
        int best = -1;
        for (final IColony c : IColonyManager.getInstance().getAllColonies()) {
            int live = 0;
            for (final ICitizenData cd : c.getCitizenManager().getCitizens()) {
                if (cd.getEntity().isPresent()) {
                    live++;
                }
            }
            if (live > best || (live == best && colony != null && c.getID() > colony.getID())) {
                best = live;
                colony = c;
            }
        }
        if (colony == null) {
            LOGGER.info(T + "no colony - is the Voyager colony test running?");
            stage = 8;
            return;
        }
        int alive = 0;
        for (final ICitizenData cd : colony.getCitizenManager().getCitizens()) {
            if (cd.getEntity().isPresent()) {
                alive++;
            }
        }
        if (alive == 0) {
            for (final ICitizenData cd : colony.getCitizenManager().getCitizens()) {
                try {
                    colony.getCitizenManager().spawnOrCreateCitizen(cd, level);
                } catch (final Throwable ignored) {
                }
            }
            LOGGER.info(T + "colony was inactive - asked MineColonies to respawn its citizens");
        }
        // a working day and dry weather for the whole run: citizens go to bed after 10600 and stay in when it rains
        level.setDayTime(1000L);
        level.setWeatherParameters(200_000, 0, false, false);
        LOGGER.info(T + "colony {} ({} citizens on the books, active {}), day time set to 1000, weather cleared",
                colony.getID(), colony.getCitizenManager().getCitizens().size(), colony.isActive());
        for (final ICitizenData cd : colony.getCitizenManager().getCitizens()) {
            final AbstractEntityCitizen ent = cd.getEntity().orElse(null);
            final IBuilding wb = cd.getWorkBuilding();
            int forced = 0;
            if (ent != null) {
                forced += force(ent.blockPosition());
            }
            if (wb != null) {
                forced += force(wb.getPosition());
            }
            LOGGER.info(T + "citizen {} (id {}): job {}, work building {} at {}, {} chunk(s) newly forced, {}", cd.getName(), cd.getId(),
                    cd.getJob() == null ? "none" : cd.getJob().getClass().getSimpleName(),
                    wb == null ? "none" : wb.getClass().getSimpleName(), wb == null ? "-" : wb.getPosition().toShortString(),
                    forced, describe(cd));
        }
        stage = 1;
        stageStart = System.currentTimeMillis();
    }

    /** Force the 3x3 chunks around a position; returns how many were not forced before. */
    private int force(final BlockPos pos) {
        int n = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (level.setChunkForced((pos.getX() >> 4) + dx, (pos.getZ() >> 4) + dz, true)) {
                    n++;
                }
            }
        }
        return n;
    }

    private void advance(final long now) {
        keepDayAndHunger();
        switch (stage) {
            case 1 -> pick(now);
            case 2 -> {
                if (a.done) {
                    LOGGER.info(T + "A finished after {} s - watching {} for {} s more (no new pause wanted)", secs(now - a.scheduledAt),
                            worker.name, AFTER_MS / 1000);
                    next(3, now);
                } else if (now - a.scheduledAt > A_TIMEOUT_MS) {
                    a.timedOut = true;
                    LOGGER.info(T + "A timed out after {} s: restart still pending {}, paused {}, pauses seen {}", secs(now - a.scheduledAt),
                            worker.data.shouldRestart(), isPaused(worker.data), a.pauses);
                    cleanup(a);
                    next(3, now);
                }
            }
            case 3 -> {
                if (now - stageStart >= AFTER_MS) {
                    linesAfterA = errandsLines();
                    f = schedule(worker, "F (at work, MineColonies' own restart kept from running)", true, now);
                    next(4, now);
                }
            }
            case 4 -> {
                block(f);
                if (f.done) {
                    LOGGER.info(T + "F finished after {} s", secs(now - f.scheduledAt));
                    next(5, now);
                } else if ((f.firstPauseAt < 0 && now - f.scheduledAt > PAUSE_WAIT_MS) || now - f.scheduledAt > F_TIMEOUT_MS) {
                    f.timedOut = true;
                    LOGGER.info(T + "F timed out after {} s: restart still pending {}, paused {}, pauses seen {}", secs(now - f.scheduledAt),
                            worker.data.shouldRestart(), isPaused(worker.data), f.pauses);
                    cleanup(f);
                    next(5, now);
                }
            }
            case 5 -> {
                if (now - stageStart >= GAP_MS) {
                    linesAfterF = errandsLines();
                    e = schedule(worker, "E (at work, the player un-pauses them after Errands' pause)", true, now);
                    next(6, now);
                }
            }
            case 6 -> {
                block(e);
                if (e.firstPauseAt >= 0 && !e.probeUnpaused && now - e.firstPauseAt >= 3_000L) {
                    e.probeUnpaused = true;
                    setPaused(worker.data, false);
                    LOGGER.info(T + "E: un-paused {} the way the player's button does (CitizenData.setPaused(false))", worker.name);
                }
                final boolean watched = e.probeUnpaused && now - e.firstPauseAt >= 3_000L + E_WATCH_MS;
                if (watched || (e.firstPauseAt < 0 && now - e.scheduledAt > PAUSE_WAIT_MS)) {
                    if (!watched) {
                        e.timedOut = true;
                        LOGGER.info(T + "E: Errands never paused {} within {} s", worker.name, PAUSE_WAIT_MS / 1000);
                    }
                    LOGGER.info(T + "E over: restart still pending {}, paused {}, pauses seen {}", worker.data.shouldRestart(),
                            isPaused(worker.data), e.pauses);
                    cleanup(e);
                    next(7, now);
                }
            }
            case 7 -> {
                if (d == null) {
                    if (now - stageStart >= GAP_MS) {
                        linesAfterE = errandsLines();
                        d = schedule(worker, "D (at work, the server stops while Errands holds them paused)", true, now);
                    }
                } else {
                    block(d);
                    if ((d.firstPauseAt >= 0 && now - d.firstPauseAt >= D_HOLD_MS) || (d.firstPauseAt < 0 && now - d.scheduledAt > PAUSE_WAIT_MS)
                            || d.done) {
                        next(8, now);
                    }
                }
            }
            case 8 -> {
                finish(now);
                stage = 9;
            }
            default -> {
            }
        }
    }

    private void next(final int s, final long now) {
        stage = s;
        stageStart = now;
    }

    private void pick(final long now) {
        final List<ICitizenData> employed = new ArrayList<>();
        final List<ICitizenData> others = new ArrayList<>();
        for (final ICitizenData cd : colony.getCitizenManager().getCitizens()) {
            if (cd.getEntity().isEmpty()) {
                continue;
            }
            if (cd.getJob() != null && cd.getWorkBuilding() != null) {
                employed.add(cd);
            } else {
                others.add(cd);
            }
        }
        ICitizenData working = null;
        for (final ICitizenData cd : employed) {
            if (atWork(cd) && (working == null || cd.getJob().getClass().getSimpleName().contains("Photographer"))) {
                working = cd;
            }
        }
        if (working == null && now - stageStart < PICK_WAIT_MS) {
            if (tick % 200 == 0) {
                for (final ICitizenData cd : employed) {
                    LOGGER.info(T + "waiting for a citizen at work: {} {}", cd.getName(), describe(cd));
                }
            }
            return;
        }
        if (working == null) {
            LOGGER.info(T + "NO citizen reached citizen AI WORK/WORKING within {} s - running the at-work scenarios anyway", PICK_WAIT_MS / 1000);
            working = !employed.isEmpty() ? employed.get(0) : !others.isEmpty() ? others.get(0) : null;
        }
        if (working == null) {
            LOGGER.info(T + "no citizen with a body at all");
            stage = 8;
            return;
        }
        ICitizenData other = null;
        for (final ICitizenData cd : employed) {
            if (cd != working) {
                other = cd;
                break;
            }
        }
        if (other == null && !others.isEmpty()) {
            other = others.get(0);
        }
        worker = new Track(working, "worker");
        tracks.add(worker);
        LOGGER.info(T + "worker: {} - job {}, work building {} at {}", worker.name,
                working.getJob() == null ? "none" : working.getJob().getClass().getSimpleName(),
                working.getWorkBuilding() == null ? "none" : working.getWorkBuilding().getClass().getSimpleName(),
                working.getWorkBuilding() == null ? "-" : working.getWorkBuilding().getPosition().toShortString());
        if (other != null) {
            hungry = new Track(other, "hungry");
            tracks.add(hungry);
            other.setSaturation(0.0D);
            LOGGER.info(T + "hungry: {} - job {}, saturation set to 0 (kept there) so the citizen AI goes EATING", hungry.name,
                    other.getJob() == null ? "none" : other.getJob().getClass().getSimpleName());
        }
        t0 = now;
        for (final Track tr : tracks) {
            tr.paused = isPaused(tr.data);
            tr.pending = tr.data.shouldRestart();
            tr.init = true;
        }
        a = schedule(worker, "A (at work, MineColonies should restart them once paused)", false, now);
        if (hungry != null) {
            b = schedule(hungry, "B (not at work: hungry)", false, now);
        }
        next(2, now);
    }

    private Req schedule(final Track tr, final String label, final boolean block, final long now) {
        final Req r = new Req(label, tr, now);
        r.block = block;
        r.atWorkAtSchedule = atWork(tr.data);
        r.stateAtSchedule = describe(tr.data);
        tr.open = r;
        reqs.add(r);
        tr.data.scheduleRestart(fake);
        LOGGER.info(T + "+{}s {}: scheduleRestart on {} - at work {} ({})", secs(now - t0), label, tr.name, r.atWorkAtSchedule,
                r.stateAtSchedule);
        if (block) {
            block(r);
        }
        return r;
    }

    /** Keep the job AI waiting, so MineColonies' own restart event (STATE_BLOCKING) never gets its turn. */
    private void block(final Req r) {
        if (r == null || r.who.open != r || !r.who.data.shouldRestart()) {
            return;
        }
        final ITickingStateAI ai = jobAiObject(r.who.data);
        if (ai instanceof AbstractEntityAIBasic<?, ?> basic) {
            basic.setDelay(200);
            if (r.stalls++ == 0) {
                LOGGER.info(T + "{}: keeping {}'s job AI waiting (setDelay 200, renewed every second)", r.label.substring(0, 1), r.who.name);
            }
        } else if (r.stalls == 0) {
            r.stalls = -1;
            LOGGER.info(T + "{}: {}'s job AI is {} - cannot keep it waiting", r.label.substring(0, 1), r.who.name,
                    ai == null ? "missing" : ai.getClass().getSimpleName());
        }
    }

    /** The probe takes a request back (it timed out, or the scenario is over). */
    private void cleanup(final Req r) {
        r.probeCleared = r.who.data.shouldRestart();
        r.who.open = null;
        if (r.probeCleared) {
            r.who.data.restartDone();
        }
        r.who.pending = r.who.data.shouldRestart();
        r.who.paused = isPaused(r.who.data);
        r.pausedAtClose = r.who.paused;
        LOGGER.info(T + "{}: request closed by the probe (cleared the flag itself: {}, paused now {})", r.label.substring(0, 1),
                r.probeCleared, r.who.paused);
    }

    private void keepDayAndHunger() {
        if (level.getDayTime() % 24000L > 9000L) {
            level.setDayTime(1000L);
            LOGGER.info(T + "day time back to 1000");
        }
        if (level.isRaining()) {
            level.setWeatherParameters(200_000, 0, false, false);
        }
        if (hungry != null) {
            hungry.data.setSaturation(0.0D);
        }
    }

    // ------------------------------------------------------------------ watching

    private void observe(final long now) {
        for (final Track tr : tracks) {
            final boolean p = isPaused(tr.data);
            final boolean q = tr.data.shouldRestart();
            final Req r = tr.open;
            if (p && !tr.paused) {
                final boolean aw = atWork(tr.data);
                final String st = describe(tr.data);
                LOGGER.info(T + "+{}s {} {} PAUSED (by Errands - nothing else pauses here), at work {} ({})", secs(now - t0), tr.role, tr.name, aw, st);
                if (r != null) {
                    r.pauses++;
                    if (r.firstPauseAt < 0) {
                        r.firstPauseAt = now;
                        r.pauseState = st;
                    }
                    if (!aw) {
                        r.pausedWhileNotAtWork = true;
                    }
                } else {
                    tr.strayPauses++;
                    LOGGER.info(T + "  ...and no restart request of ours is open for {}", tr.name);
                }
            }
            if (!p && tr.paused) {
                LOGGER.info(T + "+{}s {} {} un-paused ({})", secs(now - t0), tr.role, tr.name, describe(tr.data));
                if (r != null && r.firstPauseAt >= 0 && r.unpausedAt < 0) {
                    r.unpausedAt = now;
                }
            }
            if (!q && tr.pending) {
                LOGGER.info(T + "+{}s {} {} restart flag CLEARED while paused {} ({})", secs(now - t0), tr.role, tr.name, p, describe(tr.data));
                if (r != null && r.clearedAt < 0) {
                    r.clearedAt = now;
                    r.clearedWhilePaused = p;
                }
            }
            if (q && !tr.pending) {
                LOGGER.info(T + "+{}s {} {} restart flag set", secs(now - t0), tr.role, tr.name);
            }
            tr.paused = p;
            tr.pending = q;
            if (r != null && !r.done && r.clearedAt >= 0 && !q && !p) {
                r.done = true;
                tr.open = null;
                r.jobAiAtDone = String.valueOf(jobAiState(tr.data));
                // MineColonies' own restart un-pauses too (AbstractBuilding.onRestart -> setPaused(false)), so
                // "cleared and un-paused in the same tick" does NOT tell the two paths apart: Errands' log does.
                LOGGER.info(T + "+{}s {} done: flag cleared {} s after scheduling ({}), un-paused {} s after Errands' pause, job AI now {}",
                        secs(now - t0), r.label.substring(0, 1), secs(r.clearedAt - r.scheduledAt),
                        r.clearedWhilePaused ? "while still paused" : "in the same tick as the un-pause",
                        r.firstPauseAt < 0 ? "?" : secs(now - r.firstPauseAt), r.jobAiAtDone);
            }
        }
    }

    private void status(final long now) {
        for (final Track tr : tracks) {
            final AbstractEntityCitizen ent = tr.data.getEntity().orElse(null);
            final IState ai = ent == null ? null : citizenAi(ent);
            tr.aiSeen.merge(String.valueOf(ai), 1, Integer::sum);
            LOGGER.info(T + "+{}s {} {}: {}", secs(now - t0), tr.role, tr.name, describe(tr.data));
        }
    }

    // ------------------------------------------------------------------ the end

    private void finish(final long now) {
        if (worker != null) {
            status(now);
        }
        final List<String> lines = errandsLines();
        LOGGER.info(T + "---- Colonist Errands [Restart] log lines ({}):", lines.size());
        for (final String l : lines) {
            LOGGER.info(T + "errands: {}", l.replace("Exception", "Exc.").replace("ERROR", "E-R-R"));
        }
        LOGGER.info(T + "---- checks");
        want("the restart helper never logged a problem", count(lines, "restart helper hit a problem") == 0
                && count(lines, "direct restart of") == 0, "problem lines: " + count(lines, "restart helper hit a problem")
                + ", failed direct restarts: " + count(lines, "direct restart of"));
        if (worker == null) {
            want("a citizen to test with", false, "none found");
            return;
        }
        final String wn = worker.name;
        want("a citizen was at work (citizen AI WORK/WORKING, entity ticking) when its restart was scheduled", a.atWorkAtSchedule,
                wn + " at A: " + a.stateAtSchedule);
        // A
        final List<String> inA = linesAfterA;
        final int aMc = count(inA, wn + " restarted, un-paused");
        final int aDirect = count(inA, wn + " restarted directly");
        want("A: the at-work citizen's restart completed and they ended un-paused", a.done && a.pauses == 1 && !a.probeCleared,
                "pauses " + a.pauses + (a.firstPauseAt < 0 ? "" : " (first at +" + secs(a.firstPauseAt - a.scheduledAt) + " s)")
                        + ", flag cleared " + (a.clearedAt < 0 ? "never (probe cleared it: " + a.probeCleared + ")"
                        : "at +" + secs(a.clearedAt - a.scheduledAt) + " s (" + secs(a.clearedAt - a.firstPauseAt) + " s after the pause) "
                        + (aDirect > 0 ? "by Errands' direct restart" : "by MineColonies' own restart (job AI " + a.jobAiAtDone + ", its onRestart un-paused them)"))
                        + ", Errands logged 'restarted, un-paused' x" + aMc + ", 'restarted directly' x" + aDirect
                        + ", waiting notes x" + count(inA, wn + " has a restart waiting"));
        want("A: no pause of " + wn + " while no restart of theirs was pending", worker.strayPauses == 0, "stray pauses " + worker.strayPauses);
        // F
        if (f != null) {
            final int fDirect = count(linesAfterF, wn + " restarted directly") - count(inA, wn + " restarted directly");
            want("F: a paused worker MineColonies did not restart was restarted directly and un-paused",
                    f.done && f.pauses == 1 && fDirect == 1,
                    "pauses " + f.pauses + ", held " + (f.firstPauseAt < 0 || f.clearedAt < 0 ? "?" : secs(f.clearedAt - f.firstPauseAt)) + " s before the flag cleared, "
                            + (f.clearedAt < 0 ? "flag never cleared" : fDirect == 1 ? "cleared by Errands' direct restart" : "cleared by MineColonies (the block did not hold)")
                            + ", Errands 'restarted directly' x" + fDirect + ", job AI kept waiting " + f.stalls + " time(s)");
        }
        // E
        if (e != null) {
            final List<String> inE = linesAfterE.subList(Math.min(linesAfterF.size(), linesAfterE.size()), linesAfterE.size());
            final int took = count(inE, wn + " was un-paused by a player");
            want("E: after the player un-paused a worker Errands held, Errands let go (no second pause)",
                    e.pauses == 1 && e.probeUnpaused && took == 1,
                    "pauses " + e.pauses + ", probe un-paused " + e.probeUnpaused + ", Errands 'un-paused by a player' x" + took
                            + ", paused when the probe closed E: " + e.pausedAtClose);
        }
        // B
        if (b != null) {
            final String hn = hungry.name;
            final int notes = count(lines, hn + " has a restart waiting but is");
            String why = "";
            for (final String l : lines) {
                if (l.contains(hn + " has a restart waiting but is")) {
                    why = l.substring(l.indexOf("waiting but is") + 15);
                }
            }
            boolean everAtWork = false;
            for (final String s : hungry.aiSeen.keySet()) {
                everAtWork |= s.equals("WORK") || s.equals("WORKING");
            }
            want("B: the citizen not at work was never paused by Errands", b.pauses == 0 && hungry.strayPauses == 0,
                    hn + " pauses " + b.pauses + ", citizen AI states seen " + hungry.aiSeen + (everAtWork ? " (WAS at work at times)" : ""));
            want("B: Errands posted the 'restart waiting' note once", notes == 1, "notes x" + notes + (why.isEmpty() ? "" : ", reason: '" + why + "'")
                    + ", still pending " + hungry.data.shouldRestart() + " after " + secs(now - b.scheduledAt) + " s");
        }
        boolean notAtWorkPause = false;
        int maxPerReq = 0;
        final StringBuilder per = new StringBuilder();
        for (final Req r : reqs) {
            notAtWorkPause |= r.pausedWhileNotAtWork;
            maxPerReq = Math.max(maxPerReq, r.pauses);
            per.append(r.label, 0, 1).append('=').append(r.pauses).append(' ');
        }
        want("nobody was paused while not at work", !notAtWorkPause, "");
        int observed = 0;
        for (final Req r : reqs) {
            if (r.who == worker) {
                observed += r.pauses;
            }
        }
        observed += worker.strayPauses;
        final int logged = count(lines, "[Restart] Paused " + wn + " ");
        final int loggedH = hungry == null ? 0 : count(lines, "[Restart] Paused " + hungry.name + " ");
        want("at most one pause per restart request (and Errands' 'Paused' lines match)", maxPerReq <= 1 && logged == observed && loggedH == (b == null ? 0 : b.pauses),
                "pauses per request: " + per.toString().trim() + "; Errands 'Paused " + wn + "' x" + logged + " vs " + observed
                        + " seen" + (hungry == null ? "" : "; 'Paused " + hungry.name + "' x" + loggedH));
        // D: checked again once Errands' ServerStoppingEvent handler has run
        dHeldAtStop = d != null && isPaused(worker.data) && d.pauses == 1 && worker.data.shouldRestart();
        LOGGER.info(T + "D: Errands holds {} paused for a restart at stop: {} (paused {}, restart pending {}, pauses {}) - stopping the server",
                wn, dHeldAtStop, isPaused(worker.data), worker.data.shouldRestart(), d == null ? -1 : d.pauses);
        server.halt(false);
    }

    private void onStopping(final ServerStoppingEvent ev) {
        if (resultLogged) {
            return;
        }
        try {
            if (stage < 9) {
                LOGGER.info(T + "server stopping before the probe finished (stage {})", stage);
                bad++;
            } else if (worker != null) {
                final boolean pausedNow = isPaused(worker.data);
                if (dHeldAtStop) {
                    want("D: at server stop Errands un-paused the worker it held for a restart (before the worlds save)", !pausedNow,
                            worker.name + " paused after Errands' ServerStoppingEvent handler: " + pausedNow);
                } else {
                    want("D: at server stop Errands un-paused the worker it held for a restart (before the worlds save)", false,
                            "not exercised - Errands was not holding " + worker.name + " paused when the server stopped (D pauses "
                                    + (d == null ? -1 : d.pauses) + ", paused now " + pausedNow + ")");
                }
                if (hungry != null) {
                    LOGGER.info(T + "at stop: {} paused {}", hungry.name, isPaused(hungry.data));
                }
            }
        } catch (final Throwable t) {
            LOGGER.info(T + "stopping check threw {}", t.toString());
            bad++;
        } finally {
            resultLogged = true;
            LOGGER.info(bad == 0 ? T + "RESULT PASS ({} checks)" : T + "RESULT FAIL {} of {} checks", bad == 0 ? checks : bad, checks);
        }
    }

    // ------------------------------------------------------------------ helpers

    private void want(final String what, final boolean ok, final String detail) {
        checks++;
        if (!ok) {
            bad++;
        }
        LOGGER.info(T + "CHECK {}: {}{}", what, ok ? "OK" : "FAIL", detail == null || detail.isEmpty() ? "" : " - " + detail);
    }

    /** Errands' own restart-helper lines from logs/latest.log, timestamp and level kept. */
    private static List<String> errandsLines() {
        final List<String> out = new ArrayList<>();
        try {
            final String all = new String(Files.readAllBytes(Path.of("logs", "latest.log")), StandardCharsets.UTF_8);
            for (final String l : all.split("\\R")) {
                if (l.contains("[colonist_errands") && l.contains("[Restart]")) {
                    final int ts = l.indexOf(']');
                    final int msg = l.indexOf("]: ");
                    final int lvl = l.indexOf('/', ts);
                    out.add((ts > 0 ? l.substring(1, ts) : "") + (lvl > 0 && lvl < msg ? " " + l.substring(lvl + 1, l.indexOf(']', lvl)) : "")
                            + " " + (msg > 0 ? l.substring(msg + 3) : l));
                }
            }
        } catch (final Throwable t) {
            out.add("(could not read logs/latest.log: " + t + ")");
        }
        return out;
    }

    private static int count(final List<String> lines, final String needle) {
        int n = 0;
        for (final String l : lines) {
            if (l.contains(needle)) {
                n++;
            }
        }
        return n;
    }

    private static String secs(final long ms) {
        return String.format(java.util.Locale.ROOT, "%.1f", ms / 1000.0);
    }

    private static boolean isPaused(final ICitizenData d) {
        return d instanceof CitizenData cd && cd.isPaused();
    }

    private static void setPaused(final ICitizenData d, final boolean p) {
        if (d instanceof CitizenData cd) {
            cd.setPaused(p);
        }
    }

    private static IState citizenAi(final AbstractEntityCitizen ent) {
        try {
            return ent instanceof EntityCitizen ec ? ec.getCitizenAI().getState() : null;
        } catch (final Throwable t) {
            return null;
        }
    }

    private static ITickingStateAI jobAiObject(final ICitizenData d) {
        try {
            final IJob<?> job = d.getJob();
            return job == null ? null : job.getWorkerAI();
        } catch (final Throwable t) {
            return null;
        }
    }

    private static IState jobAiState(final ICitizenData d) {
        try {
            final ITickingStateAI job = jobAiObject(d);
            return job == null ? null : job.getState();
        } catch (final Throwable t) {
            return null;
        }
    }

    private static boolean ticking(final AbstractEntityCitizen ent) {
        return ent != null && ent.isAlive() && ent.level() instanceof ServerLevel l && l.isPositionEntityTicking(ent.blockPosition());
    }

    private static boolean atWork(final ICitizenData d) {
        final AbstractEntityCitizen ent = d.getEntity().orElse(null);
        if (!ticking(ent)) {
            return false;
        }
        final IState s = citizenAi(ent);
        return s == CitizenAIState.WORK || s == CitizenAIState.WORKING;
    }

    /** restart flag, paused, entity state controller (what RestartNudge reads), citizen AI, job AI, saturation, ticking, position. */
    private static String describe(final ICitizenData d) {
        final AbstractEntityCitizen ent = d.getEntity().orElse(null);
        IState es = null;
        try {
            es = ent == null ? null : ent.getEntityStateController().getState();
        } catch (final Throwable ignored) {
        }
        final ITickingStateAI job = jobAiObject(d);
        IState js = null;
        try {
            js = job == null ? null : job.getState();
        } catch (final Throwable ignored) {
        }
        return "restart=" + d.shouldRestart() + " paused=" + isPaused(d) + " entityStateController=" + es
                + " citizenAI=" + (ent == null ? "no entity" : citizenAi(ent)) + " jobAI=" + js
                + " sat=" + String.format(java.util.Locale.ROOT, "%.1f", d.getSaturation())
                + " ticking=" + ticking(ent) + (ent == null ? "" : " at " + ent.blockPosition().toShortString());
    }
}
