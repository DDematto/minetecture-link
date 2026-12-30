package app.minetecture.link;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared constants for Minetecture Link.
 *
 * <p>This mod only runs on the client, so the real starting point is
 * {@code app.minetecture.link.client.MinetectureLinkClient}. This class only
 * holds the values every package needs, such as the mod id and the logger.
 */
public final class MinetectureLink {

    /** The mod id. It must match "id" in fabric.mod.json. */
    public static final String MOD_ID = "minetecture-link";

    /** One logger for the whole mod. Never log tokens or codes. */
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private MinetectureLink() {
        // Constants only; nothing to create.
    }
}
