package org.btuk.proxy.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import org.btuk.network.lib.utils.ChatUtils;
import org.btuk.proxy.core.user.CoreUserManager;
import org.btuk.proxy.core.user.User;
import org.btuk.proxy.core.waypoint.WaypointManager;

import java.util.List;

public class WaypointCommand implements SimpleCommand {

    private final WaypointManager waypointManager;
    private final CoreUserManager coreUserManager;

    public WaypointCommand(WaypointManager waypointManager, CoreUserManager coreUserManager) {
        this.waypointManager = waypointManager;
        this.coreUserManager = coreUserManager;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();

        if (!(source instanceof Player player)) {
            source.sendMessage(ChatUtils.error("This command can only be used by players."));
            return;
        }

        User user = coreUserManager.getUserByUuid(player.getUniqueId().toString());
        if (user == null) {
            source.sendMessage(ChatUtils.error("User data not loaded. Please wait a moment."));
            return;
        }

        if (waypointManager == null || !waypointManager.isEnabled()) {
            source.sendMessage(ChatUtils.error("The Waypoint minigame is currently disabled."));
            return;
        }

        waypointManager.executeWaypointCommand(user, source.hasPermission("waypoint.use"), source.hasPermission("waypoint.admin"), args);
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        if (waypointManager == null || !waypointManager.isEnabled()) {
            return List.of();
        }
        return waypointManager.suggestWaypointCommand(invocation.source().hasPermission("waypoint.admin"), invocation.arguments());
    }
}
