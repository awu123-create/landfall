package com.landfall.module.auth.internal.authorization;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SysRoleMapper extends BaseMapper<SysRoleEntity> {

    // 列别名 builtin：自定义 SQL 的 MyBatis 自动映射不会读取 @TableField，需别名回实体属性名。
    @Select(
            """
            SELECT id, code, name, description, is_builtin AS builtin, created_at, updated_at
            FROM sys_role
            WHERE id = #{id}
            FOR UPDATE
            """)
    SysRoleEntity selectByIdForUpdate(@Param("id") UUID id);

    // FOR KEY SHARE 串行化并发角色删除（FOR UPDATE），确保目标角色被删时返回 404/70002 而非外键 500；
    // is_builtin 别名见 selectByIdForUpdate 注释。
    @Select(
            """
            <script>
            SELECT id, code, name, description, is_builtin AS builtin, created_at, updated_at
            FROM sys_role
            WHERE
            <choose>
                <when test="ids != null and !ids.isEmpty()">
                    id IN
                    <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
                </when>
                <otherwise>FALSE</otherwise>
            </choose>
            ORDER BY id
            FOR KEY SHARE
            </script>
            """)
    List<SysRoleEntity> selectByIdsForKeyShare(@Param("ids") Collection<UUID> ids);
}
