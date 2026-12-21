package com.landfall.module.media.internal.read;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.module.media.internal.transcode.MediaTranscodeProperties;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MediaPlaylistSignerTest {

    private static final UUID ASSET_ID = UUID.fromString("01900000-0000-7000-8000-000000000001");

    @Test
    void signedPath_containsExpiryAndVerifiableSignature() {
        MediaPlaylistSigner signer = signer("it-worker-token");

        String path = signer.signedPlaylistPath(ASSET_ID).orElseThrow();
        Query query = Query.parse(path);

        assertTrue(path.startsWith("/api/v1/public/media/" + ASSET_ID + "/index.m3u8?exp="));
        assertTrue(query.expiresAt() > Instant.now().getEpochSecond(), "exp 必须是未来时间");
        assertTrue(query.signature().matches("[0-9a-f]{64}"));
        assertTrue(signer.verify(ASSET_ID, query.expiresAt(), query.signature()));
    }

    @Test
    void verify_rejectsTamperedSignature() {
        MediaPlaylistSigner signer = signer("it-worker-token");
        Query query = Query.parse(signer.signedPlaylistPath(ASSET_ID).orElseThrow());

        String tampered = flipLastChar(query.signature());

        assertFalse(signer.verify(ASSET_ID, query.expiresAt(), tampered));
    }

    @Test
    void verify_rejectsSignatureIssuedForAnotherAsset() {
        MediaPlaylistSigner signer = signer("it-worker-token");
        Query query = Query.parse(signer.signedPlaylistPath(ASSET_ID).orElseThrow());

        assertFalse(signer.verify(UUID.randomUUID(), query.expiresAt(), query.signature()));
    }

    @Test
    void verify_rejectsExpiredAndMalformedInputs() {
        MediaPlaylistSigner signer = signer("it-worker-token");
        Query query = Query.parse(signer.signedPlaylistPath(ASSET_ID).orElseThrow());
        long past = Instant.now().getEpochSecond() - 60;

        assertFalse(signer.verify(ASSET_ID, past, query.signature()), "过期必须拒绝");
        assertFalse(signer.verify(ASSET_ID, query.expiresAt(), query.signature().toUpperCase()), "大写摘要不合法");
        assertFalse(signer.verify(ASSET_ID, query.expiresAt(), "short"));
        assertFalse(signer.verify(ASSET_ID, null, query.signature()));
    }

    @Test
    void independentPlaylistSecret_signsAndVerifiesWithoutWorkerToken() {
        MediaPlaylistSigner signer =
                new MediaPlaylistSigner(new MediaTranscodeProperties("", "playlist-secret", 5, 3, 10, 65536));
        MediaPlaylistSigner otherSigner =
                new MediaPlaylistSigner(new MediaTranscodeProperties("", "another-secret", 5, 3, 10, 65536));

        Query query = Query.parse(signer.signedPlaylistPath(ASSET_ID).orElseThrow());

        assertTrue(signer.isEnabled());
        assertTrue(signer.verify(ASSET_ID, query.expiresAt(), query.signature()));
        assertFalse(otherSigner.verify(ASSET_ID, query.expiresAt(), query.signature()));
    }

    @Test
    void blankSecret_generatesEphemeralSecureRandomKey() {
        MediaPlaylistSigner signer = signer("");
        MediaPlaylistSigner anotherSigner = signer("");

        Query query = Query.parse(signer.signedPlaylistPath(ASSET_ID).orElseThrow());

        assertTrue(signer.isEnabled());
        assertTrue(signer.verify(ASSET_ID, query.expiresAt(), query.signature()));
        assertFalse(anotherSigner.verify(ASSET_ID, query.expiresAt(), query.signature()));
    }

    @Test
    void render_replacesRelativeStreamUriAndKeepsOtherLines() {
        MediaPlaylistSigner signer = signer("it-worker-token");
        String playlist =
                """
                #EXTM3U
                #EXTINF:6.0,
                #EXT-X-BYTERANGE:2048@0
                stream.ts
                #EXT-X-ENDLIST
                """;

        String rendered = signer.render(playlist, "https://minio.test/landfall/media/x/stream.ts?X-Amz-Signature=abc");

        assertTrue(rendered.contains("https://minio.test/landfall/media/x/stream.ts?X-Amz-Signature=abc"));
        assertTrue(rendered.contains("#EXT-X-BYTERANGE:2048@0"), "其余行必须原样保留");
        assertFalse(rendered.contains("\nstream.ts"), "相对 URI 行必须被替换");
    }

    private static MediaPlaylistSigner signer(String playlistSecret) {
        return new MediaPlaylistSigner(new MediaTranscodeProperties("", playlistSecret, 5, 3, 10, 65536));
    }

    private static String flipLastChar(String value) {
        char last = value.charAt(value.length() - 1);
        char replacement = last == 'a' ? 'b' : 'a';
        return value.substring(0, value.length() - 1) + replacement;
    }

    private record Query(long expiresAt, String signature) {

        static Query parse(String path) {
            String query = URI.create(path).getRawQuery();
            long exp = 0L;
            String sig = "";
            for (String pair : query.split("&")) {
                String[] kv = pair.split("=", 2);
                if ("exp".equals(kv[0])) {
                    exp = Long.parseLong(kv[1]);
                } else if ("sig".equals(kv[0])) {
                    sig = kv[1];
                }
            }
            return new Query(exp, sig);
        }
    }
}
