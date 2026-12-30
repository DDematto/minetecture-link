package app.minetecture.link.ghost;

import app.minetecture.link.schematic.Schematic;

/**
 * A build that is being shown as ghost blocks, and where it sits in the world.
 *
 * <p>The pin is the world position of the build's corner (its 0, 0, 0). A block
 * at x, y, z inside a region lands at pin + region position + (x, y, z). The
 * build's own coordinates never change; only the pin does.
 *
 * @param schematic the build's blocks
 * @param pinX      world x of the build's corner
 * @param pinY      world y of the build's corner
 * @param pinZ      world z of the build's corner
 */
public record ShownBuild(Schematic schematic, int pinX, int pinY, int pinZ) {
}
