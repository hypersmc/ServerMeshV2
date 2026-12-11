package com.servermesh.gateway.test;

import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.player.PlayerSafeJoinManager;

import net.kyori.adventure.text.Component;
import net.minestom.server.command.CommandSender;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.ArgumentStringArray;
import net.minestom.server.command.builder.arguments.ArgumentType;
import net.minestom.server.entity.Player;

import java.util.Arrays;
import java.util.Locale;

/** Gateway-owned diagnostics and guided validation command. */
public final class ServerMeshGatewayCommand extends Command {
    private final CoreGameplayTestManager tests;
    private final AuthorityRouter authorityRouter;
    private final PlayerDimensionManager playerDimensions;
    private final PlayerSafeJoinManager safeJoinManager;
    private final ShardHealthMonitor healthMonitor;
    private final ShardBorderDebug borderDebug;

    public ServerMeshGatewayCommand(CoreGameplayTestManager tests,
                                    AuthorityRouter authorityRouter,
                                    PlayerDimensionManager playerDimensions,
                                    PlayerSafeJoinManager safeJoinManager,
                                    ShardHealthMonitor healthMonitor, ShardBorderDebug borderDebug) {
        super("servermesh", "sm");
        this.tests = tests;
        this.authorityRouter = authorityRouter;
        this.playerDimensions = playerDimensions;
        this.safeJoinManager = safeJoinManager;
        this.healthMonitor = healthMonitor;
        this.borderDebug = borderDebug;

        setDefaultExecutor((sender, context) -> sendHelp(sender));
        ArgumentStringArray args = ArgumentType.StringArray("args");
        addSyntax((sender, context) -> execute(sender, context.get(args)), args);
    }

    private void execute(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("This ServerMesh test command currently requires an in-game player."));
            return;
        }
        if (args == null || args.length == 0) {
            sendHelp(sender);
            return;
        }
        String root = lower(args[0]);
        if (root.equals("border")) {
            borderDebug.command(player, args.length > 1 ? args[1] : "toggle");
            return;
        }
        if (root.equals("status")) {
            sendGatewayStatus(player);
            return;
        }
        if (root.equals("world")) {
            sendWorldProfileStatus(player);
            return;
        }
        if (!root.equals("test")) {
            sendHelp(sender);
            return;
        }
        if (args.length < 2) {
            tests.status(player);
            return;
        }
        String action = lower(args[1]);
        String note = args.length > 2 ? String.join(" ", Arrays.copyOfRange(args, 2, args.length)) : "";
        switch (action) {
            case "start" -> {
                if (args.length >= 3 && !lower(args[2]).equals("core")) {
                    player.sendMessage(Component.text("Only the core one-world suite exists currently: /servermesh test start core"));
                } else {
                    tests.start(player);
                }
            }
            case "status" -> tests.status(player);
            case "pass", "done" -> tests.pass(player, note);
            case "partial" -> tests.partial(player, note);
            case "fail" -> tests.fail(player, note);
            case "skip" -> tests.skip(player, note);
            case "cancel", "stop" -> tests.cancel(player);
            case "report" -> {
                if (args.length >= 3 && lower(args[2]).equals("chat")) {
                    int page = 1;
                    if (args.length >= 4) {
                        try {
                            page = Integer.parseInt(args[3]);
                        } catch (NumberFormatException ignored) {
                            player.sendMessage(Component.text("Page must be a number."));
                            return;
                        }
                    }
                    tests.reportChat(player, page);
                } else if (args.length >= 3 && lower(args[2]).equals("save")) {
                    tests.saveReport(player);
                } else {
                    tests.report(player);
                }
            }
            case "reports" -> tests.listReports(player);
            default -> sendHelp(sender);
        }
    }

    private void sendGatewayStatus(Player player) {
        String shard = authorityRouter.authorityShardId(player.getUuid());
        String dimension = playerDimensions.dimension(player);
        player.sendMessage(Component.text("ServerMesh status: dimension=" + dimension
                + " authority=" + (shard == null ? "none" : shard)
                + " authorityDimension=" + authorityRouter.authorityDimension(player.getUuid())
                + " shardState=" + (shard == null ? "unknown" : healthMonitor.stateName(shard))
                + " safeJoin=" + safeJoinManager.status(player)));
    }

    private void sendWorldProfileStatus(Player player) {
        player.sendMessage(Component.text("ServerMesh world profile admission:"));
        healthMonitor.worldProfileStates().forEach((shardId, state) ->
                player.sendMessage(Component.text(shardId + ": " + state)));
        // Deliberately omit seed values and private node addresses from player chat.
    }

    private static void sendHelp(CommandSender sender) {
        sender.sendMessage(Component.text("ServerMesh gateway commands:"));
        sender.sendMessage(Component.text("/servermesh status | world"));
        sender.sendMessage(Component.text("/servermesh border [on|off|where]"));
        sender.sendMessage(Component.text("/servermesh test start core"));
        sender.sendMessage(Component.text("/servermesh test status"));
        sender.sendMessage(Component.text("/servermesh test pass [note] | partial [note] | fail [note] | skip [note]"));
        sender.sendMessage(Component.text("/servermesh test report | report chat [page] | report save"));
        sender.sendMessage(Component.text("/servermesh test reports | cancel"));
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
