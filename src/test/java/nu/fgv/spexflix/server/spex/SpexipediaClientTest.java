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

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.graphql.client.HttpSyncGraphQlClient;
import org.springframework.web.client.RestClient;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static nu.fgv.spexflix.server.util.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Reading spex, posters and the change feed from Spexipedia.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class SpexipediaClientTest {

    // Bound to 127.0.0.1: bound to every address, it may get a port that another program listens on there, which then
    // gets the requests
    private final WireMockServer spexipedia = new WireMockServer(options().bindAddress("127.0.0.1").dynamicPort().http2PlainDisabled(true));
    private SpexipediaClient client;

    @BeforeEach
    void setUp() {
        spexipedia.start();
        client = new SpexipediaClient(HttpSyncGraphQlClient.create(RestClient.create(spexipedia.baseUrl() + "/api/graphql")),
                RestClient.create());
    }

    @AfterEach
    void tearDown() {
        spexipedia.stop();
    }

    private void graphql(final String operation, final String body) {
        spexipedia.stubFor(post(urlEqualTo("/api/graphql")).withRequestBody(containing(operation))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(body)));
    }

    @Test
    void readsOriginalsAndRevivalsWithTheirCategoriesYearsAndPosters() {
        graphql("AllSpex", """
                {"data": {"spexAll": [
                    {"id": "00000000-0000-7000-8000-000000000001", "year": "1975", "title": "Nobel", "revival": false, "retired": false,
                     "parent": null, "category": {"id": "00000000-0000-7000-8000-000000000003", "name": "Chalmersspexet"},
                     "poster": {"pageJpegUrl": "https://spexipedia.test/media/images/x/page.jpg", "svgUrl": "https://spexipedia.test/media/images/x/image.svg"},
                     "page": {"premiere": "1975-02-14"}},
                    {"id": "00000000-0000-7000-8000-000000000002", "year": "okänt", "title": "Nobel", "revival": true, "retired": true,
                     "parent": {"id": "00000000-0000-7000-8000-000000000001"}, "category": null, "poster": null, "page": null}]}}""");

        assertThat(client.allSpex()).containsExactly(
                new SpexDto(uuid(1), "Nobel", 1975, false, null, uuid(3), "Chalmersspexet", false, "https://spexipedia.test/media/images/x/page.jpg",
                        "https://spexipedia.test/media/images/x/image.svg", "1975-02-14"),
                new SpexDto(uuid(2), "Nobel", null, true, uuid(1), null, null, true, null, null, null));
    }

    @Test
    void aSpexThatDoesNotExistIsEmptyButErrorsFail() {
        graphql("SpexById", """
                {"data": {"spex": null}}""");
        assertThat(client.spexById(uuid(9))).isEmpty();

        spexipedia.resetAll();
        graphql("SpexById", """
                {"data": null, "errors": [{"message": "Forbidden", "extensions": {"classification": "FORBIDDEN"}}]}""");
        assertThatThrownBy(() -> client.spexById(uuid(9))).isInstanceOf(SpexipediaClient.SpexipediaCallException.class);
    }

    @Test
    void anUnreachableSpexipediaFails() {
        spexipedia.stubFor(post(urlEqualTo("/api/graphql")).willReturn(aResponse().withStatus(503)));

        assertThatThrownBy(() -> client.allSpex()).isInstanceOf(SpexipediaClient.SpexipediaCallException.class);
    }

    @Test
    void aPosterIsReadFromItsPublicAddressAndAMissingOneIsEmpty() {
        graphql("SpexById", """
                {"data": {"spex": {"id": "00000000-0000-7000-8000-000000000001", "year": "1975", "title": "Nobel", "revival": false,
                    "retired": false, "parent": null, "category": null, "poster": {"pageJpegUrl": "%s/media/p.jpg", "svgUrl": null}}}}""".formatted(spexipedia.baseUrl()));
        spexipedia.stubFor(get(urlEqualTo("/media/p.jpg")).willReturn(aResponse().withHeader("Content-Type", "image/jpeg").withBody(new byte[]{1, 2})));

        assertThat(client.poster(uuid(1))).hasValueSatisfying(poster -> {
            assertThat(poster.content()).containsExactly(1, 2);
            assertThat(poster.contentType()).isEqualTo("image/jpeg");
        });

        spexipedia.resetAll();
        graphql("SpexById", """
                {"data": {"spex": {"id": "00000000-0000-7000-8000-000000000001", "year": "1975", "title": "Nobel", "revival": false,
                    "retired": false, "parent": null, "category": null, "poster": null}}}""");
        assertThat(client.poster(uuid(1))).isEmpty();
    }

    private void svgPoster(final String svg, final String contentType) {
        graphql("SpexById", """
                {"data": {"spex": {"id": "00000000-0000-7000-8000-000000000001", "year": "1975", "title": "Nobel", "revival": false,
                    "retired": false, "parent": null, "category": null,
                    "poster": {"pageJpegUrl": "%1$s/media/page.jpg", "svgUrl": "%1$s/media/image.svg"}}}}""".formatted(spexipedia.baseUrl()));
        spexipedia.stubFor(get(urlEqualTo("/media/page.jpg")).willReturn(aResponse().withHeader("Content-Type", "image/jpeg").withBody(new byte[]{1, 2})));
        spexipedia.stubFor(get(urlEqualTo("/media/image.svg")).willReturn(aResponse().withHeader("Content-Type", contentType).withBody(svg)));
    }

    @Test
    void anSvgPosterIsPreferredAndServedAsSvg() {
        svgPoster("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1 1\"><rect width=\"1\" height=\"1\"/></svg>", "text/plain");

        assertThat(client.poster(uuid(1))).hasValueSatisfying(poster -> {
            assertThat(new String(poster.content(), java.nio.charset.StandardCharsets.UTF_8)).startsWith("<svg");
            assertThat(poster.contentType()).isEqualTo("image/svg+xml");
        });
    }

    @Test
    void anSvgPosterThatBreaksTheSvgRulesOrCannotBeReadGivesTheJpeg() {
        svgPoster("<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>", "image/svg+xml");
        assertThat(client.poster(uuid(1))).hasValueSatisfying(poster -> assertThat(poster.contentType()).isEqualTo("image/jpeg"));

        spexipedia.resetAll();
        svgPoster("not an svg", "image/svg+xml");
        assertThat(client.poster(uuid(1))).hasValueSatisfying(poster -> assertThat(poster.contentType()).isEqualTo("image/jpeg"));

        spexipedia.resetAll();
        svgPoster("", "image/svg+xml");
        spexipedia.stubFor(get(urlEqualTo("/media/image.svg")).willReturn(aResponse().withStatus(404)));
        assertThat(client.poster(uuid(1))).hasValueSatisfying(poster -> assertThat(poster.contentType()).isEqualTo("image/jpeg"));
    }

    @Test
    void theFeedIsReadAfterTheCursor() {
        graphql("baseDataChanges", """
                {"data": {"baseDataChanges": {"cursor": "7", "hasMore": false, "changes": [
                    {"sequence": "7", "kind": "SPEX", "id": "00000000-0000-7000-8000-000000000001", "change": "UPSERT", "mergedIntoId": null,
                     "spexCategory": null, "spex": {"id": "00000000-0000-7000-8000-000000000001", "year": "1975", "title": "Nobel!",
                     "categoryId": null, "parentId": null, "retired": false}}]}}}""");

        final FeedChange.Page page = client.changes("6");

        assertThat(page.cursor()).isEqualTo("7");
        assertThat(page.changes()).singleElement().satisfies(change -> assertThat(change.spex().title()).isEqualTo("Nobel!"));
    }
}
