package com.landfall.module.auth.internal;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface SysRoleMapper extends BaseMapper<SysRoleEntity> {

    // 列别名 builtin：自定义 SQL 的 MyBatis 自动映射不会读取 @TableField，需别名回实体属性名。
    @Select(
            """
            SELECT id, code, name, description, is_builtin AS builtin, created_at, updated_at
            FROM sys_role
            WHERE id = #{id}
            FOR UPDATE
            """)
    SysRoleEntity selectByIdForUpdate(@Param("id") UUID id);
}
