package com.mdt.permission;

import mindustry.gen.Player;
import mindustry.world.Block;
import mindustry.world.Tile;

public interface PermissionGroupService {
    String getResolvedGroupId(Player player);

    String getResolvedGroupDisplayName(Player player);

    boolean hasPermission(Player player, PermissionNode node);

    boolean canBuild(Player player, Block block);

    boolean canBreak(Player player, Tile tile);

    boolean canChat(Player player);

    boolean canUseCommand(Player player);

    boolean canUseOpCommand(Player player);

    boolean canUseCommandTemplate(Player player);
}
