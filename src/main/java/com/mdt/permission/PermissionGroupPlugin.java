package com.mdt.permission;

import arc.Events;
import arc.struct.ObjectMap;
import arc.util.CommandHandler;
import arc.util.Log;
import arc.util.Strings;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import mindustry.Vars;
import mindustry.game.EventType.PlayerJoin;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.mod.Plugin;
import mindustry.net.Administration.ActionType;
import mindustry.net.Administration.PlayerAction;
import mindustry.world.Block;
import mindustry.world.Tile;

public final class PermissionGroupPlugin extends Plugin implements PermissionGroupService {
    private static final String CONFIG_DIR_NAME = "mdt-permission-group";
    private static final String CORE_CONFIG_FILE = "permission-group.properties";
    private static final String GROUP_CONFIG_FILE = "permission-groups.properties";
    private static final String PLAYER_CONFIG_FILE = "player-groups.properties";
    private static final String DISPLAY_VERSION = "V1.0.0 - 157X";

    private File dataRoot;
    private CoreConfig coreConfig = new CoreConfig();
    private final Map<String, PermissionGroupDefinition> groups = new LinkedHashMap<String, PermissionGroupDefinition>();
    private final Map<String, String> playerGroups = new LinkedHashMap<String, String>();

    @Override
    public void init() {
        try {
            dataRoot = resolveDataRoot();
            ensureDefaultFiles();
            reloadInternal();
            PermissionGroupRegistry.set(this);
            registerHooks();
            Log.info("MDT Permission Group loaded. version=@", DISPLAY_VERSION);
            Log.info("配置目录: @", dataRoot.getAbsolutePath());
        } catch (IOException exception) {
            throw new RuntimeException("MDT Permission Group 初始化失败。", exception);
        }
    }

    @Override
    public void registerServerCommands(CommandHandler handler) {
        handler.register("permission-group-reload", "重新加载权限组配置。", args -> {
            try {
                reloadInternal();
                Log.info("MDT Permission Group 已重载。groups=@ players=@", groups.size(), playerGroups.size());
            } catch (IOException exception) {
                Log.err("MDT Permission Group 重载失败: @", exception.getMessage());
            }
        });

        handler.register("permission-group-list", "列出当前全部权限组。", args -> {
            if (groups.isEmpty()) {
                Log.info("当前没有已加载的权限组。");
                return;
            }
            for (PermissionGroupDefinition definition : groups.values()) {
                Log.info("@ -> 显示名=@ inherits=@ allowAll=@ denyAll=@ allowBuildAll=@ allowBreakAll=@ permissions=@",
                    definition.id,
                    definition.displayName,
                    definition.inherits,
                    definition.allowAll,
                    definition.denyAll,
                    definition.allowBuildAll,
                    definition.allowBreakAll,
                    definition.permissions);
            }
        });

        handler.register("permission-group-info", "<groupId>", "查看单个权限组详情。", args -> {
            String groupId = normalizeId(args[0]);
            PermissionGroupDefinition definition = groups.get(groupId);
            if (definition == null) {
                Log.info("未找到权限组: @", groupId);
                return;
            }
            Log.info("group=@ display=@", definition.id, definition.displayName);
            Log.info("inherits=@ permissions=@", definition.inherits, definition.permissions);
            Log.info("allowAll=@ denyAll=@ allowBuildAll=@ allowBreakAll=@",
                definition.allowAll, definition.denyAll, definition.allowBuildAll, definition.allowBreakAll);
            Log.info("allowedBuild=@ deniedBuild=@", definition.allowedBuildBlocks, definition.deniedBuildBlocks);
            Log.info("allowedBreak=@ deniedBreak=@", definition.allowedBreakBlocks, definition.deniedBreakBlocks);
        });

        handler.register("permission-group-player", "<playerOrUuid>", "查看玩家当前解析到的权限组。", args -> {
            Player player = findOnlinePlayer(args[0]);
            if (player != null) {
                Log.info("@ -> group=@ display=@", player.name, getResolvedGroupId(player), getResolvedGroupDisplayName(player));
                return;
            }

            String uuid = args[0].trim();
            String explicit = playerGroups.get(uuid);
            Log.info("@ -> explicit=@ fallback=@",
                uuid,
                explicit == null ? "<none>" : explicit,
                resolveFallbackGroupId(null));
        });

        handler.register("permission-group-set", "<playerOrUuid> <groupId>", "将玩家绑定到指定权限组。", args -> {
            String groupId = normalizeId(args[1]);
            if (!groups.containsKey(groupId)) {
                Log.info("未找到权限组: @", groupId);
                return;
            }

            String uuid = resolveUuidToken(args[0]);
            if (uuid == null) {
                Log.info("未找到玩家或无效 uuid: @", args[0]);
                return;
            }

            playerGroups.put(uuid, groupId);
            try {
                savePlayerGroups();
                Log.info(format(coreConfig.groupSetMessage, uuid, displayNameOf(groupId)));
            } catch (IOException exception) {
                Log.err("保存玩家权限组失败: @", exception.getMessage());
            }
        });

        handler.register("permission-group-clear", "<playerOrUuid>", "清除玩家显式权限组绑定。", args -> {
            String uuid = resolveUuidToken(args[0]);
            if (uuid == null) {
                Log.info("未找到玩家或无效 uuid: @", args[0]);
                return;
            }

            playerGroups.remove(uuid);
            try {
                savePlayerGroups();
                Log.info(format(coreConfig.groupClearedMessage, uuid, ""));
            } catch (IOException exception) {
                Log.err("保存玩家权限组失败: @", exception.getMessage());
            }
        });

        handler.register("permission-group-save", "将内存中的玩家权限组绑定强制保存到文件。", args -> {
            try {
                savePlayerGroups();
                Log.info("玩家权限组绑定已保存。总数=@", playerGroups.size());
            } catch (IOException exception) {
                Log.err("保存玩家权限组失败: @", exception.getMessage());
            }
        });
    }

