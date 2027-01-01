package app.minetecture.link.client.render;

import app.minetecture.link.MinetectureLink;
import net.fabricmc.loader.api.FabricLoader;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Asks Iris, when it's installed, whether a shader pack is on. Iris offers this to other mods. */
final class ShaderPacks {

    private static final MethodHandle IN_USE = find();

    private ShaderPacks() {
    }

    static boolean inUse() {
        try {
            return IN_USE != null && (boolean) IN_USE.invoke();
        } catch (Throwable error) {
            return false;
        }
    }

    private static MethodHandle find() {
        if (!FabricLoader.getInstance().isModLoaded("iris")) return null;
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Object iris = lookup.findStatic(api, "getInstance", MethodType.methodType(api)).invoke();
            return lookup.findVirtual(api, "isShaderPackInUse", MethodType.methodType(boolean.class)).bindTo(iris);
        } catch (Throwable error) {
            MinetectureLink.LOGGER.warn("Couldn't ask Iris about shader packs", error);
            return null;
        }
    }
}
