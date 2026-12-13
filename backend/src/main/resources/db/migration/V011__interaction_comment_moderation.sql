-- 评论四态生命周期与两级父子结构自洽约束（不修改已合入的 V001~V010）。
ALTER TABLE comments
    ADD CONSTRAINT chk_comments_status
        CHECK (status IN ('NORMAL', 'SHADOW_HIDDEN', 'TAKEDOWN', 'DELETED')),
    ADD CONSTRAINT chk_comments_parent_matches_root
        CHECK ((root_id IS NULL AND parent_id IS NULL) OR (root_id IS NOT NULL AND parent_id IS NOT NULL)),
    ADD CONSTRAINT chk_comments_no_self_reference
        CHECK ((root_id IS NULL OR root_id <> id) AND (parent_id IS NULL OR parent_id <> id));