    @Override
    public void registerClientCommands(CommandHandler handler) {
        handler.<Player>register("group", "查看自己的权限组。", (args, player) -> {
            player.sendMessage(format(coreConfig.groupQueryMessage, player.uuid(), getResolvedGroupDisplayName(player)));
        });
    }

    @Override
    public String getResolvedGroupId(Player player) {
        String groupId = resolveGroupIdFor(player);
        return groups.containsKey(groupId) ? groupId : coreConfig.defaultGroupId;
    }

    @Override
    public String getResolvedGroupDisplayName(Player player) {
        return displayNameOf(getResolvedGroupId(player));
    }

    @Override
    public boolean hasPermission(Player player, PermissionNode node) {
        if (player == null) {
            return true;
        }
        String groupId = resolveGroupIdFor(player);
        return evaluatePermission(groupId, node);
    }

    @Override
    public boolean canBuild(Player player, Block block) {
        if (player == null || block == null) {
            return true;
        }
        PermissionGroupDefinition definition = resolveDefinition(resolveGroupIdFor(player));
        if (definition == null) {
            return true;
        }
        if (definition.denyAll) {
            return false;
        }
        String blockName = normalizeId(block.name);
        if (definition.deniedBuildBlocks.contains(blockName)) {
            return false;
        }
        if (definition.allowedBuildBlocks.contains(blockName)) {
            return true;
        }
        return definition.allowAll || definition.allowBuildAll;
    }

    @Override
    public boolean canBreak(Player player, Tile tile) {
        if (player == null || tile == null || tile.block() == null) {
            return true;
        }
        PermissionGroupDefinition definition = resolveDefinition(resolveGroupIdFor(player));
        if (definition == null) {
            return true;
        }
        if (definition.denyAll) {
            return false;
        }
        String blockName = normalizeId(tile.block().name);
        if (definition.deniedBreakBlocks.contains(blockName)) {
            return false;
        }
        if (definition.allowedBreakBlocks.contains(blockName)) {
            return true;
        }
        return definition.allowAll || definition.allowBreakAll;
    }

    @Override
    public boolean canChat(Player player) {
        return hasPermission(player, PermissionNode.CHAT);
    }

    @Override
    public boolean canUseCommand(Player player) {
        return hasPermission(player, PermissionNode.USE_COMMAND);
    }

    @Override
    public boolean canUseOpCommand(Player player) {
        return hasPermission(player, PermissionNode.USE_OP_COMMAND);
    }

    @Override
    public boolean canUseCommandTemplate(Player player) {
        return hasPermission(player, PermissionNode.USE_COMMAND_TEMPLATE);
    }

    private void registerHooks() {
        Vars.netServer.admins.addChatFilter((player, message) -> {
            if (canChat(player)) {
                return message;
            }
            sendDenyMessage(player, coreConfig.chatDeniedMessage);
            return null;
        });

        Vars.netServer.admins.addActionFilter(this::allowAction);

        Events.on(PlayerJoin.class, event -> {
            if (coreConfig.joinAnnounceGroup && event.player != null) {
                event.player.sendMessage(format(coreConfig.groupQueryMessage, event.player.uuid(), getResolvedGroupDisplayName(event.player)));
            }
        });
    }

