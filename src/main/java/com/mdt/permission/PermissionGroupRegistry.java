package com.mdt.permission;

public final class PermissionGroupRegistry {
    private static volatile PermissionGroupService service;

    private PermissionGroupRegistry() {
    }

    public static PermissionGroupService get() {
        return service;
    }

    public static void set(PermissionGroupService value) {
        service = value;
    }
}
