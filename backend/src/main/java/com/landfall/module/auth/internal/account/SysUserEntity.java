package com.landfall.module.auth.internal.account;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.UUID;

@TableName("sys_user")
class SysUserEntity {

    SysUserEntity() {}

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

    static SysUserEntity newUser(String username, String email, String passwordHash, String nickname) {
        SysUserEntity user = new SysUserEntity();
        user.username = username;
        user.email = email;
        user.passwordHash = passwordHash;
        user.nickname = nickname;
        user.bio = "";
        user.status = UserStatus.NORMAL;
        return user;
    }

    UUID getId() {
        return id;
    }

    void setId(UUID id) {
        this.id = id;
    }

    String getUsername() {
        return username;
    }

    void setUsername(String username) {
        this.username = username;
    }

    String getEmail() {
        return email;
    }

    void setEmail(String email) {
        this.email = email;
    }

    String getPasswordHash() {
        return passwordHash;
    }

    void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    String getNickname() {
        return nickname;
    }

    void setNickname(String nickname) {
        this.nickname = nickname;
    }

    String getAvatarUrl() {
        return avatarUrl;
    }

    String getBio() {
        return bio;
    }

    void setBio(String bio) {
        this.bio = bio;
    }

    UserStatus getStatus() {
        return status;
    }

    long getRbacVersion() {
        return rbacVersion == null ? 1L : rbacVersion;
    }

    void setRbacVersion(Long rbacVersion) {
        this.rbacVersion = rbacVersion;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    Instant getUpdatedAt() {
        return updatedAt;
    }

    Instant getDeletedAt() {
        return deletedAt;
    }

    void setDeletedAt(Instant deletedAt) {
        this.deletedAt = deletedAt;
    }
}
