/**
 * Builds as plain data: a region's position and size, and its blocks.
 *
 * <p>Positions are never shifted. A region's position on the website is the
 * position the mod uses, and the mod only adds the player's pin offset when it
 * draws or places blocks.
 *
 * <p>Downloaded files are untrusted: check size and depth before allocating
 * anything.
 */
package app.minetecture.link.schematic;
