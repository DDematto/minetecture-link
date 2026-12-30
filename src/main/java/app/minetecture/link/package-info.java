/**
 * Minetecture Link's core, the part that doesn't depend on the game client.
 *
 * <p>Code under {@code src/main} talks to the Minetecture website, keeps the
 * sign-in and settings on disk and models builds as plain Java objects. It never
 * touches the screen, the keyboard or the world. That boundary keeps this code
 * easy to test with JUnit and lets a NeoForge version reuse it later.
 *
 * <p>Everything that draws, listens to keys or reads the world lives under
 * {@code src/client}.
 */
package app.minetecture.link;
