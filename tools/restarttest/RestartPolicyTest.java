package me.lovkar.errands;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongPredicate;

/**
 * Plain-JVM check of {@link RestartPolicy}, the decisions of the restart helper. Simulates the
 * helper's two-second checks against scripted colonists and counts what it does.
 * <pre>
 *   javac -d tools/restarttest/build -cp build tools/restarttest/RestartPolicyTest.java
 *   java -cp "build;tools/restarttest/build" me.lovkar.errands.RestartPolicyTest
 * </pre>
 * Prints "CHECK ...: OK|FAIL" lines and "RESULT ok" / "RESULT FAILED n".
 */
public final class RestartPolicyTest {

    private static int bad;

    /** One simulated colonist and what the helper did to them. */
    static final class Sim {
        RestartPolicy.Entry entry = new RestartPolicy.Entry();
        boolean flag;
        boolean paused;
        /** Our direct restart clears the flag (true in the game unless it throws). */
        boolean forceClears;
        final List<String> log = new ArrayList<>();
        int pauses, unpauses, forces, notes, tookOver, dones;
        long firstPauseAt = -1, forceAt = -1, noteAt = -1;

        /** One check at time t. atWork and mcRestartsWhenPausedAtWork describe the colonist right now. */
        void check(long t, boolean atWork, boolean mcRestartsWhenPausedAtWork) {
            // MineColonies' own restart: needs the flag, the pause and the job AI running (at work).
            // AbstractBuilding.onRestart un-pauses the worker in the same step.
            if (flag && paused && atWork && mcRestartsWhenPausedAtWork) {
                flag = false;
                paused = false;
            }
            if (!flag && entry.pendingSince < 0 && !entry.ours) {
                return; // the helper keeps no entry for citizens without a restart
            }
            RestartPolicy.Action a = RestartPolicy.step(entry, flag, paused, atWork, t);
            switch (a) {
                case PAUSE -> {
                    paused = true;
                    pauses++;
                    if (firstPauseAt < 0) firstPauseAt = t;
                }
                case DONE -> {
                    if (paused) {
                        paused = false;
                        unpauses++;
                    }
                    dones++;
                    entry = new RestartPolicy.Entry();
                }
                case FORGET -> entry = new RestartPolicy.Entry();
                case PLAYER_TOOK_OVER -> tookOver++;
                case FORCE_RESTART -> {
                    forces++;
                    if (forceAt < 0) forceAt = t;
                    if (forceClears) flag = false;
                    paused = false;
                    unpauses++;
                }
                case NOTE_WAITING -> {
                    notes++;
                    if (noteAt < 0) noteAt = t;
                }
                default -> {
                }
            }
            if (a != RestartPolicy.Action.NONE) {
                log.add(t / 1000 + "s " + a);
            }
        }

        void run(long from, long to, LongPredicate atWork, LongPredicate mcRestarts) {
            for (long t = from; t <= to; t += 2000) {
                check(t, atWork.test(t), mcRestarts.test(t));
            }
        }
    }

    private static void want(String what, boolean ok, Sim s) {
        System.out.println("[restarttest] CHECK " + what + ": " + (ok ? "OK" : "FAIL " + s.log));
        if (!ok) {
            bad++;
        }
    }

    private static final long MIN = 60_000L;

