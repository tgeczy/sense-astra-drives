package com.extra.han.astradrives;

/** Exact vendor package and activity names for each supported firmware family. */
public enum SenseProfile {
    SIX("com.jawon.han.filemanager", "com.jawon.han.media.player", "DiskListActivity"),
    SEVEN("com.selvashc.filemanager", "com.selvashc.media.player", "RootActivity");

    public final String fileManager, player, entryPoint;

    SenseProfile(String fileManager, String player, String entry) {
        this.fileManager = fileManager;
        this.player = player;
        this.entryPoint = fileManager + "." + entry;
    }

    public static SenseProfile forDevice(String model, int api) {
        if (api == 31 && ("H632B".equals(model) || "H620B".equals(model))) return SIX;
        if (api == 35 && ("H732B".equals(model) || "H740B".equals(model))) return SEVEN;
        throw new IllegalArgumentException("Unsupported BrailleSense model or Android version");
    }
}
