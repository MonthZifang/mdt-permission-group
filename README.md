# MDT 权限组中心

这是一个独立的权限组插件，用来统一管理玩家分组与行为权限。

它做两件事：

1. 直接拦截常见行为：聊天、建造、拆除、附身、拾取建筑、放下载荷、配置分类器/装卸器/逻辑处理器。
2. 对外暴露统一权限服务，方便其他 MDT 插件直接查询玩家是否允许执行某个动作。

## 默认配置目录

首次启动后会生成：

```text
config/mods/config/mdt-permission-group/permission-group.properties
config/mods/config/mdt-permission-group/permission-groups.properties
config/mods/config/mdt-permission-group/player-groups.properties
```

## 默认权限组

- `unbound` / `未绑定`
- `bound` / `绑定`
- `sub-admin` / `小管理员`
- `root` / `root`

默认规则：

- `unbound`：允许聊天，允许一切建造，允许一切拆除。
- `bound`：继承 `unbound`，额外允许使用普通命令能力标记。
- `sub-admin`：继承 `bound`，允许 OP 命令能力标记，允许一切行为。
- `root`：允许所有权限。

## 服务接口

其他插件可以直接调用：

```java
PermissionGroupService service = PermissionGroupRegistry.get();
boolean canBuild = service != null && service.canBuild(player, block);
boolean canUseTemplate = service != null && service.canUseCommandTemplate(player);
```

## 注意

- `USE_OP_COMMAND` 只是权限组能力标记，不能替代 Mindustry 自身的 `player.admin` 机制。
- 如果其他插件自己实现了命令模板、特殊 OP 功能、外部菜单动作，可以直接复用本插件的服务接口做二次校验。

## 后台命令

- `permission-group-reload`
- `permission-group-list`
- `permission-group-info <groupId>`
- `permission-group-player <playerOrUuid>`
- `permission-group-set <playerOrUuid> <groupId>`
- `permission-group-clear <playerOrUuid>`
- `permission-group-save`

## 玩家命令

- `/group`
