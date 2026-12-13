package me.lovkar.errands;

/**
 * The decisions behind {@link RestartNudge}, kept free of Minecraft types so they can be
 * checked on a plain JVM ({@code tools/restarttest}). One {@link Entry} per citizen with a
 * restart waiting; {@link #step} is called about every two seconds with what the game says now.
 * <p>
 * 3.0.1 paused a worker, gave up after three minutes, un-paused them and - because it forgot
 * that it had given up - paused them again 20 seconds later, for ever. On the server a starving
 * builder sat in that loop for half an hour: MineColonies only runs a restart from inside the
 * worker's job AI, and a citizen who is off eating (or asleep, or far from every player) never
 * ticks that AI, so the pause could not do anything. The rules now:
 * <ul>
 *   <li>pause only a colonist who is at work, because only then can MineColonies use the pause;</li>
 *   <li>never pause the same restart twice: each restart request gets one pause at most;</li>
 *   <li>count the hold only while they are at work; if MineColonies still has not restarted them
 *       after {@link #HOLD_MS} of that (or after {@link #MAX_HOLD_MS} in all), run its restart
 *       steps ourselves - nobody stays parked because of us;</li>
 *   <li>the player wins: if they un-pause a worker we hold, we let go for good;</li>
 *   <li>a worker the player paused (the Restart button only works on a paused worker) is never
 *       un-paused by us, except by running the restart they asked for when MineColonies has not
 *       managed it after {@link #HOLD_MS} at work - MineColonies' own restart un-pauses them too;</li>
 *   <li>a restart that waits on a colonist who is not at work gets one line to the owner saying
 *       why, instead of a pause every few minutes.</li>
 * </ul>
 * MineColonies' restart un-pauses the worker itself ({@code AbstractBuilding.onRestart}), so a
 * restart that went through shows up here as "flag down, not paused".
 */
final class RestartPolicy {

    /** Give the player a moment first - they may pause the worker themselves. */
    static final long GRACE_MS = 20_000L;
    /** Time at work while paused after which MineColonies' own restart has clearly not run. */
    static final long HOLD_MS = 60_000L;
    /** How long a restart may wait on a colonist who is not at work before the owner hears why. */
    static final long WAIT_NOTE_MS = 120_000L;
    /** Longest we ever hold a worker paused, at work or not: after that we run the restart ourselves. */
    static final long MAX_HOLD_MS = 10 * 60_000L;
    /** Longest gap between two checks that still counts as time at work (lag spikes, a stalled server). */
    static final long MAX_STEP_MS = 10_000L;

    enum Action {
        /** Nothing to do now. */
        NONE,
        /** Pause the worker so MineColonies' restart can run. */
        PAUSE,
        /** The restart went through while we held them: tell the owner, un-pause if still paused. Drop the entry. */
        DONE,
        /** The restart is no longer pending and we hold nothing: drop the entry. */
        FORGET,
        /** The player un-paused a worker we held: hands off for the rest of this restart. */
        PLAYER_TOOK_OVER,
        /** Paused and at work, but MineColonies did not restart them: run its restart steps, then un-pause. */
        FORCE_RESTART,
        /** Tell the owner once why the restart is still waiting (the colonist is not at work). */
        NOTE_WAITING
    }

    static final class Entry {
        long pendingSince = -1L;
        long lastSeen;
        long heldAtWorkMs;
        long heldSince = -1L;
        long notAtWorkSince = -1L;
        /** Time at work while the player has them paused (MineColonies should restart them within seconds). */
        long parkedAtWorkMs;
        /** We paused them and have not handed them back yet. */
        boolean ours;
        /** This restart request has had its one pause (or the player took over): never pause it again. */
        boolean paused;
        /** Nothing more to do for this restart request. */
        boolean finished;
        /** The owner already heard why this restart is waiting. */
        boolean noted;
    }

    private RestartPolicy() {
    }

    /**
     * Map key for a citizen. Citizen ids repeat across colonies, and colony ids repeat across
     * dimensions (each dimension numbers its own colonies), so all three are part of it.
     */
    static String key(String dimension, int colonyId, int citizenId) {
        return dimension + "|" + colonyId + "|" + citizenId;
    }

    /**
     * @param e              the citizen's entry (create it the first time a restart is pending)
     * @param restartPending MineColonies' restart flag
     * @param paused         the citizen is paused right now (by us or the player)
     * @param atWork         the citizen's job AI is being ticked right now (master state WORK/WORKING
     *                       and the entity sits where the game runs it)
     * @param now            wall clock in ms
     */
    static Action step(Entry e, boolean restartPending, boolean paused, boolean atWork, long now) {
        if (!restartPending) {
            return e.ours ? Action.DONE : Action.FORGET;
        }
        if (e.pendingSince < 0) {
            e.pendingSince = now;
            e.lastSeen = now;
            return Action.NONE;
        }
        long dt = Math.max(0L, Math.min(now - e.lastSeen, MAX_STEP_MS));
        e.lastSeen = now;
        if (e.finished) {
            return Action.NONE;
        }
        if (e.ours) {
            if (!paused) {
                e.ours = false;
                e.finished = true;
                return Action.PLAYER_TOOK_OVER;
            }
            if (atWork) {
                e.heldAtWorkMs += dt;
            }
            if (e.heldAtWorkMs >= HOLD_MS || now - e.heldSince >= MAX_HOLD_MS) {
                e.ours = false;
                e.finished = true;
                return Action.FORCE_RESTART;
            }
            // Not at work (eating, asleep, nobody near): the pause costs them nothing, and the
            // moment they are back at work MineColonies restarts them. Keep holding.
            return Action.NONE;
        }
        if (paused) {
            // The player parked them, which is how the Restart button is meant to be used:
            // MineColonies restarts them within seconds once they are at work.
            if (atWork) {
                e.notAtWorkSince = -1L;
                e.parkedAtWorkMs += dt;
                if (e.parkedAtWorkMs >= HOLD_MS) {
                    e.finished = true;
                    return Action.FORCE_RESTART;
                }
                return Action.NONE;
            }
            return waitingNote(e, now);
        }
        if (now - e.pendingSince < GRACE_MS) {
            return Action.NONE;
        }
        if (!atWork) {
            return waitingNote(e, now);
        }
        e.notAtWorkSince = -1L;
        if (e.paused) {
            // One pause per restart request - this is what 3.0.1 got wrong.
            e.finished = true;
            return Action.NONE;
        }
        e.ours = true;
        e.paused = true;
        e.heldSince = now;
        return Action.PAUSE;
    }

    /** Not at work: after {@link #WAIT_NOTE_MS} of that, the owner hears once why the restart waits. */
    private static Action waitingNote(Entry e, long now) {
        if (e.notAtWorkSince < 0) {
            e.notAtWorkSince = now;
        }
        if (!e.noted && now - e.notAtWorkSince >= WAIT_NOTE_MS) {
            e.noted = true;
            return Action.NOTE_WAITING;
        }
        return Action.NONE;
    }
}
