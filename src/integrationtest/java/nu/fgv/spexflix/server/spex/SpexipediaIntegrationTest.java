/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nu.fgv.spexflix.server.spex;

import nu.fgv.spexflix.server.AbstractIntegrationTest;
import nu.fgv.spexflix.server.config.CacheConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.util.LinkedMultiValueMap;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spexflix and Spexipedia: what Spexipedia's service account reads with {@code SPEXIPEDIA}, its notifications and the
 * change feed.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class SpexipediaIntegrationTest extends AbstractIntegrationTest {

    private static final String SPEXIPEDIA_SERVICE = "fgv-spexipedia-service";
    private static final String VIDEOS = "query($spex: [ID!]!) { spexipediaVideos(spexIds: $spex) { id title spexId } }";

    @TempDir
    private Path folder;
    @Autowired
    private CacheManager cacheManager;
    @Autowired
    private SpexipediaSync sync;
    @Autowired
    private Clock clock;

    @Test
    void spexipediaReadsThePublishedVideosOfSpex() throws Exception {
        final String published = readyVideo(folder, true);

        readyVideo(folder, false);
        graphQlWithToken(serviceToken(SPEXIPEDIA_SERVICE)).document(VIDEOS).variable("spex", List.of(SPEX_ID)).execute()
                .path("spexipediaVideos[*].id").entityList(String.class).containsExactly(published)
                .path("spexipediaVideos[0].spexId").entity(String.class).isEqualTo(SPEX_ID);
    }

    @Test
    void thisDayHasTheVideosOfSpexThatPremieredOnTodaysDate() throws Exception {
        final String published = readyVideo(folder, true);

        readyVideo(folder, false);
        SPEXIPEDIA.stubFor(post(urlEqualTo("/api/graphql"))
                .withRequestBody(containing("AllSpex"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        {"data": {"spexAll": [{"id": "00000000-0000-7000-8000-000000000001", "year": "2024", "title": "Cleopatra",
                            "revival": false, "retired": false, "parent": null, "poster": null, "category": null,
                            "page": {"premiere": "%s"}}]}}""".formatted(LocalDate.now(clock).minusYears(2)))));

        graphQl(VIEWER).document("{ thisDayVideos { id } }").execute()
                .path("thisDayVideos[*].id").entityList(String.class).containsExactly(published);

        // For participants only: gone for a member who was not active in the spex
        graphQl(EDITOR).document("mutation($id: ID!, $spex: [ID!]!) { videoUpdate(id: $id, input: {spexIds: $spex, participantsOnly: true}) { id } }")
                .variables(Map.of("id", published, "spex", List.of(SPEX_ID))).execute().errors().verify();
        graphQl(VIEWER).document("{ thisDayVideos { id } }").execute().path("thisDayVideos").entityList(Object.class).hasSize(0);
        graphQl(EDITOR).document("{ thisDayVideos { id } }").execute()
                .path("thisDayVideos[*].id").entityList(String.class).containsExactly(published);
        expectError(graphQl(NO_ACCESS).document("{ thisDayVideos { id } }").execute(), "FORBIDDEN");
    }

    @Test
    void thisDayIsEmptyWhileSpexipediaIsDown() throws Exception {
        readyVideo(folder, true);
        spexipediaDown();

        graphQl(VIEWER).document("{ thisDayVideos { id } }").execute().path("thisDayVideos").entityList(Object.class).hasSize(0);
    }

    @Test
    void spexipediaGetsSignedPlaybackOfAListedVideoOnly() throws Exception {
        final String published = readyVideo(folder, true);
        final String unpublished = readyVideo(folder, false);
        final String query = "query($id: ID!) { spexipediaVideo(id: $id) { id title durationMs chapters { title } playback { masterUrl expiresAt } } }";

        graphQlWithToken(serviceToken(SPEXIPEDIA_SERVICE)).document(query).variable("id", published).execute()
                .path("spexipediaVideo.id").entity(String.class).isEqualTo(published)
                .path("spexipediaVideo.playback.masterUrl").entity(String.class).satisfies(url ->
                        assertThat(url).contains("/v/").contains(published).endsWith("/master.m3u8"));
        graphQlWithToken(serviceToken(SPEXIPEDIA_SERVICE)).document(query).variable("id", unpublished).execute()
                .path("spexipediaVideo").valueIsNull();
        expectError(graphQl(EDITOR).document(query).variable("id", published).execute(), "FORBIDDEN");
    }

    @Test
    void anUploadedGifPosterKeepsItsTypeForSpexipediaAndTheApi() throws Exception {
        final String videoId = readyVideo(folder, true);
        final LinkedMultiValueMap<String, Object> form = new LinkedMultiValueMap<>();

        form.add("file", new ByteArrayResource(new byte[]{'G', 'I', 'F', '8', '9', 'a', 1, 0, 1, 0, 0, 0, 0}) {
            @Override
            public String getFilename() {
                return "poster.gif";
            }
        });
        assertThat(http().post().uri("/api/videos/{id}/poster", videoId)
                .header(HttpHeaders.AUTHORIZATION, token(EDITOR))
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve().toBodilessEntity().getStatusCode().is2xxSuccessful()).isTrue();

        final ResponseEntity<byte[]> poster = http().get().uri("/api/videos/{id}/poster", videoId)
                .header(HttpHeaders.AUTHORIZATION, token(VIEWER))
                .retrieve().toEntity(byte[].class);

        assertThat(poster.getHeaders().getContentType()).hasToString("image/gif");
        graphQlWithToken(serviceToken(SPEXIPEDIA_SERVICE))
                .document("query($id: ID!) { spexipediaVideo(id: $id) { posterUrl } }").variable("id", videoId).execute()
                .path("spexipediaVideo.posterUrl").entity(String.class).satisfies(url ->
                        assertThat(url).contains(videoId).endsWith("/poster-uploaded.gif"));
    }

    @Test
    void anUploadedTiffPosterIsStoredAndServedAsAPng() throws Exception {
        final String videoId = readyVideo(folder, true);
        final LinkedMultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        final java.io.ByteArrayOutputStream tiff = new java.io.ByteArrayOutputStream();

        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(3, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "tiff", tiff);
        form.add("file", new ByteArrayResource(tiff.toByteArray()) {
            @Override
            public String getFilename() {
                return "poster.tiff";
            }
        });
        assertThat(http().post().uri("/api/videos/{id}/poster", videoId)
                .header(HttpHeaders.AUTHORIZATION, token(EDITOR))
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve().toBodilessEntity().getStatusCode().is2xxSuccessful()).isTrue();

        final ResponseEntity<byte[]> poster = http().get().uri("/api/videos/{id}/poster", videoId)
                .header(HttpHeaders.AUTHORIZATION, token(VIEWER))
                .retrieve().toEntity(byte[].class);

        assertThat(poster.getHeaders().getContentType()).hasToString("image/png");
        graphQlWithToken(serviceToken(SPEXIPEDIA_SERVICE))
                .document("query($id: ID!) { spexipediaVideo(id: $id) { posterUrl } }").variable("id", videoId).execute()
                .path("spexipediaVideo.posterUrl").entity(String.class).satisfies(url ->
                        assertThat(url).contains(videoId).endsWith("/poster-uploaded.png"));
    }

    @Test
    void anUploadedSvgPosterIsKeptAsAVector() throws Exception {
        final String videoId = readyVideo(folder, true);
        final LinkedMultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        final byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 2 3\"><rect width=\"2\" height=\"3\" style=\"fill: red\"/></svg>"
                .getBytes(StandardCharsets.UTF_8);

        form.add("file", new ByteArrayResource(svg) {
            @Override
            public String getFilename() {
                return "poster.svg";
            }
        });
        assertThat(http().post().uri("/api/videos/{id}/poster", videoId)
                .header(HttpHeaders.AUTHORIZATION, token(EDITOR))
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve().toBodilessEntity().getStatusCode().is2xxSuccessful()).isTrue();

        final ResponseEntity<byte[]> poster = http().get().uri("/api/videos/{id}/poster", videoId)
                .header(HttpHeaders.AUTHORIZATION, token(VIEWER))
                .retrieve().toEntity(byte[].class);

        assertThat(poster.getHeaders().getContentType()).hasToString("image/svg+xml");
        assertThat(poster.getHeaders().getFirst("Content-Security-Policy")).isEqualTo("default-src 'none'; style-src 'unsafe-inline'; sandbox");
        assertThat(poster.getBody()).isEqualTo(svg);
        graphQlWithToken(serviceToken(SPEXIPEDIA_SERVICE))
                .document("query($id: ID!) { spexipediaVideo(id: $id) { posterUrl } }").variable("id", videoId).execute()
                .path("spexipediaVideo.posterUrl").entity(String.class).satisfies(url ->
                        assertThat(url).contains(videoId).endsWith("/poster-uploaded.svg"));
    }

    @Test
    void aVideoWithoutAPosterOfItsOwnShowsTheSpexPosterAsSvgWhenItIsOne() {
        final String videoId = graphQl(EDITOR)
                .document("mutation { videoCreate(input: {spexIds: [\"00000000-0000-7000-8000-000000000001\"]}) { id } }")
                .execute().path("videoCreate.id").entity(String.class).get();
        final String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 2 3\"><rect width=\"2\" height=\"3\"/></svg>";

        SPEXIPEDIA.stubFor(post(urlEqualTo("/api/graphql"))
                .withRequestBody(containing("SpexById"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        {"data": {"spex": {"id": "%1$s", "year": "2024", "title": "Cleopatra", "revival": false, "retired": false,
                                           "parent": null, "category": null,
                                           "poster": {"pageJpegUrl": "%2$s/media/images/p/page.jpg", "svgUrl": "%2$s/media/images/p/image.svg"}}}}"""
                        .formatted(SPEX_ID, SPEXIPEDIA.baseUrl()))));
        SPEXIPEDIA.stubFor(get("/media/images/p/image.svg")
                .willReturn(aResponse().withHeader("Content-Type", "image/svg+xml").withBody(svg)));
        SPEXIPEDIA.stubFor(get("/media/images/p/page.jpg")
                .willReturn(aResponse().withHeader("Content-Type", "image/jpeg")
                        .withBody(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0})));
        Objects.requireNonNull(cacheManager.getCache(CacheConfig.SPEX_POSTERS)).clear();

        final ResponseEntity<byte[]> poster = http().get().uri("/api/videos/{id}/poster", videoId)
                .header(HttpHeaders.AUTHORIZATION, token(EDITOR))
                .retrieve().toEntity(byte[].class);

        assertThat(poster.getHeaders().getContentType()).hasToString("image/svg+xml");
        assertThat(poster.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(poster.getHeaders().getFirst("Content-Security-Policy")).isEqualTo("default-src 'none'; style-src 'unsafe-inline'; sandbox");
        assertThat(new String(Objects.requireNonNull(poster.getBody()), StandardCharsets.UTF_8)).isEqualTo(svg);
    }

    @Test
    void onlySpexipediaReadsItsLinks() {
        expectError(graphQl(EDITOR).document(VIDEOS).variable("spex", List.of(SPEX_ID)).execute(), "FORBIDDEN");
        expectError(graphQlWithToken(spexifyServiceToken()).document(VIDEOS).variable("spex", List.of(SPEX_ID)).execute(), "FORBIDDEN");
    }

    @Test
    void spexipediaNotifiesWithItsServiceAccountOnly() {
        notify(serviceToken(SPEXIPEDIA_SERVICE)).expectStatus().isAccepted();
        notify(token(ADMIN)).expectStatus().isForbidden();
        notify(null).expectStatus().isUnauthorized();
    }

    private WebTestClient.ResponseSpec notify(final String token) {
        return WebTestClient.bindToServer().baseUrl("http://localhost:" + localPort).build()
                .post().uri("/api/sync/notify")
                .headers(headers -> {
                    if (token != null) {
                        headers.set(HttpHeaders.AUTHORIZATION, token);
                    }
                })
                .exchange();
    }

    @Test
    void theFeedKeepsTheCopiesCurrentAndMovesMergedReferences() throws Exception {
        final String videoId = readyVideo(folder, false);
        final UUID spex = UUID.fromString(SPEX_ID);
        final UUID category = UUID.fromString("00000000-0000-7000-8000-000000000001");
        final UUID other = UUID.fromString("00000000-0000-7000-8000-000000000005");

        sync.applyAll(List.of(
                new FeedChange("1", "SPEX_CATEGORY", category, "UPSERT", null, new FeedChange.SpexCategory(category, "Chalmersspexet!"), null),
                new FeedChange("2", "SPEX", spex, "UPSERT", null, null, new FeedChange.Spex(spex, "2025", "Kleopatra", category, null, false))));

        graphQl(EDITOR).document("query($id: ID!) { video(id: $id) { spex { title year categoryName } } }")
                .variable("id", videoId).execute()
                .path("video.spex[0].title").entity(String.class).isEqualTo("Kleopatra")
                .path("video.spex[0].year").entity(Integer.class).isEqualTo(2025)
                .path("video.spex[0].categoryName").entity(String.class).isEqualTo("Chalmersspexet!");

        sync.applyAll(List.of(new FeedChange("3", "SPEX", spex, "MERGE", other, null, null)));
        assertThat(jdbcClient.sql("SELECT spex_id FROM video_spex").query(String.class).single()).isEqualTo(other.toString());

        // An video about both spex names the surviving one once, and the positions close up
        final UUID third = UUID.fromString("00000000-0000-7000-8000-000000000006");
        final UUID duplicate = UUID.fromString("00000000-0000-7000-8000-000000000007");

        jdbcClient.sql("""
                        INSERT INTO video_spex (video_id, position, spex_id, title)
                        SELECT video_id, position + 1, :duplicate, 'Dubblett' FROM video_spex WHERE spex_id = :other""")
                .param("duplicate", duplicate.toString()).param("other", other.toString()).update();
        jdbcClient.sql("""
                        INSERT INTO video_spex (video_id, position, spex_id, title)
                        SELECT video_id, position + 2, :third, 'Tredje' FROM video_spex WHERE spex_id = :other""")
                .param("third", third.toString()).param("other", other.toString()).update();
        sync.applyAll(List.of(new FeedChange("9", "SPEX", duplicate, "MERGE", other, null, null)));
        assertThat(jdbcClient.sql("SELECT spex_id FROM video_spex ORDER BY position").query(String.class).list())
                .containsExactly(other.toString(), third.toString());
        assertThat(jdbcClient.sql("SELECT MAX(position) - MIN(position) FROM video_spex").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aChangeThatKeepsFailingIsSkippedAndTheFeedGoesOn() {
        final String before = jdbcClient.sql("SELECT cursor_value FROM spexipedia_sync WHERE id = 1").query(String.class).optional().orElse(null);
        final UUID category = UUID.fromString("00000000-0000-7000-8000-0000000000e1");
        // A change without its record cannot be applied, however often it is tried
        final FeedChange broken = new FeedChange("9001", "SPEX", UUID.fromString("00000000-0000-7000-8000-0000000000e2"), "UPSERT", null, null, null);
        final FeedChange fine = new FeedChange("9002", "SPEX_CATEGORY", category, "UPSERT", null,
                new FeedChange.SpexCategory(category, "Efter den trasiga"), null);
        final FeedChange.Page page = new FeedChange.Page(List.of(broken, fine), "9002", false);

        try {
            for (int attempt = 1; attempt < SpexipediaSync.MAX_ATTEMPTS; attempt++) {
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> sync.applyPage(page, "9002")).isInstanceOf(RuntimeException.class);
                assertThat(jdbcClient.sql("SELECT COUNT(*) FROM spexipedia_category WHERE id = :id").param("id", category.toString())
                        .query(Integer.class).single()).isZero();
            }
            sync.applyPage(page, "9002");

            assertThat(jdbcClient.sql("SELECT cursor_value FROM spexipedia_sync WHERE id = 1").query(String.class).single()).isEqualTo("9002");
            assertThat(jdbcClient.sql("SELECT name FROM spexipedia_category WHERE id = :id").param("id", category.toString())
                    .query(String.class).single()).isEqualTo("Efter den trasiga");
            graphQl(ADMIN).document("{ spexipediaSync { skipped { sequence kind change id error } } }").execute()
                    .path("spexipediaSync.skipped[0].sequence").entity(String.class).isEqualTo("9001")
                    .path("spexipediaSync.skipped[0].kind").entity(String.class).isEqualTo("SPEX")
                    .path("spexipediaSync.skipped[0].change").entity(String.class).isEqualTo("UPSERT");
            expectError(graphQl(EDITOR).document("{ spexipediaSync { lastError } }").execute(), "FORBIDDEN");
        } finally {
            jdbcClient.sql("DELETE FROM spexipedia_sync_skipped").update();
            jdbcClient.sql("DELETE FROM spexipedia_category WHERE id = :id").param("id", category.toString()).update();
            jdbcClient.sql("UPDATE spexipedia_sync SET cursor_value = :cursor, failing_sequence = NULL, failing_attempts = 0 WHERE id = 1")
                    .param("cursor", before).update();
        }
    }
}