    private boolean allowAction(PlayerAction action) {
        if (action == null || action.player == null) {
            return true;
        }

        ActionType type = action.type;
        if (type == ActionType.placeBlock) {
            if (!canBuild(action.player, action.block)) {
                sendDenyMessage(action.player, coreConfig.noPermissionMessage);
                return false;
            }
            return true;
        }

        if (type == ActionType.breakBlock) {
            if (!canBreak(action.player, action.tile)) {
                sendDenyMessage(action.player, coreConfig.noPermissionMessage);
                return false;
            }
            return true;
        }

        if (type == ActionType.control) {
            return allowPermission(action.player, PermissionNode.POSSESSION);
        }

        if (type == ActionType.pickupBlock) {
            return allowPermission(action.player, PermissionNode.PICKUP_BLOCK_PAYLOAD);
        }

        if (type == ActionType.dropPayload) {
            return allowPermission(action.player, PermissionNode.DROP_BLOCK_PAYLOAD);
        }

        if (type == ActionType.configure || type == ActionType.rotate) {
            PermissionNode node = resolveConfigurePermission(action);
            return allowPermission(action.player, node);
        }

        if (type == ActionType.command) {
            return allowPermission(action.player, PermissionNode.USE_COMMAND);
        }

        return true;
    }

    private boolean allowPermission(Player player, PermissionNode node) {
        if (hasPermission(player, node)) {
            return true;
        }
        sendDenyMessage(player, coreConfig.noPermissionMessage);
        return false;
    }

    private PermissionNode resolveConfigurePermission(PlayerAction action) {
        String blockName = action.tile == null || action.tile.block() == null ? "" : normalizeId(action.tile.block().name);
        if (containsAny(blockName, coreConfig.classifierKeywords)) {
            return PermissionNode.CONFIGURE_CLASSIFIER_OR_UNLOADER;
        }
        if (containsAny(blockName, coreConfig.logicKeywords)) {
            return PermissionNode.CONFIGURE_LOGIC_PROCESSOR;
        }
        return PermissionNode.CONFIGURE_OTHER_BLOCK;
    }

