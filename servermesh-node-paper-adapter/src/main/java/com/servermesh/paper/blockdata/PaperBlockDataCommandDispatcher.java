package com.servermesh.paper.blockdata;

import com.servermesh.paper.config.PaperNodeConfig;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.GameRule;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Runs vanilla /data block commands without leaking command feedback into the Paper console.
 */
public final class PaperBlockDataCommandDispatcher {
    private final JavaPlugin plugin;
    private final Supplier<PaperNodeConfig> configSupplier;
    private volatile CommandSender silentDataCommandSender;

    public PaperBlockDataCommandDispatcher(JavaPlugin plugin, Supplier<PaperNodeConfig> configSupplier) {
        this.plugin = plugin;
        this.configSupplier = configSupplier;
    }

    private PaperNodeConfig config() {
        return configSupplier.get();
    }

    public boolean dispatchSilentBlockDataCommand(org.bukkit.block.Block block, String command, String debugCategory) {
        if (block == null || command == null || command.isBlank()) {
            return false;
        }

        // Vanilla /data commands are still the runtime-proven persistence path for
        // beacon primary_effect and crafter disabled_slots, but sending them as the
        // real console sender spams Paper's console with "Modified block data" and
        // "Nothing changed" messages. Dispatch through a silent CommandSender proxy
        // so command feedback is swallowed while command execution and permission
        // checks still delegate to the real console sender.
        String qualified = dimensionQualifiedDataCommand(block, command);
        if (qualified != null && dispatchDataCommand(debugCategory, qualified, "dimension")) {
            return true;
        }
        return dispatchDataCommand(debugCategory, command, "raw");
    }

