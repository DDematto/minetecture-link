package app.minetecture.link.client.screen;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.api.MinetectureApi.Activity;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.client.render.BuildMarkers;
import app.minetecture.link.ghost.ShownBuilds;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Which of the player's builds an agent is working on, or waiting on the player for,
 * so the menu can say so and placed builds change in the world as the agent works.
 *
 * <p>The site is asked when something happens: the menu opens, the player joins a
 * world with a website build placed in it, or comes back to the game window there
 * (often straight from asking the agent for something). It is asked on a timer only
 * while an agent works: every 10 seconds, then every 30 seconds for up to 5 minutes
 * after the last sign of work, because agents pause to think. An agent waiting on
 * the player doesn't count. With no website build placed and the menu closed,
 * nothing is asked.
 */
public final class ActivityWatch {

    private static final long WORKING_EVERY_MS = 10_000;
    private static final long PAUSED_EVERY_MS = 30_000;
    private static final long PAUSED_FOR_MS = 5 * 60_000;

    private static Map<String, Activity> active = Map.of();
    private static boolean asking;
    private static long askedAt;
    /** When an agent was last seen working, or 0. */
    private static long workedAt;
    private static boolean working;
    private static boolean focused = true;
    /** After a failed ask, nothing more until then, menu or not. */
    private static long quietUntil;

    private ActivityWatch() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(ActivityWatch::tick);
    }

    private static void tick(Minecraft client) {
        boolean wasFocused = focused;
        focused = client.isWindowActive();
        if (client.level == null || !watching(client)) return;
        long now = System.currentTimeMillis(), since = now - askedAt;
        boolean back = focused && !wasFocused;
        boolean due = working ? since > WORKING_EVERY_MS : now - workedAt < PAUSED_FOR_MS && since > PAUSED_EVERY_MS;
        if (back) refresh();
        else if (due) ask();
    }

    /** Whether an answer would show anywhere: a website build is placed here, or the menu is open. */
    private static boolean watching(Minecraft client) {
        if (client.gui.screen() instanceof MinetectureScreen) return true;
        for (ShownBuilds.Placed p : ShownBuilds.placed()) if (p.siteId() != null && p.on()) return true;
        return false;
    }

    /** Asks for the build list and the activity, unless both were asked in the last few seconds. */
    public static void refresh() {
        Library.refreshIfOlder(5_000); // Picks up builds saved on the site since, and updates placed ones.
        if (System.currentTimeMillis() - askedAt > 3_000) ask();
    }

    /** Forgets everything, when the player unlinks. */
    static void forget() {
        active = Map.of();
        working = false;
        workedAt = 0;
        BuildMarkers.forget();
    }

    /** What the agent is doing on this build, or null when nothing. */
    public static Activity of(String buildId) {
        return buildId == null ? null : active.get(buildId);
    }

    private static void ask() {
        if (asking || !TokenStore.isLinked() || System.currentTimeMillis() < quietUntil) return;
        asking = true;
        askedAt = System.currentTimeMillis();
        CompletableFuture.completedFuture(null)
                .thenCompose(ignored -> TokenStore.accessToken())
                .thenCompose(token -> token.map(MinetectureApi::activity)
                        .orElseGet(() -> CompletableFuture.completedFuture(List.of())))
                .whenComplete((list, error) -> Minecraft.getInstance().execute(() -> {
                    asking = false;
                    if (error != null) {
                        MinetectureLink.LOGGER.debug("Couldn't read agent activity", error);
                        quietUntil = System.currentTimeMillis() + 30_000; // Offline or failing: back off.
                        working = false; // Not known now, so asking still ends 5 minutes after the last work seen.
                        return; // The menu keeps showing the last answer.
                    }
                    if (!TokenStore.isLinked()) return; // Unlinked while it was asked.
                    take(list);
                }));
    }

    private static void take(List<Activity> list) {
        Map<String, Activity> before = active;
        Map<String, Activity> next = new HashMap<>();
        for (Activity a : list) next.put(a.id(), a);
        active = next;
        working = list.stream().anyMatch(a -> !a.needsYou());
        if (working) workedAt = System.currentTimeMillis();
        // The answer itself says which state each busy build is in. Only a build that is
        // new here, was saved, or went quiet needs the whole list, for its card and its end state.
        boolean changed = false;
        for (Activity a : before.values()) {
            Activity now = next.get(a.id());
            if (now == null || !now.versionId().equals(a.versionId())) changed = true;
        }
        for (Activity a : next.values()) if (!before.containsKey(a.id())) changed = true;
        if (changed) Library.refreshIfOlder(2_000);
        for (Activity a : next.values()) {
            Library.sync(a.id(), a.versionId(), a.copyRev());
            BuildMarkers.sync(a.id(), a.markersRev());
        }
    }
}
