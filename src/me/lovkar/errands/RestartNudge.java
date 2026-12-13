package me.lovkar.errands;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.jobs.IJob;
import com.minecolonies.api.entity.ai.ITickingStateAI;
import com.minecolonies.api.entity.ai.statemachine.states.CitizenAIState;
import com.minecolonies.api.entity.ai.statemachine.states.IState;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lovkar: "Prudence is stuck again - she is not eating, not building and not
 * walking. She has a restart scheduled but it takes forever."
 * <p>
 * It is not slow. It is waiting for something that never happens:
 * <pre>
 *   // AbstractEntityAIBasic
 *   private boolean shouldRestart() {
 *       return worker.getCitizenData().shouldRestart() &amp;&amp; this.isPaused();
 *   }
 *   // CitizenData
 *   public void scheduleRestart(ServerPlayer p) { originPlayerRestart = p; restartScheduled = true; }
 * </pre>
 * The Restart button only raises a flag. The restart itself is a STATE_BLOCKING
 * event of the worker's job AI that fires only while the worker is ALSO PAUSED - so a
 * restart on its own sits there indefinitely. Pausing the worker for a moment is what
 * actually performs it, which is why pause-then-unpause has always "fixed" stuck colonists.
 * <p>
 * So we finish the job the player already asked for: a restart that has been pending for
 * a while gets one pause, and once MineColonies has run it the worker is back at work
 * (its restart un-pauses them). The job AI only ticks while the colonist is at work, so we
 * pause only then; if MineColonies still does not restart them (an earlier event of its AI
 * keeps winning), we run the same restart steps its AI would run. A worker the player parked
 * stays parked unless we run the restart they asked for. The decisions live in
 * {@link RestartPolicy}; this class reads the game and carries them out.
 */
public final class RestartNudge {

    private RestartNudge() {
    }

    /** (dimension, colony id, citizen id) -> state of that citizen's pending restart. */
    private static final Map<String, RestartPolicy.Entry> ENTRIES = new ConcurrentHashMap<>();
    /** An entry whose citizen we have not seen for this long (dead, moved out) is dropped. */
    private static final long FORGET_UNSEEN_MS = 10 * 60_000L;
    /** Workers we hold paused, written next to the world so a crash cannot leave them paused for good. */
    private static final String HELD_FILE = "colonist_errands_restart_held.txt";
    /** Give up looking for the colonies of a held list after this many ticks (5 minutes). */
    private static final int RECOVER_UNTIL_TICK = 6000;

    private static final int RESTARTED = 0;
    private static final int NO_WORKPLACE = 1;
    private static final int FAILED = 2;

    private static volatile boolean warned;
    private static volatile boolean heldDirty;
    private static volatile boolean recovered;

    public static void tick(MinecraftServer server) {
        if (server.getTickCount() % 40 != 0) {
            return;
        }
        if (!recovered) {
            recoverHeld(server);
        }
        long now = System.currentTimeMillis();
        try {
            for (IColony colony : IColonyManager.getInstance().getAllColonies()) {
                String dim = dimension(colony);
                for (ICitizenData data : colony.getCitizenManager().getCitizens()) {
                    try {
                        step(server, colony, dim, data, now);
                    } catch (Throwable t) {
                        warnOnce(t);
                    }
                }
            }
            if (!ENTRIES.isEmpty() && ENTRIES.values().removeIf(e -> now - e.lastSeen > FORGET_UNSEEN_MS)) {
                heldDirty = true;
            }
        } catch (Throwable t) {
            warnOnce(t);
        }
        if (heldDirty && recovered) {
            // Not before the list of the last run has been handled: it would be overwritten.
            saveHeld(server);
        }
    }

