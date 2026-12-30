/**
 * The HTTPS client for the Minetecture website.
 *
 * <p>One class sends every request, so there is one place to read to see exactly
 * what the mod sends and receives. Requests run off the game thread with
 * {@code java.net.http.HttpClient} and {@code CompletableFuture}, and results go back
 * to the game thread with {@code Minecraft.getInstance().execute(...)}.
 *
 * <p>The mod only makes a request when something happens: the world loads, the
 * menu opens, the player presses Refresh, or a shown build is still being worked
 * on (once a minute, stopping when it's done). There is no websocket and no
 * background polling.
 *
 * <p>Endpoints, from the plan:
 * <ul>
 *   <li>{@code GET /api/mod/status?builds=...}: which builds changed and whether the agent is working</li>
 *   <li>{@code GET /api/schematics/:id/copy?version=&rev=}: download a build, or 204 when it hasn't changed</li>
 *   <li>{@code GET /api/schematics/:id/runs?after=...}: the build's history</li>
 * </ul>
 */
package app.minetecture.link.api;