    private String dimensionQualifiedDataCommand(org.bukkit.block.Block block, String command) {
        if (block == null || command == null || command.isBlank()) {
            return null;
        }
        try {
            String worldKey = block.getWorld() == null || block.getWorld().getKey() == null
                    ? null
                    : block.getWorld().getKey().toString();
            if (worldKey == null || worldKey.isBlank()) {
                worldKey = vanillaDimensionId(block.getWorld());
            }
            if (worldKey == null || worldKey.isBlank()) {
                return null;
            }
            return "execute in " + worldKey + " run " + command;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean dispatchDataCommand(String debugCategory, String command, String mode) {
        try {
            boolean ok = dispatchWithCommandFeedbackSuppressed(command);
            blockDataDebugInfo(debugCategory, "ServerMesh " + debugCategory + " " + mode
                    + " data command dispatched=" + ok + ": /" + command);
            return ok;
        } catch (Throwable e) {
            plugin.getLogger().warning("ServerMesh " + debugCategory + " data command failed: "
                    + command + " -> " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return false;
        }
    }

    private boolean dispatchWithCommandFeedbackSuppressed(String command) {
        List<GameRuleRestore<?>> restores = suppressCommandFeedbackGameRules();
        try {
            return Bukkit.dispatchCommand(silentDataCommandSender(), command);
        } finally {
            restoreGameRules(restores);
        }
    }

    private List<GameRuleRestore<?>> suppressCommandFeedbackGameRules() {
        List<GameRuleRestore<?>> restores = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            suppressBooleanGameRule(world, "SEND_COMMAND_FEEDBACK", restores);
            suppressBooleanGameRule(world, "LOG_ADMIN_COMMANDS", restores);
            suppressBooleanGameRule(world, "COMMAND_BLOCK_OUTPUT", restores);
        }
        return restores;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void suppressBooleanGameRule(World world, String fieldName, List<GameRuleRestore<?>> restores) {
        if (world == null || fieldName == null || restores == null) {
            return;
        }
        try {
            java.lang.reflect.Field field = org.bukkit.GameRule.class.getField(fieldName);
            Object ruleObject = field.get(null);
            if (!(ruleObject instanceof org.bukkit.GameRule rule)) {
                return;
            }
            Object current = world.getGameRuleValue(rule);
            if (!(current instanceof Boolean currentBoolean)) {
                return;
            }
            restores.add(new GameRuleRestore(world, rule, currentBoolean));
            if (currentBoolean) {
                world.setGameRule(rule, Boolean.FALSE);
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void restoreGameRules(List<GameRuleRestore<?>> restores) {
        if (restores == null || restores.isEmpty()) {
            return;
        }
        for (GameRuleRestore restore : restores) {
            try {
                restore.world().setGameRule(restore.rule(), restore.value());
            } catch (Throwable ignored) {
            }
        }
    }

    private CommandSender silentDataCommandSender() {
        CommandSender cached = silentDataCommandSender;
        if (cached != null) {
            return cached;
        }
        CommandSender console = Bukkit.getConsoleSender();
        java.util.LinkedHashSet<Class<?>> interfaces = new java.util.LinkedHashSet<>();
        collectCommandSenderInterfaces(console.getClass(), interfaces);
        interfaces.add(CommandSender.class);
        CommandSender proxy = (CommandSender) java.lang.reflect.Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                interfaces.toArray(Class<?>[]::new),
                (ignoredProxy, method, args) -> {
                    String name = method.getName();
                    if ("equals".equals(name) && method.getParameterCount() == 1) {
                        return ignoredProxy == args[0];
                    }
                    if ("hashCode".equals(name) && method.getParameterCount() == 0) {
                        return System.identityHashCode(ignoredProxy);
                    }
                    if ("toString".equals(name) && method.getParameterCount() == 0) {
                        return "ServerMeshSilentDataCommandSender";
                    }
                    if (isCommandFeedbackMethod(name)) {
                        return defaultInvocationValue(method.getReturnType());
                    }
                    try {
                        return method.invoke(console, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        silentDataCommandSender = proxy;
        return proxy;
    }

    private void collectCommandSenderInterfaces(Class<?> type, java.util.Set<Class<?>> interfaces) {
        if (type == null) {
            return;
        }
        for (Class<?> iface : type.getInterfaces()) {
            collectCommandSenderInterface(iface, interfaces);
        }
        collectCommandSenderInterfaces(type.getSuperclass(), interfaces);
    }

    private void collectCommandSenderInterface(Class<?> iface, java.util.Set<Class<?>> interfaces) {
        if (iface == null || !iface.isInterface()) {
            return;
        }
        for (Class<?> parent : iface.getInterfaces()) {
            collectCommandSenderInterface(parent, interfaces);
        }
        if (CommandSender.class.isAssignableFrom(iface) && java.lang.reflect.Modifier.isPublic(iface.getModifiers())) {
            interfaces.add(iface);
        }
    }

    private boolean isCommandFeedbackMethod(String name) {
        return name != null && (name.equals("sendMessage")
                || name.equals("sendPlainMessage")
                || name.equals("sendRichMessage")
                || name.equals("sendActionBar")
                || name.equals("sendPlayerListHeader")
                || name.equals("sendPlayerListFooter")
                || name.equals("sendPlayerListHeaderAndFooter"));
    }

    private Object defaultInvocationValue(Class<?> returnType) {
        if (returnType == null || returnType == Void.TYPE) {
            return null;
        }
        if (!returnType.isPrimitive()) {
            return null;
        }
        if (returnType == Boolean.TYPE) {
            return false;
        }
        if (returnType == Character.TYPE) {
            return '\0';
        }
        if (returnType == Byte.TYPE) {
            return (byte) 0;
        }
        if (returnType == Short.TYPE) {
            return (short) 0;
        }
        if (returnType == Integer.TYPE) {
            return 0;
        }
        if (returnType == Long.TYPE) {
            return 0L;
        }
        if (returnType == Float.TYPE) {
            return 0.0f;
        }
        if (returnType == Double.TYPE) {
            return 0.0d;
        }
        return null;
    }

    private void blockDataDebugInfo(String debugCategory, String message) {
        if ("beacon".equals(debugCategory)) {
            beaconDebugInfo(message);
        } else if ("crafter".equals(debugCategory)) {
            crafterDebugInfo(message);
        }
    }

    private String vanillaDimensionId(World world) {
        if (world == null) {
            return null;
        }
        World.Environment environment = world.getEnvironment();
        if (environment == World.Environment.NETHER) {
            return "minecraft:the_nether";
        }
        if (environment == World.Environment.THE_END) {
            return "minecraft:the_end";
        }
        return "minecraft:overworld";
    }

    private void beaconDebugInfo(String message) {
        PaperNodeConfig config = config();
        if (config != null && config.beaconWorkstationDebug) {
            plugin.getLogger().info(message);
        }
    }

    private void crafterDebugInfo(String message) {
        PaperNodeConfig config = config();
        if (config != null && config.crafterBlockDataDebug) {
            plugin.getLogger().info(message);
        }
    }


    private record GameRuleRestore<T>(World world, org.bukkit.GameRule<T> rule, T value) {}
}
