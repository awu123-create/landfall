package com.landfall.module.media.internal.read;

import com.landfall.module.media.BoundPostPlayabilityLookup;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 读取已就绪且仍可播放的 HLS 播放列表。
 *
 * <p>「就绪且可播放」的条件缺一不可：{@code post_id IS NOT NULL}、{@code play_mode = 'HLS'}、
 * {@code transcode_status = 'READY'}、{@code hls_key} 与 {@code metadata.playlist} 非空，且关联作品经
 * {@link BoundPostPlayabilityLookup} 确认仍处于 {@code PUBLISHED}。作品下架或软删后旧签名即刻返回空（由控制器回 30115）。
 */
@Service
class MediaPlaylistService {

    private static final String READY_PLAYLIST_SQL =
            """
            SELECT hls_key, metadata ->> 'playlist' AS playlist, post_id
              FROM media_assets
             WHERE id = ?::uuid
               AND post_id IS NOT NULL
               AND media_type = 'VIDEO'
               AND play_mode = 'HLS'
               AND transcode_status = 'READY'
               AND hls_key IS NOT NULL
               AND metadata ->> 'playlist' IS NOT NULL
            """;

    private final JdbcTemplate jdbcTemplate;
    private final BoundPostPlayabilityLookup boundPostPlayabilityLookup;

    MediaPlaylistService(JdbcTemplate jdbcTemplate, BoundPostPlayabilityLookup boundPostPlayabilityLookup) {
        this.jdbcTemplate = jdbcTemplate;
        this.boundPostPlayabilityLookup = boundPostPlayabilityLookup;
    }

    Optional<ReadyPlaylist> findReadyPlaylist(UUID assetId) {
        List<ReadyPlaylistRow> rows = jdbcTemplate.query(
                READY_PLAYLIST_SQL,
                (resultSet, rowNum) -> new ReadyPlaylistRow(
                        resultSet.getString("hls_key"),
                        resultSet.getString("playlist"),
                        resultSet.getObject("post_id", UUID.class)),
                assetId.toString());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        ReadyPlaylistRow row = rows.get(0);
        if (!boundPostPlayabilityLookup.isPlayable(row.postId())) {
            return Optional.empty();
        }
        return Optional.of(new ReadyPlaylist(row.hlsKey(), row.playlist()));
    }

    record ReadyPlaylist(String hlsKey, String playlist) {}

    private record ReadyPlaylistRow(String hlsKey, String playlist, UUID postId) {}
}