    private static void step(MinecraftServer server, IColony colony, String dim, ICitizenData data, long now) {
        String key = RestartPolicy.key(dim, colony.getID(), data.getId());
        boolean pending = data.shouldRestart();
        RestartPolicy.Entry e = ENTRIES.get(key);
        if (e == null) {
            if (!pending) {
                return;
            }
            e = new RestartPolicy.Entry();
            ENTRIES.put(key, e);
        }
        boolean paused = isPaused(data);
        AbstractEntityCitizen entity = loadedEntity(data);
        boolean atWork = entity != null && isAtWork(entity);
        String name = data.getName();
        switch (RestartPolicy.step(e, pending, paused, atWork, now)) {
            case PAUSE -> {
                if (setPaused(data, true)) {
                    heldDirty = true;
                    ColonyChat.tell(server, colony, "[Restart] " + name + " had a restart waiting. MineColonies "
                            + "only performs a restart while the worker is PAUSED, so a scheduled restart "
                            + "on its own waits forever - pausing them for a moment now to let it through.");
                    ColonistErrands.LOGGER.info("[Restart] Paused {} to let their scheduled restart run", name);
                } else {
                    e.ours = false;
                    e.finished = true;
                    ColonistErrands.LOGGER.warn("[Restart] Could not pause {} - leaving their restart alone", name);
                }
            }
            case DONE -> {
                ENTRIES.remove(key);
                heldDirty = true;
                if (isPaused(data)) {
                    setPaused(data, false);
                }
                ColonyChat.tell(server, colony, "[Restart] " + name + " has been restarted and is back at work.");
                ColonistErrands.LOGGER.info("[Restart] {} restarted, un-paused", name);
            }
            case FORGET -> ENTRIES.remove(key);
            case PLAYER_TOOK_OVER -> {
                heldDirty = true;
                ColonistErrands.LOGGER.info("[Restart] {} was un-paused by a player - leaving their restart to them", name);
            }
            case FORCE_RESTART -> {
                heldDirty = true;
                boolean wePaused = e.paused;
                int result = forceRestart(data);
                if ((result == RESTARTED || wePaused) && isPaused(data)) {
                    setPaused(data, false);
                }
                if (result == RESTARTED) {
                    ColonyChat.tell(server, colony, "[Restart] " + name + " did not restart by themselves even "
                            + "while paused at work, so I ran MineColonies' restart for them. They are back at work.");
                    ColonistErrands.LOGGER.info("[Restart] {} restarted directly after the pause did not do it", name);
                } else if (result == NO_WORKPLACE) {
                    ColonyChat.tell(server, colony, "[Restart] " + name + " no longer has a workplace, so there "
                            + "is nothing to restart. I cleared their waiting restart.");
                    ColonistErrands.LOGGER.info("[Restart] {} has no workplace any more - cleared the restart", name);
                } else {
                    ColonyChat.tell(server, colony, "[Restart] " + name + " would not restart even while paused, "
                            + "and running the restart directly did not work either. "
                            + (wePaused ? "I have un-paused them and will not try again. " : "")
                            + "A server restart clears a stuck restart.");
                    ColonistErrands.LOGGER.warn("[Restart] {} did not restart while paused, direct restart failed too", name);
                }
            }
            case NOTE_WAITING -> {
                String why = whyNotAtWork(data, entity);
                ColonyChat.tell(server, colony, "[Restart] " + name + " has a restart waiting, but they are "
                        + why + " right now. It goes through on its own once they are back at work.");
                ColonistErrands.LOGGER.info("[Restart] {} has a restart waiting but is {}", name, why);
            }
            default -> {
            }
        }
    }

