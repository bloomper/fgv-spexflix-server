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

package nu.fgv.spexflix.server.video;

import nu.fgv.spexflix.server.AbstractIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

/**
 * Changing the order of what is kept in one: a collection's videos, a video's spex, credits, chapters and subtitles, and
 * a playlist's items. Against MySQL, since it is the unique keys of the tables that decide whether a new order can be
 * saved over the old one.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class OrderIntegrationTest extends AbstractIntegrationTest {

    /** A list of A, B, C and D is saved in each of these orders; E is new. */
    private static final String ORDERS = """
            swap two,              BACD
            swap the ends,         DBCA
            last to the front,     DABC
            first to the end,      BCDA
            reversed,              DCBA
            new in the front,      EABCD
            new in the middle,     ABECD
            first removed,         BCD
            middle removed,        ACD
            removed and swapped,   DAB
            replaced in the front, EBCD
            unchanged,             ABCD
            emptied,               ''""";

    private final List<String> videos = new ArrayList<>();

    @BeforeEach
    void fiveVideos() {
        for (final String title : List.of("A", "B", "C", "D", "E")) {
            videos.add(video(title, List.of()));
        }
    }

    private String video(final String title, final List<String> spexIds) {
        return graphQl(EDITOR).document("mutation($title: String!, $spex: [ID!]!) { videoCreate(input: {title: $title, spexIds: $spex}) { id } }")
                .variables(Map.of("title", title, "spex", spexIds)).execute()
                .path("videoCreate.id").entity(String.class).get();
    }

    private static List<String> letters(final String order) {
        return order.isEmpty() ? List.of() : Arrays.asList(order.split(""));
    }

    private List<String> videosOf(final String order) {
        return letters(order).stream().map(letter -> videos.get("ABCDE".indexOf(letter))).toList();
    }

    private String collectionOfFour() {
        return graphQl(EDITOR).document("mutation($ids: [ID!]!) { collectionCreate(input: {title: \"Alla år\", videoIds: $ids}) { id } }")
                .variable("ids", videosOf("ABCD")).execute()
                .path("collectionCreate.id").entity(String.class).get();
    }

    private void expectCollection(final String id, final String order) {
        graphQl(EDITOR).document("query($id: ID!) { collection(id: $id) { videos { id } } }").variable("id", id).execute()
                .path("collection.videos[*].id").entityList(String.class).isEqualTo(videosOf(order));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(textBlock = ORDERS)
    void aCollectionsVideos(final String change, final String order) {
        final String id = collectionOfFour();

        graphQl(EDITOR).document("mutation($id: ID!, $ids: [ID!]!) { collectionUpdate(id: $id, input: {title: \"Alla år\", videoIds: $ids}) { videos { id } } }")
                .variables(Map.of("id", id, "ids", videosOf(order))).execute()
                .path("collectionUpdate.videos[*].id").entityList(String.class).isEqualTo(videosOf(order));
        expectCollection(id, order);
    }

    @ParameterizedTest(name = "{0} split off")
    @CsvSource({"A, BCD", "B, ACD", "AB, CD", "AC, BD", "D, ABC"})
    void aCollectionKeepsTheOrderOfWhatASplitLeaves(final String moved, final String left) {
        final String id = collectionOfFour();

        graphQl(EDITOR).document("mutation($id: ID!, $ids: [ID!]!) { collectionSplit(id: $id, videoIds: $ids, title: \"Ny\") { videos { id } } }")
                .variables(Map.of("id", id, "ids", videosOf(moved))).execute()
                .path("collectionSplit.videos[*].id").entityList(String.class).isEqualTo(videosOf(moved));
        expectCollection(id, left);
    }

    @Test
    void aCollectionIsReorderedAndMergedAfterAVideoWasDeletedForGood() {
        final String id = collectionOfFour();
        final String other = graphQl(EDITOR).document("mutation($ids: [ID!]!) { collectionCreate(input: {title: \"Mer\", videoIds: $ids}) { id } }")
                .variable("ids", videosOf("AE")).execute().path("collectionCreate.id").entity(String.class).get();

        graphQl(ADMIN).document("mutation($id: ID!) { videoTrash(id: $id) { id } videoDelete(id: $id) }")
                .variable("id", videos.get(1)).execute().errors().verify();
        graphQl(EDITOR).document("mutation($t: ID!, $s: [ID!]!) { collectionsMerge(targetId: $t, sourceIds: $s) { added } }")
                .variables(Map.of("t", id, "s", List.of(other))).execute()
                .path("collectionsMerge.added").entity(Integer.class).isEqualTo(1);
        expectCollection(id, "ACDE");
        graphQl(EDITOR).document("mutation($id: ID!, $ids: [ID!]!) { collectionUpdate(id: $id, input: {title: \"Alla år\", videoIds: $ids}) { id } }")
                .variables(Map.of("id", id, "ids", videosOf("EDCA"))).execute().errors().verify();
        expectCollection(id, "EDCA");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(textBlock = ORDERS)
    void aVideosSpex(final String change, final String order) {
        // Any spex asked for by id exists
        for (final String letter : letters("ABCDE")) {
            SPEXIPEDIA.stubFor(post(urlEqualTo("/api/graphql")).withRequestBody(containing(spexId(letter))).atPriority(1)
                    .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                            {"data": {"spex": {"id": "%s", "year": "2024", "title": "%s", "revival": false, "retired": false,
                                               "parent": null, "poster": null, "category": null}}}""".formatted(spexId(letter), letter))));
        }

        final String id = video("Jubileet", letters("ABCD").stream().map(OrderIntegrationTest::spexId).toList());

        graphQl(EDITOR).document("mutation($id: ID!, $spex: [ID!]!) { videoUpdate(id: $id, input: {title: \"Jubileet\", spexIds: $spex}) { id } }")
                .variables(Map.of("id", id, "spex", letters(order).stream().map(OrderIntegrationTest::spexId).toList())).execute().errors().verify();
        graphQl(EDITOR).document("query($id: ID!) { video(id: $id) { spex { title } } }").variable("id", id).execute()
                .path("video.spex[*].title").entityList(String.class).isEqualTo(letters(order));
    }

    private static String spexId(final String letter) {
        return "00000000-0000-7000-8000-0000000000f" + "ABCDE".indexOf(letter);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(textBlock = ORDERS)
    void aVideosCredits(final String change, final String order) {
        final String set = "mutation($id: ID!, $credits: [CreditInput!]!) { creditsSet(videoId: $id, credits: $credits) { id } }";

        graphQl(EDITOR).document(set).variables(Map.of("id", videos.getFirst(), "credits", credits("ABCD"))).execute().errors().verify();
        graphQl(EDITOR).document(set).variables(Map.of("id", videos.getFirst(), "credits", credits(order))).execute().errors().verify();
        graphQl(EDITOR).document("query($id: ID!) { video(id: $id) { credits { name } } }").variable("id", videos.getFirst()).execute()
                .path("video.credits[*].name").entityList(String.class).isEqualTo(letters(order));
    }

    private static List<Map<String, String>> credits(final String order) {
        return letters(order).stream().map(name -> Map.of("name", name)).toList();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(textBlock = ORDERS)
    void aVideosChapters(final String change, final String order) {
        final String set = "mutation($id: ID!, $chapters: [ChapterInput!]!) { chaptersSet(videoId: $id, chapters: $chapters) { id } }";

        graphQl(EDITOR).document(set).variables(Map.of("id", videos.getFirst(), "chapters", chapters("ABCD"))).execute().errors().verify();
        graphQl(EDITOR).document(set).variables(Map.of("id", videos.getFirst(), "chapters", chapters(order))).execute().errors().verify();
        graphQl(EDITOR).document("query($id: ID!) { video(id: $id) { chapters { title } } }").variable("id", videos.getFirst()).execute()
                .path("video.chapters[*].title").entityList(String.class).isEqualTo(letters(order));
    }

    private static List<Map<String, Object>> chapters(final String order) {
        final List<Map<String, Object>> chapters = new ArrayList<>();

        letters(order).forEach(title -> chapters.add(Map.of("title", title, "startSeconds", chapters.size() * 10)));
        return chapters;
    }

    @Test
    void aVideosSubtitlesAreReplacedAndAddedAgain() {
        for (final String language : List.of("sv", "en", "sv")) {
            uploadSubtitles(language);
        }
        graphQl(EDITOR).document("mutation($id: ID!) { subtitleRemove(videoId: $id, language: \"sv\") { id } }").variable("id", videos.getFirst())
                .execute().errors().verify();
        uploadSubtitles("sv");
        graphQl(EDITOR).document("query($id: ID!) { video(id: $id) { subtitles { language } } }").variable("id", videos.getFirst()).execute()
                .path("video.subtitles[*].language").entityList(String.class).hasSize(2).contains("sv", "en");
    }

    private void uploadSubtitles(final String language) {
        final MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();

        form.add("file", new ByteArrayResource("WEBVTT\n\n00:00:01.000 --> 00:00:04.500\nOuvertyr\n".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "text.vtt";
            }
        });
        form.add("language", language);
        form.add("label", language);
        http().post().uri("/api/videos/{id}/subtitles", videos.getFirst()).header(HttpHeaders.AUTHORIZATION, token(EDITOR))
                .contentType(MediaType.MULTIPART_FORM_DATA).body(form).retrieve().toBodilessEntity();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"BACD", "DBCA", "DABC", "BCDA", "DCBA", "ABCD"})
    void aPlaylistsItems(final String order) {
        final String playlist = graphQl(EDITOR).document("mutation { playlistCreate(input: {name: \"Bäst\"}) { id } }").execute()
                .path("playlistCreate.id").entity(String.class).get();

        jdbcClient.sql("UPDATE video SET status = 'READY', published = 1").update();
        for (final String video : videosOf("ABCD")) {
            graphQl(EDITOR).document("mutation($p: ID!, $v: ID!) { playlistAddItem(playlistId: $p, videoId: $v) { id } }")
                    .variables(Map.of("p", playlist, "v", video)).execute().errors().verify();
        }

        final List<String> items = graphQl(EDITOR).document("query($id: ID!) { playlist(id: $id) { items { id } } }").variable("id", playlist).execute()
                .path("playlist.items[*].id").entityList(String.class).get();

        graphQl(EDITOR).document("mutation($p: ID!, $ids: [ID!]!) { playlistReorder(playlistId: $p, itemIds: $ids) { id } }")
                .variables(Map.of("p", playlist, "ids", letters(order).stream().map(letter -> items.get("ABCD".indexOf(letter))).toList()))
                .execute().errors().verify();
        expectPlaylist(playlist, order);

        // Taking out the first one closes the gap
        graphQl(EDITOR).document("mutation($p: ID!, $i: ID!) { playlistRemoveItem(playlistId: $p, itemId: $i) { id } }")
                .variables(Map.of("p", playlist, "i", items.get("ABCD".indexOf(order.charAt(0))))).execute().errors().verify();
        expectPlaylist(playlist, order.substring(1));
    }

    private void expectPlaylist(final String id, final String order) {
        graphQl(EDITOR).document("query($id: ID!) { playlist(id: $id) { items { video { id } } } }").variable("id", id).execute()
                .path("playlist.items[*].video.id").entityList(String.class).isEqualTo(videosOf(order));
    }
}
