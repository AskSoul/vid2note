package com.vid2note.auth;

/**
 * 已配对设备（#98）：只落 token SHA-256 哈希，不落明文 token；userId 用于跨用户隔离。
 * 公开字段直接用于 paired-devices.json 序列化。
 */
public class PairedDevice {
    public String id;
    public long userId;
    public String name;
    public String tokenHash;
    public String createdAt;
    public String lastSeenAt;

    public PairedDevice() {
    }
}
