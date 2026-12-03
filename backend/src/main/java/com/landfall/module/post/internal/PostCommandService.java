package com.landfall.module.post.internal;

import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.post.PostVisibility;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PostCommandService {

    private final JdbcTemplate jdbcTemplate;

    public PostCommandService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public UUID createTextPost(UUID authorId, CreatePostReq req) {
        UUID postId = UuidV7Generator.generate();
        PostVisibility visibility = req.visibility() == null ? PostVisibility.PUBLIC : req.visibility();

        // 1. 插入作品
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status)
                VALUES (?::uuid, ?::uuid, ?, ?, 'TEXT', ?, 'PUBLISHED', 'PENDING_AI')
                """,
                postId.toString(),
                authorId.toString(),
                req.title().strip(),
                req.content().strip(),
                visibility.name());

        // 2. 处理标签 (满足调用方原则，真实读写 tags 和 post_tags)
        if (req.tagNames() != null && !req.tagNames().isEmpty()) {
            for (String tagName : req.tagNames()) {
                // 边界解析：去首尾空白、去前导 #、转小写
                String normalizedName = tagName.strip().replaceFirst("^#", "").toLowerCase();
                if (normalizedName.isEmpty()) {
                    continue;
                }

                // 插入标签表，如果名称冲突则忽略，并直接返回现有的 tagId
                String tagIdStr = jdbcTemplate.queryForObject(
                        "INSERT INTO tags (id, name) VALUES (?::uuid, ?) ON CONFLICT (name) DO UPDATE SET name = EXCLUDED.name RETURNING id::text",
                        String.class,
                        UuidV7Generator.generate().toString(),
                        normalizedName);

                // 写入作品与标签的关联表，冲突不报错
                jdbcTemplate.update(
                        "INSERT INTO post_tags (id, post_id, tag_id) VALUES (?::uuid, ?::uuid, ?::uuid) ON CONFLICT DO NOTHING",
                        UuidV7Generator.generate().toString(),
                        postId.toString(),
                        tagIdStr);
            }
        }

        return postId;
    }
}
