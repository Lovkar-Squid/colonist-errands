package me.lovkar.errands;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * Chat lines about one colony go to that colony's owner only, and only while they are online.
 *
 * <p>Up to 3.0.0 every [Beds], [Build], [Built], [Research], [Restart], [Alarm], [Guards] and memorial line went to
 * every player on the server, which on a shared server meant everyone read about everyone else's colony. Since 3.0.1
 * a line whose owner is not online is dropped: the same facts stay in the log and in the colonists' own talk.</p>
 */
public final class ColonyChat {
    private ColonyChat() {
    }

    /** The colony's owner, or null when the colony is null, has no owner or the owner is not online. */
    public static ServerPlayer owner(MinecraftServer server, IColony colony) {
        if (server == null || colony == null) {
            return null;
        }
        try {
            UUID id = colony.getPermissions().getOwner();
            return id == null ? null : server.getPlayerList().getPlayer(id);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Sends {@code msg} to the colony's owner if they are online; nobody else hears it. */
    public static void tell(MinecraftServer server, IColony colony, Component msg) {
        ServerPlayer p = owner(server, colony);
        if (p != null) {
            try {
                p.sendSystemMessage(msg);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void tell(MinecraftServer server, IColony colony, String msg) {
        tell(server, colony, Component.literal(msg));
    }

    /** The same, by colony id (of the overworld colony manager, as everywhere else in this mod). */
    public static void tell(MinecraftServer server, int colonyId, String msg) {
        tell(server, colonyById(colonyId), msg);
    }

    public static IColony colonyById(int id) {
        try {
            for (IColony c : IColonyManager.getInstance().getAllColonies()) {
                if (c.getID() == id) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