    private boolean containsAny(String value, Set<String> keywords) {
        for (String keyword : keywords) {
            if (!keyword.isEmpty() && value.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private void sendDenyMessage(Player player, String message) {
        if (player == null) {
            return;
        }
        player.sendMessage(coreConfig.messagePrefix + " " + message);
    }

    private String resolveGroupIdFor(Player player) {
        if (player == null) {
            return resolveFallbackGroupId(null);
        }

        String explicit = playerGroups.get(player.uuid());
        if (explicit != null && groups.containsKey(explicit)) {
            return explicit;
        }

        return resolveFallbackGroupId(player);
    }

    private String resolveFallbackGroupId(Player player) {
        if (player != null && player.admin && groups.containsKey(coreConfig.adminFallbackGroupId)) {
            return coreConfig.adminFallbackGroupId;
        }
        if (player != null && coreConfig.bindStateFallbackEnabled) {
            String bindStateGroup = resolveBindStateFallbackGroup(player);
            if (bindStateGroup != null && groups.containsKey(bindStateGroup)) {
                return bindStateGroup;
            }
        }
        if (groups.containsKey(coreConfig.defaultGroupId)) {
            return coreConfig.defaultGroupId;
        }
        if (!groups.isEmpty()) {
            return groups.keySet().iterator().next();
        }
        return "default";
    }

    private String resolveBindStateFallbackGroup(Player player) {
        try {
            String uuid = player.uuid();
            String comId = resolveComIdByUuid(uuid);
            Map<String, String> result = queryBindingProfile(coreConfig.bindQueryProfileByComid, comId);
            if (result.isEmpty()) {
                result = queryBindingProfile(coreConfig.bindQueryProfileByUuid, uuid);
            }
            if (result.isEmpty()) {
                return null;
            }
            boolean bound = Boolean.parseBoolean(result.getOrDefault(coreConfig.bindStateField, "false"));
            return bound ? coreConfig.boundGroupId : coreConfig.unboundGroupId;
        } catch (Exception exception) {
            Log.warn("Failed to resolve bind-state fallback group: @", exception.getMessage());
            return null;
        }
    }

    private boolean evaluatePermission(String groupId, PermissionNode node) {
        PermissionGroupDefinition definition = resolveDefinition(groupId);
        if (definition == null) {
            return false;
        }

        ArrayDeque<String> queue = new ArrayDeque<String>();
        Set<String> visited = new LinkedHashSet<String>();
        queue.add(definition.id);

        while (!queue.isEmpty()) {
            String currentId = queue.removeFirst();
            if (!visited.add(currentId)) {
                continue;
            }

            PermissionGroupDefinition current = groups.get(currentId);
            if (current == null) {
                continue;
            }

            if (current.denyAll) {
                continue;
            }
            if (current.allowAll) {
                return true;
            }
            if (current.permissions.contains(PermissionNode.ALL) || current.permissions.contains(node)) {
                return true;
            }
            for (String inheritId : current.inherits) {
                queue.addLast(inheritId);
            }
        }
        return false;
    }

    private PermissionGroupDefinition resolveDefinition(String groupId) {
        PermissionGroupDefinition definition = groups.get(groupId);
        if (definition != null) {
            return definition;
        }
        return groups.get(coreConfig.defaultGroupId);
    }

    private String displayNameOf(String groupId) {
        PermissionGroupDefinition definition = groups.get(groupId);
        return definition == null ? groupId : definition.displayName;
    }

    private void reloadInternal() throws IOException {
        coreConfig = loadCoreConfig(new File(dataRoot, CORE_CONFIG_FILE));
        groups.clear();
        groups.putAll(loadGroups(new File(dataRoot, GROUP_CONFIG_FILE)));
        playerGroups.clear();
        playerGroups.putAll(loadPlayerGroups(new File(dataRoot, PLAYER_CONFIG_FILE)));
    }

    private CoreConfig loadCoreConfig(File file) throws IOException {
        Properties properties = loadProperties(file);
        CoreConfig config = new CoreConfig();
        config.defaultGroupId = normalizeId(properties.getProperty("default.group", "unbound"));
        config.adminFallbackGroupId = normalizeId(properties.getProperty("admin.fallback.group", "sub-admin"));
        config.boundGroupId = normalizeId(properties.getProperty("bind.group.bound", "bound"));
        config.unboundGroupId = normalizeId(properties.getProperty("bind.group.unbound", "unbound"));
        config.bindStateFallbackEnabled = Boolean.parseBoolean(properties.getProperty("bind.fallback.enabled", "true"));
        config.bindQueryProfileByComid = properties.getProperty("bind.query-profile-by-comid", "bind-local-by-comid").trim();
        config.bindQueryProfileByUuid = properties.getProperty("bind.query-profile-by-uuid", "bind-local-by-uuid").trim();
        config.bindStateField = properties.getProperty("bind.state-field", "bound").trim();
        config.joinAnnounceGroup = Boolean.parseBoolean(properties.getProperty("join.announce-group", "true"));
        config.messagePrefix = properties.getProperty("message.prefix", "[accent][MDT 权限组][]").trim();
        config.noPermissionMessage = properties.getProperty("message.no-permission", "你当前的权限组不允许执行这个操作。").trim();
        config.chatDeniedMessage = properties.getProperty("message.chat-denied", "你当前的权限组不允许发送消息。").trim();
        config.groupQueryMessage = properties.getProperty("message.group-query", "你当前的权限组是: {group}").trim();
        config.groupSetMessage = properties.getProperty("message.group-set", "已将 {target} 绑定到权限组 {group}").trim();
        config.groupClearedMessage = properties.getProperty("message.group-cleared", "已清除 {target} 的显式权限组绑定。").trim();
        config.classifierKeywords = parseCsvSet(properties.getProperty("protect.classifier-keywords", ""));
        config.logicKeywords = parseCsvSet(properties.getProperty("protect.logic-keywords", ""));
        return config;
    }

    private Map<String, PermissionGroupDefinition> loadGroups(File file) throws IOException {
        Properties properties = loadProperties(file);
        Map<String, PermissionGroupDefinition> result = new LinkedHashMap<String, PermissionGroupDefinition>();
        for (String groupId : parseCsvList(properties.getProperty("groups", ""))) {
            PermissionGroupDefinition definition = new PermissionGroupDefinition();
            definition.id = groupId;
            definition.displayName = properties.getProperty(key(groupId, "display-name"), groupId).trim();
            definition.inherits = parseCsvList(properties.getProperty(key(groupId, "inherits"), ""));
            definition.permissions = parsePermissionSet(properties.getProperty(key(groupId, "permissions"), ""));
            definition.allowAll = Boolean.parseBoolean(properties.getProperty(key(groupId, "allow-all"), "false"));
            definition.denyAll = Boolean.parseBoolean(properties.getProperty(key(groupId, "deny-all"), "false"));
            definition.allowBuildAll = Boolean.parseBoolean(properties.getProperty(key(groupId, "allow-build-all"), "false"));
            definition.allowBreakAll = Boolean.parseBoolean(properties.getProperty(key(groupId, "allow-break-all"), "false"));
            definition.allowedBuildBlocks = parseCsvSet(properties.getProperty(key(groupId, "allowed-build-blocks"), ""));
            definition.deniedBuildBlocks = parseCsvSet(properties.getProperty(key(groupId, "denied-build-blocks"), ""));
            definition.allowedBreakBlocks = parseCsvSet(properties.getProperty(key(groupId, "allowed-break-blocks"), ""));
            definition.deniedBreakBlocks = parseCsvSet(properties.getProperty(key(groupId, "denied-break-blocks"), ""));
            result.put(definition.id, definition);
        }
        return result;
    }

    private Map<String, String> loadPlayerGroups(File file) throws IOException {
        Properties properties = loadProperties(file);
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (String propertyName : properties.stringPropertyNames()) {
            if (!propertyName.startsWith("player.")) {
                continue;
            }
            String uuid = propertyName.substring("player.".length()).trim();
            String groupId = normalizeId(properties.getProperty(propertyName, ""));
            if (!uuid.isEmpty() && !groupId.isEmpty()) {
                result.put(uuid, groupId);
            }
        }
        return result;
    }

    private void savePlayerGroups() throws IOException {
        Properties properties = new Properties();
        for (Map.Entry<String, String> entry : playerGroups.entrySet()) {
            properties.setProperty("player." + entry.getKey(), entry.getValue());
        }
        try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(new File(dataRoot, PLAYER_CONFIG_FILE)), StandardCharsets.UTF_8)) {
            properties.store(writer, "MDT Permission Group Player Bindings");
        }
    }

    private Properties loadProperties(File file) throws IOException {
        Properties properties = new Properties();
        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    private String key(String groupId, String suffix) {
        return "group." + groupId + "." + suffix;
    }

    private List<String> parseCsvList(String raw) {
        List<String> result = new ArrayList<String>();
        if (raw == null || raw.trim().isEmpty()) {
            return result;
        }
        String[] pieces = raw.split(",");
        for (String piece : pieces) {
            String normalized = normalizeId(piece);
            if (!normalized.isEmpty()) {
                result.add(normalized);
            }
        }
        return result;
    }

    private Set<String> parseCsvSet(String raw) {
        Set<String> result = new LinkedHashSet<String>();
        if (raw == null || raw.trim().isEmpty()) {
            return result;
        }
        String[] pieces = raw.split(",");
        for (String piece : pieces) {
            String normalized = normalizeId(piece);
            if (!normalized.isEmpty()) {
                result.add(normalized);
            }
        }
        return result;
    }

    private EnumSet<PermissionNode> parsePermissionSet(String raw) {
        EnumSet<PermissionNode> result = EnumSet.noneOf(PermissionNode.class);
        if (raw == null || raw.trim().isEmpty()) {
            return result;
        }
        String[] pieces = raw.split(",");
        for (String piece : pieces) {
            String normalized = normalizeId(piece).replace('-', '_').toUpperCase();
            if (normalized.isEmpty()) {
                continue;
            }
            try {
                result.add(PermissionNode.valueOf(normalized));
            } catch (IllegalArgumentException ignored) {
                Log.warn("忽略未知权限节点: @", piece);
            }
        }
        return result;
    }

    private String normalizeId(String value) {
        return value == null ? "" : value.trim().toLowerCase();
    }

    private String format(String template, String target, String group) {
        return coreConfig.messagePrefix + " " + template
            .replace("{target}", target == null ? "" : target)
            .replace("{group}", group == null ? "" : group);
    }

    private Player findOnlinePlayer(String token) {
        if (token == null || token.trim().isEmpty()) {
            return null;
        }
        final String expected = token.trim();
        return Groups.player.find(player ->
            expected.equalsIgnoreCase(player.uuid())
                || expected.equalsIgnoreCase(player.name)
                || expected.equalsIgnoreCase(Strings.stripColors(player.name))
        );
    }

    private String resolveUuidToken(String token) {
        Player player = findOnlinePlayer(token);
        if (player != null) {
            return player.uuid();
        }
        if (token == null) {
            return null;
        }
        String uuid = token.trim();
        return uuid.isEmpty() ? null : uuid;
    }

    private String resolveComIdByUuid(String uuid) {
        if (uuid == null || uuid.trim().isEmpty()) {
            return "";
        }
        try {
            Class<?> jumpPluginClass = Class.forName("com.mdt.jump.JumpComIdPlugin");
            Object api = jumpPluginClass.getMethod("getApi").invoke(null);
            if (api == null) {
                return "";
            }
            Object record = api.getClass().getMethod("getOrCreate", String.class).invoke(api, uuid);
            if (record == null) {
                return "";
            }
            Object value = record.getClass().getMethod("getComId").invoke(record);
            return value == null ? "" : value.toString();
        } catch (Exception exception) {
            return "";
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> queryBindingProfile(String profileName, String selector) {
        if (profileName == null || profileName.trim().isEmpty() || selector == null || selector.trim().isEmpty()) {
            return new LinkedHashMap<String, String>();
        }
        try {
            Class<?> listDataClass = Class.forName("com.mdt.listdata.ListDataSystemPlugin");
            Method method = listDataClass.getMethod("queryProfile", String.class, String.class);
            Object result = method.invoke(null, profileName, selector);
            return result instanceof Map ? (Map<String, String>) result : new LinkedHashMap<String, String>();
        } catch (Exception exception) {
            return new LinkedHashMap<String, String>();
        }
    }

    private File resolveDataRoot() {
        File modsRoot = new File(Vars.dataDirectory.absolutePath(), "mods");
        return new File(new File(modsRoot, "config"), CONFIG_DIR_NAME);
    }

    private void ensureDefaultFiles() throws IOException {
        if (!dataRoot.exists() && !dataRoot.mkdirs() && !dataRoot.isDirectory()) {
            throw new IOException("无法创建配置目录: " + dataRoot.getAbsolutePath());
        }
        copyIfMissing(CORE_CONFIG_FILE);
        copyIfMissing(GROUP_CONFIG_FILE);
        copyIfMissing(PLAYER_CONFIG_FILE);
    }

    private void copyIfMissing(String resourceName) throws IOException {
        File target = new File(dataRoot, resourceName);
        if (target.exists()) {
            return;
        }
        try (InputStream inputStream = getClass().getClassLoader().getResourceAsStream(resourceName)) {
            if (inputStream == null) {
                throw new IOException("缺少默认资源: " + resourceName);
            }
            Files.copy(inputStream, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static final class CoreConfig {
        private String defaultGroupId = "unbound";
        private String adminFallbackGroupId = "sub-admin";
        private String boundGroupId = "bound";
        private String unboundGroupId = "unbound";
        private boolean bindStateFallbackEnabled = true;
        private String bindQueryProfileByComid = "bind-local-by-comid";
        private String bindQueryProfileByUuid = "bind-local-by-uuid";
        private String bindStateField = "bound";
        private boolean joinAnnounceGroup = true;
        private String messagePrefix = "[accent][MDT 权限组][]";
        private String noPermissionMessage = "你当前的权限组不允许执行这个操作。";
        private String chatDeniedMessage = "你当前的权限组不允许发送消息。";
        private String groupQueryMessage = "你当前的权限组是: {group}";
        private String groupSetMessage = "已将 {target} 绑定到权限组 {group}";
        private String groupClearedMessage = "已清除 {target} 的显式权限组绑定。";
        private Set<String> classifierKeywords = new LinkedHashSet<String>();
        private Set<String> logicKeywords = new LinkedHashSet<String>();
    }

    private static final class PermissionGroupDefinition {
        private String id;
        private String displayName;
        private List<String> inherits = new ArrayList<String>();
        private EnumSet<PermissionNode> permissions = EnumSet.noneOf(PermissionNode.class);
        private boolean allowAll;
        private boolean denyAll;
        private boolean allowBuildAll;
        private boolean allowBreakAll;
        private Set<String> allowedBuildBlocks = new LinkedHashSet<String>();
        private Set<String> deniedBuildBlocks = new LinkedHashSet<String>();
        private Set<String> allowedBreakBlocks = new LinkedHashSet<String>();
        private Set<String> deniedBreakBlocks = new LinkedHashSet<String>();
    }
}
