package com.landfall.module.media.internal.read;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 读取已就绪的 HLS 播放列表。
 *
 * <p>「就绪」的三个条件缺一不可：{@code play_mode = 'HLS'}、{@code hls_key} 非空、{@code metadata.playlist} 非空。
 * 不满足时统一返回空，由控制器回 {@code 30115}——与素材不存在同响应，避免借状态差异探测素材是否存在。
 */
@Service
class MediaPlaylistService {

    private static final String READY_PLAYLIST_SQL =
            """
            SELECT hls_key, metadata ->> 'playlist' AS playlist
              FROM media_assets
             WHERE id = ?::uuid
               AND media_type = 'VIDEO'
               AND play_mode = 'HLS'
               AND hls_key IS NOT NULL
               AND metadata ->> 'playlist' IS NOT NULL
            """;

    private final JdbcTemplate jdbcTemplate;

    MediaPlaylistService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    Optional<ReadyPlaylist> findReadyPlaylist(UUID assetId) {
        List<ReadyPlaylist> rows = jdbcTemplate.query(
                READY_PLAYLIST_SQL,
                (resultSet, rowNum) ->
                        new ReadyPlaylist(resultSet.getString("hls_key"), resultSet.getString("playlist")),
                assetId.toString());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    record ReadyPlaylist(String hlsKey, String playlist) {}
}
