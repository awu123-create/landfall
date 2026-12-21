package com.landfall.module.auth.internal.identity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.UUID;

@TableName("sys_user")
public class SysUserEntity {

    public SysUserEntity() {}

    @TableId
    private UUID id;

    private String username;
    private String email;
    private String passwordHash;
    private String nickname;
    private String avatarUrl;
    private String bio;
    private UserStatus status;
    // 装箱 Long 保证未显式设值时视为 null，插入省略该列由数据库 DEFAULT 1 兜底；getter 在 null 时回退 1L。
    private Long rbacVersion;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant deletedAt;

    public static SysUserEntity newUser(String username, String email, String passwordHash, String nickname) {
        SysUserEntity user = new SysUserEntity();
        user.username = username;
        user.email = email;
        user.passwordHash = passwordHash;
        user.nickname = nickname;
        user.bio = "";
        user.status = UserStatus.NORMAL;
        return user;
    }

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public String getAvatarUrl() {
        return avatarUrl;
    }

    public String getBio() {
        return bio;
    }

    void setBio(String bio) {
        this.bio = bio;
    }

    public UserStatus getStatus() {
        return status;
    }

    public long getRbacVersion() {
        return rbacVersion == null ? 1L : rbacVersion;
    }

    void setRbacVersion(Long rbacVersion) {
        this.rbacVersion = rbacVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public void setDeletedAt(Instant deletedAt) {
        this.deletedAt = deletedAt;
    }
}