    public static void main(String[] args) {
        // 1. The server case: a starving builder with a restart waiting, not at work for 30 minutes,
        //    then fed; MineColonies restarts them as soon as they are paused at work.
        Sim s = new Sim();
        s.flag = true;
        s.run(0, 30 * MIN, t -> false, t -> true);
        want("starving: never paused while not at work", s.pauses == 0, s);
        want("starving: owner told once why it waits", s.notes == 1, s);
        want("starving: told after grace + 2 minutes", s.noteAt >= RestartPolicy.GRACE_MS + RestartPolicy.WAIT_NOTE_MS - 2000
                && s.noteAt <= RestartPolicy.GRACE_MS + RestartPolicy.WAIT_NOTE_MS + 4000, s);
        s.run(30 * MIN + 2000, 32 * MIN, t -> true, t -> true);
        want("fed: paused exactly once", s.pauses == 1, s);
        want("fed: restart done (MineColonies un-paused them), owner told once", s.dones == 1 && !s.paused && !s.flag, s);
        want("fed: no direct restart needed", s.forces == 0, s);

        // 2. The 3.0.1 loop: at work for an hour, MineColonies never restarts them (another AI event
        //    keeps winning) and our direct restart does not clear the flag either.
        s = new Sim();
        s.flag = true;
        s.run(0, 60 * MIN, t -> true, t -> false);
        want("stuck: one pause in an hour (3.0.1 paused every 2-3 minutes)", s.pauses == 1, s);
        want("stuck: one direct restart", s.forces == 1, s);
        want("stuck: direct restart after a minute at work paused",
                s.forceAt - s.firstPauseAt >= RestartPolicy.HOLD_MS && s.forceAt - s.firstPauseAt <= RestartPolicy.HOLD_MS + 4000, s);
        want("stuck: not left paused", !s.paused, s);
        want("stuck: nothing more said after giving up", s.notes == 0 && s.log.size() == 2, s);

        // 3. Grace: the player gets 20 seconds to pause them himself.
        s = new Sim();
        s.flag = true;
        s.run(0, 2 * MIN, t -> true, t -> true);
        want("grace: first pause not before 20 s", s.firstPauseAt >= RestartPolicy.GRACE_MS, s);
        want("grace: restart done within the grace check", s.dones == 1 && s.pauses == 1, s);

        // 4. The flag clears on its own before we act: we do nothing.
        s = new Sim();
        s.flag = true;
        s.run(0, 10_000, t -> true, t -> false);
        s.flag = false;
        s.run(12_000, 5 * MIN, t -> true, t -> false);
        want("cleared early: never paused or told", s.pauses == 0 && s.notes == 0 && s.unpauses == 0, s);

        // 5. The player parked them (the Restart button only works on a paused worker) and they are not
        //    at work for 30 minutes: we never touch them, the owner hears once why it waits.
        s = new Sim();
        s.flag = true;
        s.paused = true;
        s.run(0, 30 * MIN, t -> false, t -> false);
        want("player pause, away: never paused or un-paused", s.pauses == 0 && s.unpauses == 0 && s.paused, s);
        want("player pause, away: owner told once after 2 minutes", s.notes == 1
                && s.noteAt >= RestartPolicy.WAIT_NOTE_MS && s.noteAt <= RestartPolicy.WAIT_NOTE_MS + 4000, s);
        // ... then fed and back at work: MineColonies restarts and un-pauses them, we stay out of it.
        s.run(30 * MIN + 2000, 31 * MIN, t -> true, t -> true);
        want("player pause, fed: MineColonies restarted them, we did nothing", !s.flag && !s.paused
                && s.pauses == 0 && s.forces == 0 && s.dones == 0 && s.notes == 1, s);

        // 6. The player un-pauses a worker we hold: we let go for good.
        s = new Sim();
        s.flag = true;
        s.run(0, 30_000, t -> true, t -> false);
        boolean heldBefore = s.paused && s.entry.ours;
        s.paused = false; // the player presses Resume
        s.run(32_000, 40 * MIN, t -> true, t -> false);
        want("player resume: we held them before", heldBefore, s);
        want("player resume: we let go and never pause again", s.tookOver == 1 && s.pauses == 1 && !s.paused && s.forces == 0, s);

        // 7. Paused at work, then off eating for 20 minutes: the hold counts only time at work,
        //    and after 10 minutes in all we run the restart ourselves instead of parking them longer.
        s = new Sim();
        s.flag = true;
        s.run(0, 40_000, t -> true, t -> false);       // paused at ~20 s, 20 s at work
        s.run(42_000, 30 * MIN, t -> false, t -> false); // off eating
        long held = s.forceAt - s.firstPauseAt;
        want("away: direct restart after 10 minutes held in all",
                s.forces == 1 && held >= RestartPolicy.MAX_HOLD_MS && held <= RestartPolicy.MAX_HOLD_MS + 4000, s);
        want("away: one pause, not left paused", s.pauses == 1 && !s.paused, s);

        // 8. Paused, away eating, back at work: MineColonies restarts them the moment they are back.
        s = new Sim();
        s.flag = true;
        s.run(0, 30_000, t -> true, t -> false);
        s.run(32_000, 4 * MIN, t -> false, t -> true);
        s.run(4 * MIN + 2000, 5 * MIN, t -> true, t -> true);
        want("back at work: restarted by MineColonies, one pause, no direct restart",
                s.dones == 1 && s.pauses == 1 && s.forces == 0 && !s.paused, s);

        // 9. On and off work: only the time at work counts toward the minute.
        s = new Sim();
        s.flag = true;
        s.run(0, 50_000, t -> true, t -> false);                    // paused ~20 s, ~30 s at work
        s.run(52_000, 3 * MIN, t -> false, t -> false);             // 2 minutes away
        want("on/off: no direct restart while the minute at work is not full", s.forces == 0 && s.paused, s);
        s.run(3 * MIN + 2000, 5 * MIN, t -> true, t -> false);      // back at work
        want("on/off: direct restart once a full minute at work is reached",
                s.forces == 1 && s.entry.heldAtWorkMs >= RestartPolicy.HOLD_MS && s.forceAt < 4 * MIN, s);

        // 10. A stalled server: one 5-minute gap between two checks counts as at most 10 s at work.
        RestartPolicy.Entry e = new RestartPolicy.Entry();
        RestartPolicy.step(e, true, false, true, 0);
        RestartPolicy.step(e, true, false, true, 22_000);            // PAUSE
        RestartPolicy.step(e, true, true, true, 22_000 + 5 * MIN);  // one long gap
        boolean noForce = e.ours && e.heldAtWorkMs <= RestartPolicy.MAX_STEP_MS;
        System.out.println("[restarttest] CHECK lag: a long gap counts as at most 10 s: " + (noForce ? "OK" : "FAIL held=" + e.heldAtWorkMs));
        if (!noForce) bad++;

        // 11. Citizen ids repeat across colonies, colony ids across dimensions: the keys must not.
        String ow = "minecraft:overworld";
        boolean keys = !RestartPolicy.key(ow, 1, 72).equals(RestartPolicy.key(ow, 2, 72))
                && !RestartPolicy.key(ow, 1, 72).equals(RestartPolicy.key(ow, 72, 1))
                && !RestartPolicy.key(ow, 1, 23).equals(RestartPolicy.key(ow, 12, 3))
                && !RestartPolicy.key(ow, 1, 72).equals(RestartPolicy.key("minecraft:the_nether", 1, 72));
        System.out.println("[restarttest] CHECK keys: dimension, colony and citizen all in the key: " + (keys ? "OK" : "FAIL"));
        if (!keys) bad++;

        // 12. The player parked them at work, but MineColonies never runs the restart (a long error
        //     back-off): after a minute at work we run it for them, once.
        s = new Sim();
        s.flag = true;
        s.paused = true;
        s.forceClears = true;
        s.run(0, 10 * MIN, t -> true, t -> false);
        want("player pause, stuck at work: one direct restart after a minute, then quiet",
                s.forces == 1 && s.forceAt >= RestartPolicy.HOLD_MS && s.forceAt <= RestartPolicy.HOLD_MS + 4000
                        && !s.flag && !s.paused && s.pauses == 0 && s.notes == 0 && s.log.size() == 2, s);

        // 13. Our direct restart works: the flag is down afterwards and nothing more happens.
        s = new Sim();
        s.flag = true;
        s.forceClears = true;
        s.run(0, 10 * MIN, t -> true, t -> false);
        want("direct restart clears the flag: one pause, one restart, no done line on top",
                s.pauses == 1 && s.forces == 1 && s.dones == 0 && !s.flag && !s.paused, s);

        System.out.println(bad == 0 ? "[restarttest] RESULT ok" : "[restarttest] RESULT FAILED " + bad);
        System.exit(bad == 0 ? 0 : 1);
    }
}