    private static String dimension(IColony colony) {
        try {
            return colony.getDimension().location().toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** The citizen's entity, if it exists and sits where the game actually runs it. */
    private static AbstractEntityCitizen loadedEntity(ICitizenData data) {
        try {
            AbstractEntityCitizen entity = data.getEntity().orElse(null);
            if (entity == null || !entity.isAlive()) {
                return null;
            }
            if (entity.level() instanceof ServerLevel level && !level.isPositionEntityTicking(entity.blockPosition())) {
                return null;
            }
            return entity;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * The citizen's master AI state (work, sleep, eat, ...). Not {@code getEntityStateController()}:
     * that is the entity's life cycle (INIT, ACTIVE_SERVER, ...), which 3.0.2's first build read by
     * mistake, so it never saw anybody at work.
     */
    private static IState aiState(AbstractEntityCitizen entity) {
        try {
            if (entity instanceof com.minecolonies.core.entity.citizen.EntityCitizen citizen) {
                return citizen.getCitizenAI().getState();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Master state WORK/WORKING: the only states in which MineColonies ticks the job AI that performs a restart. */
    private static boolean isAtWork(AbstractEntityCitizen entity) {
        IState st = aiState(entity);
        return st == CitizenAIState.WORK || st == CitizenAIState.WORKING;
    }

    /** The enum an AI state belongs to: eating, sleeping and sickness run in states of their own task. */
    private static String stateKind(IState st) {
        if (st == null) {
            return "";
        }
        return st instanceof Enum<?> en ? en.getDeclaringClass().getName() : st.getClass().getName();
    }

    private static String whyNotAtWork(ICitizenData data, AbstractEntityCitizen entity) {
        if (entity == null) {
            return "not loaded (no player is near enough for the game to run them)";
        }
        IState st = aiState(entity);
        String kind = stateKind(st);
        boolean hungry = false;
        try {
            hungry = data.getSaturation() <= 2.5D;
        } catch (Throwable ignored) {
        }
        boolean asleep = false;
        try {
            asleep = data.isAsleep() || entity.isSleeping();
        } catch (Throwable ignored) {
        }
        if (st == CitizenAIState.SLEEP || asleep || kind.contains("Sleep")) {
            return "asleep";
        }
        if (st == CitizenAIState.SICK || kind.contains("Sick")) {
            return "sick";
        }
        if (st == CitizenAIState.MOURN || kind.contains("Mourn")) {
            return "mourning";
        }
        if (st == CitizenAIState.EATING || kind.contains("Eat")) {
            return hungry ? "too hungry to work (they are looking for food first)" : "having a meal";
        }
        if (hungry) {
            return "too hungry to work (they look for food first)";
        }
        if (st == CitizenAIState.IDLE) {
            return "off work for now (rain, the night or nothing to do)";
        }
        return "not at work";
    }

    /**
     * The steps MineColonies' own {@code AbstractEntityAIBasic.restart()} takes:
     * {@code building.onCleanUp}, {@code building.onRestart} (which un-pauses the worker),
     * {@code setDelay(20)}, {@code restartDone}, and the job AI back to its first state.
     * Runs on the server thread between ticks.
     */
    private static int forceRestart(ICitizenData data) {
        try {
            IBuilding building = data.getWorkBuilding();
            if (building == null) {
                data.restartDone();
                return NO_WORKPLACE;
            }
            building.onCleanUp(data);
            building.onRestart(data);
            data.restartDone();
            try {
                IJob<?> job = data.getJob();
                ITickingStateAI ai = job == null ? null : job.getWorkerAI();
                if (ai != null) {
                    ai.resetAI();
                    // Also ends an error back-off (a long delay) that may be what kept the restart from running.
                    if (ai instanceof com.minecolonies.core.entity.ai.workers.AbstractEntityAIBasic<?, ?> basic) {
                        basic.setDelay(20);
                    }
                }
            } catch (Throwable ignored) {
            }
            return data.shouldRestart() ? FAILED : RESTARTED;
        } catch (Throwable t) {
            ColonistErrands.LOGGER.warn("[Restart] direct restart of {} failed", data.getName(), t);
            return FAILED;
        }
    }

    /** {@code setPaused} lives on the implementation, not on ICitizenData. */
    private static boolean setPaused(ICitizenData data, boolean paused) {
        try {
            if (data instanceof com.minecolonies.core.colony.CitizenData cd) {
                cd.setPaused(paused);
                data.markDirty(0);
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Method m = data.getClass().getMethod("setPaused", boolean.class);
            m.invoke(data, paused);
            data.markDirty(0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isPaused(ICitizenData data) {
        try {
            if (data instanceof com.minecolonies.core.colony.CitizenData cd) {
                return cd.isPaused();
            }
            java.lang.reflect.Method m = data.getClass().getMethod("isPaused");
            return Boolean.TRUE.equals(m.invoke(data));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void warnOnce(Throwable t) {
        if (!warned) {
            warned = true;
            ColonistErrands.LOGGER.warn("[Restart] restart helper hit a problem (logged once)", t);
        }
    }

    private static Path heldFile(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve(HELD_FILE);
    }

    /** Writes the workers we hold paused (or removes the file when we hold nobody). */
    private static void saveHeld(MinecraftServer server) {
        heldDirty = false;
        try {
            List<String> keys = new ArrayList<>();
            for (Map.Entry<String, RestartPolicy.Entry> me : ENTRIES.entrySet()) {
                if (me.getValue().ours) {
                    keys.add(me.getKey());
                }
            }
            Path file = heldFile(server);
            if (keys.isEmpty()) {
                Files.deleteIfExists(file);
            } else {
                Files.write(file, keys);
            }
        } catch (Throwable t) {
            warnOnce(t);
        }
    }

    /**
     * After a crash or a killed server the stop hook below never ran, but the world was saved
     * with our pause in it, and MineColonies does not save the restart flag. Hand those workers
     * back: still paused and no restart waiting means nobody else wants them parked.
     */
    private static void recoverHeld(MinecraftServer server) {
        try {
            Path file = heldFile(server);
            if (!Files.exists(file)) {
                recovered = true;
                return;
            }
            Set<String> held = new HashSet<>();
            for (String line : Files.readAllLines(file)) {
                if (!line.isBlank()) {
                    held.add(line.trim());
                }
            }
            boolean anyColony = false;
            for (IColony colony : IColonyManager.getInstance().getAllColonies()) {
                anyColony = true;
                String dim = dimension(colony);
                for (ICitizenData data : colony.getCitizenManager().getCitizens()) {
                    try {
                        if (held.contains(RestartPolicy.key(dim, colony.getID(), data.getId()))
                                && isPaused(data) && !data.shouldRestart() && !ENTRIES.containsKey(
                                RestartPolicy.key(dim, colony.getID(), data.getId()))) {
                            setPaused(data, false);
                            ColonistErrands.LOGGER.info("[Restart] Un-paused {} - held for a restart when the server last stopped",
                                    data.getName());
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (anyColony || server.getTickCount() >= RECOVER_UNTIL_TICK) {
                recovered = true;
                heldDirty = true; // rewrite from what we hold now (usually: remove the file)
            }
        } catch (Throwable t) {
            recovered = true;
            warnOnce(t);
        }
    }

    /**
     * Server stopping, before the worlds are saved: hand back every worker we still hold.
     * MineColonies saves "paused" with the citizen but not the restart flag, so a worker
     * we paused would otherwise wake up after the restart paused for good, with nobody
     * left who knows it was us.
     */
    public static void releaseAll(MinecraftServer server) {
        if (!ENTRIES.isEmpty()) {
            try {
                for (IColony colony : IColonyManager.getInstance().getAllColonies()) {
                    String dim = dimension(colony);
                    for (ICitizenData data : colony.getCitizenManager().getCitizens()) {
                        try {
                            RestartPolicy.Entry e = ENTRIES.get(RestartPolicy.key(dim, colony.getID(), data.getId()));
                            if (e != null && e.ours && isPaused(data)) {
                                setPaused(data, false);
                                ColonistErrands.LOGGER.info("[Restart] Server stopping - un-paused {}", data.getName());
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable t) {
                warnOnce(t);
            }
            ENTRIES.clear();
        }
        if (recovered) {
            saveHeld(server);
        }
    }

    public static void clearAll() {
        ENTRIES.clear();
        warned = false;
        heldDirty = false;
        recovered = false;
    }
}
