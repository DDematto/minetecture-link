/**
 * Drawing ghost blocks, the selection box and plan markers in the world.
 *
 * <p>Ghosts are built into vertex buffers once per chunk section and only
 * rebuilt when that section changes, so huge builds stay fast.
 */
package app.minetecture.link.client.render;
