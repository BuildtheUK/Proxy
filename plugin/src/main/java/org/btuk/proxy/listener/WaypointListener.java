package org.btuk.proxy.listener;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import org.btuk.proxy.Proxy;
import org.btuk.proxy.core.waypoint.WaypointManager;

public class WaypointListener {

    private final Proxy proxy;

    public WaypointListener(Proxy proxy) {
        this.proxy = proxy;
        proxy.getServer().getEventManager().register(proxy, this);
    }

    @Subscribe
    public void onPostLogin(PostLoginEvent event) {
        WaypointManager manager = proxy.getProxyController().getWaypointManager();
        if (manager != null) {
            manager.handlePlayerConnect(event.getPlayer().getUniqueId(), event.getPlayer().getUsername());
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        WaypointManager manager = proxy.getProxyController().getWaypointManager();
        if (manager != null) {
            manager.handlePlayerDisconnect(event.getPlayer().getUniqueId());
        }
    }
}
