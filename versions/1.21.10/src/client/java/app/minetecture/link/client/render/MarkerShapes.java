package app.minetecture.link.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.debug.DebugRenderer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * The lines and names that BuildMarkers asks for each tick, drawn every frame until the next.
 * Minecraft has this built in since 1.21.11, as Gizmos.
 */
final class MarkerShapes {

    private record Line(Vec3 a, Vec3 b, int color) {
    }

    private record Name(String text, Vec3 at, int color, float scale) {
    }

    private static final List<Line> LINES = new ArrayList<>();
    private static final List<Name> NAMES = new ArrayList<>();

    private MarkerShapes() {
    }

    static void register() {
        WorldRenderEvents.BEFORE_DEBUG_RENDER.register(context -> draw(context.matrices(), context.consumers()));
    }

    static void clear() {
        LINES.clear();
        NAMES.clear();
    }

    static void line(Vec3 a, Vec3 b, int color) {
        LINES.add(new Line(a, b, color));
    }

    static void box(AABB box, int color) {
        double[] x = {box.minX, box.maxX}, y = {box.minY, box.maxY}, z = {box.minZ, box.maxZ};
        for (int i = 0; i < 2; i++) {
            for (int j = 0; j < 2; j++) {
                line(new Vec3(x[0], y[i], z[j]), new Vec3(x[1], y[i], z[j]), color);
                line(new Vec3(x[i], y[0], z[j]), new Vec3(x[i], y[1], z[j]), color);
                line(new Vec3(x[i], y[j], z[0]), new Vec3(x[i], y[j], z[1]), color);
            }
        }
    }

    /** A name that always faces the camera and shows through blocks. */
    static void name(String text, Vec3 at, int color, float scale) {
        NAMES.add(new Name(text, at, color, scale / 16));
    }

    private static void draw(PoseStack matrices, MultiBufferSource buffers) {
        if (LINES.isEmpty() && NAMES.isEmpty()) return;
        Vec3 camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        PoseStack.Pose pose = matrices.last();
        VertexConsumer out = buffers.getBuffer(RenderType.lines());
        for (Line line : LINES) {
            Vec3 a = line.a.subtract(camera), b = line.b.subtract(camera), along = line.b.subtract(line.a).normalize();
            for (Vec3 end : new Vec3[] {a, b}) {
                out.addVertex(pose, (float) end.x, (float) end.y, (float) end.z).setColor(line.color)
                        .setNormal(pose, (float) along.x, (float) along.y, (float) along.z);
            }
        }
        for (Name name : NAMES) {
            DebugRenderer.renderFloatingText(matrices, buffers, name.text, name.at.x, name.at.y, name.at.z,
                    name.color, name.scale, true, 0, true);
        }
    }
}
