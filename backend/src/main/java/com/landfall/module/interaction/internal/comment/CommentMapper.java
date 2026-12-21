package com.landfall.module.interaction.internal.comment;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 评论单行读写：前台分页与后台治理的批量查询走服务内 JdbcTemplate（可见性谓词见
 * {@code PostCommentService} 与 {@code CommentModerationService}），本 Mapper 只保留主键单点读写。
 */
@Mapper
interface CommentMapper extends BaseMapper<CommentEntity> {}
