/**
 * Linking a Minecraft install to a Minetecture account.
 *
 * <p>Uses the device-code sign-in (RFC 8628): the mod shows a short code, the
 * player opens minetecture.app/link in their browser, signs in there and types
 * the code. The mod never sees the password.
 *
 * <p>The tokens are stored once per computer, not per modpack, so ten modpacks
 * share one link:
 * <ul>
 *   <li>Windows: {@code %APPDATA%\Minetecture}</li>
 *   <li>macOS: {@code ~/Library/Application Support/Minetecture}</li>
 *   <li>Linux: {@code ~/.config/minetecture}</li>
 * </ul>
 */
package app.minetecture.link.auth;
