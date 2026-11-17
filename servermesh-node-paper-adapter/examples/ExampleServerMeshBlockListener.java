package example;

import com.servermesh.paper.event.ServerMeshBlockMutationEvent;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

/**
 * Example listener for a Paper plugin that depends on ServerMeshPaperAdapter.
 */
public final class ExampleServerMeshBlockListener implements Listener {
    @EventHandler
    public void onServerMeshBlockMutation(ServerMeshBlockMutationEvent event) {
        // Example protection rule: deny placing TNT through the mesh gateway.
        if ("PLACE".equals(event.getAction()) && event.getMaterial() == Material.TNT) {
            event.setCancelled(true);
        }
    }
}
