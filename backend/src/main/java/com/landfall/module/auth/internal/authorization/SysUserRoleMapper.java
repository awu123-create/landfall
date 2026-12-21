package com.landfall.module.auth.internal.authorization;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SysUserRoleMapper extends BaseMapper<SysUserRoleEntity> {

    @Select(
            """
            SELECT r.code AS role_code, p.code AS permission_code
            FROM sys_user_role ur
            JOIN sys_role r ON r.id = ur.role_id
            LEFT JOIN sys_role_permission rp ON rp.role_id = r.id
            LEFT JOIN sys_permission p ON p.id = rp.permission_id
            WHERE ur.user_id = #{userId}
            """)
    List<RolePermissionRow> selectRolePermissionsByUserId(@Param("userId") UUID userId);

    record RolePermissionRow(String roleCode, String permissionCode) {}

    @Select(
            """
            <script>
            SELECT ur.user_id, r.id AS role_id, r.code AS role_code, r.name AS role_name
            FROM sys_user_role ur
            JOIN sys_role r ON r.id = ur.role_id
            WHERE
            <choose>
                <when test="userIds != null and !userIds.isEmpty()">
                    ur.user_id IN
                    <foreach collection="userIds" item="id" open="(" separator="," close=")">#{id}</foreach>
                </when>
                <otherwise>FALSE</otherwise>
            </choose>
            ORDER BY r.created_at ASC, r.id ASC
            </script>
            """)
    List<UserRoleBindingRow> selectRoleBindingsByUserIds(@Param("userIds") Collection<UUID> userIds);

    record UserRoleBindingRow(UUID userId, UUID roleId, String roleCode, String roleName) {}

    @Select(
            """
            SELECT EXISTS (
                SELECT 1
                FROM sys_user_role ur
                JOIN sys_role r ON r.id = ur.role_id
                WHERE ur.user_id = #{userId} AND r.code = #{roleCode}
            )
            """)
    boolean existsRoleCodeByUserId(@Param("userId") UUID userId, @Param("roleCode") String roleCode);

    @Select(
            """
            SELECT EXISTS (
                SELECT 1
                FROM sys_user_role ur
                JOIN sys_user u ON u.id = ur.user_id
                JOIN sys_role r ON r.id = ur.role_id
                WHERE u.deleted_at IS NULL AND r.code = 'ROLE_ADMIN'
            )
            """)
    boolean existsActiveAdminBinding();

    @Select("SELECT user_id FROM sys_user_role WHERE role_id = #{roleId}")
    List<UUID> selectUserIdsByRoleId(@Param("roleId") UUID roleId);
}
