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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * A video from upload to watching: an editor creates it on a spex and uploads its file with tus, the worker processes
 * it into HLS with ffmpeg, and a viewer plays it from signed addresses, with progress and a watch list.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class VideoIntegrationTest extends AbstractIntegrationTest {

    private static final Pattern PLAYBACK = Pattern.compile("https://media\\.spexflix\\.test/v/(\\d+)/([A-Za-z0-9_-]+)/([0-9a-f-]{36})/(\\d+)/master\\.m3u8");

    @TempDir
    private Path folder;

    @Test
    void aVideoGoesFromUploadToViewers() throws Exception {
        final String videoId = readyVideo(folder, false);

        graphQl(VIEWER).document("{ videos { id } }").execute().path("videos").entityList(Object.class).hasSize(0);

        final var processed = graphQl(EDITOR)
                .document("query($id: ID!) { video(id: $id) { id title year hasThumbnails renditions { height } } }")
                .variable("id", videoId)
                .execute()
                .path("video.title").entity(String.class).isEqualTo("Cleopatra")
                .path("video.year").entity(Integer.class).isEqualTo(2024)
                .path("video.hasThumbnails").entity(Boolean.class).isEqualTo(true)
                .path("video.renditions[*].height").entityList(Integer.class).containsExactly(240);
        final String uuid = processed.path("video.id").entity(String.class).get();

        graphQl(EDITOR).document("mutation($id: ID!) { videoPublish(id: $id, published: true) { published } }").variable("id", videoId).execute();

        final String masterUrl = graphQl(VIEWER)
                .document("query($id: ID!) { playback(videoId: $id) { masterUrl thumbnailsUrl expiresAt } }")
                .variable("id", videoId)
                .execute()
                .path("playback.thumbnailsUrl").hasValue()
                .path("playback.masterUrl").entity(String.class).get();
        final Matcher matcher = PLAYBACK.matcher(masterUrl);

        assertThat(matcher.matches()).as(masterUrl).isTrue();
        assertThat(matcher.group(3)).isEqualTo(uuid);
        // The signature nginx's secure_link checks: base64url(md5("<expires><uuid> <key>"))
        assertThat(matcher.group(2)).isEqualTo(Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("MD5")
                .digest((matcher.group(1) + uuid + " integration-test-signing-key").getBytes(StandardCharsets.UTF_8))));
        assertThat(MEDIA.resolve("hls").resolve(uuid).resolve(matcher.group(4)).resolve("master.m3u8")).exists();
        try (var files = Files.list(MEDIA.resolve("originals").resolve(uuid))) {
            assertThat(files.map(file -> file.getFileName().toString())).anyMatch(name -> name.startsWith("original."));
        }
    }

    @Test
    void aVideoForParticipantsIsSeenByMembersActiveInItsSpexAndEditorsOnly() throws Exception {
        final String videoId = readyVideo(folder, true);
        final String query = "query($id: ID!) { videos { id } video(id: $id) { id participantsOnly } years }";

        graphQl(EDITOR).document("mutation($id: ID!, $spex: ID!) { videoUpdate(id: $id, input: {spexIds: [$spex], participantsOnly: true}) { participantsOnly } }")
                .variables(Map.of("id", videoId, "spex", SPEX_ID)).execute()
                .path("videoUpdate.participantsOnly").entity(Boolean.class).isEqualTo(true);

        graphQl(VIEWER).document(query).variable("id", videoId).execute()
                .path("videos").entityList(Object.class).hasSize(0)
                .path("video").valueIsNull()
                .path("years").entityList(Object.class).hasSize(0);
        expectError(graphQl(VIEWER).document("query($id: ID!) { playback(videoId: $id) { masterUrl } }").variable("id", videoId).execute(),
                "NOT_FOUND");

        activeIn("00000000-0000-7000-8000-0000000000ff", SPEX_ID);

        graphQl(VIEWER).document(query).variable("id", videoId).execute()
                .path("videos[*].id").entityList(String.class).containsExactly(videoId)
                .path("video.participantsOnly").entity(Boolean.class).isEqualTo(true)
                .path("years").entityList(Integer.class).containsExactly(2024);
        graphQl(VIEWER).document("query($id: ID!) { playback(videoId: $id) { masterUrl } }").variable("id", videoId).execute()
                .errors().verify().path("playback.masterUrl").hasValue();

        activeIn();

        graphQl(EDITOR).document(query).variable("id", videoId).execute()
                .path("videos[*].id").entityList(String.class).containsExactly(videoId);
        // Only a video about a spex
        expectError(graphQl(EDITOR).document("mutation($id: ID!) { videoUpdate(id: $id, input: {title: \"Jubileum\", spexIds: []}) { id } }")
                .variable("id", videoId).execute(), "BAD_REQUEST");
    }

    @Test
    void aSpexareIsCreditedByIdAndShownByTheNameSpexregisterHas() throws Exception {
        final String videoId = readyVideo(folder, true);
        final String spexareId = "0190a3c4-0000-7000-8000-00000000c0de";

        SPEXIPEDIA.stubFor(post(urlEqualTo(SPEXREGISTER_GRAPHQL))
                .withRequestBody(containing("MediaSpexare"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json")
                        .withBody("{\"data\": {\"mediaSpexare\": [{\"id\": \"" + spexareId
                                + "\", \"nickname\": \"Basen\", \"name\": \"Bertil Basson\", \"firstName\": \"Bertil\", \"lastName\": \"Basson\"}]}}")));

        graphQl(EDITOR).document("""
                        mutation($id: ID!, $s: ID!) {
                            creditsSet(videoId: $id, credits: [{spexareId: $s, name: "Bertil B", role: "Regi"}, {name: "Gästartist", role: "Sång"}]) { id }
                        }""")
                .variable("id", videoId).variable("s", spexareId).execute().errors().verify();

        graphQl(VIEWER).document("query($id: ID!) { video(id: $id) { credits { name role spexareId } } }").variable("id", videoId).execute()
                .errors().verify()
                .path("video.credits[0].name").entity(String.class).isEqualTo("Bertil ”Basen” Basson")
                .path("video.credits[0].spexareId").entity(String.class).isEqualTo(spexareId)
                .path("video.credits[1].name").entity(String.class).isEqualTo("Gästartist")
                .path("video.credits[1].spexareId").valueIsNull();
        graphQl(VIEWER).document("query($s: ID!) { creditVideos(spexareId: $s) { role video { id } } creditSpexare(id: $s) { name } }")
                .variable("s", spexareId).execute().errors().verify()
                .path("creditVideos[0].video.id").entity(String.class).isEqualTo(videoId)
                .path("creditVideos[0].role").entity(String.class).isEqualTo("Regi")
                .path("creditSpexare.name").entity(String.class).isEqualTo("Bertil ”Basen” Basson");
        expectError(graphQl(VIEWER).document("{ spexareSearch(q: \"bertil\") { id } }").execute(), "FORBIDDEN");
    }

    @Test
    void viewersRateVideosAndSeeEveryonesAverage() throws Exception {
        final String videoId = readyVideo(folder, true);

        graphQl(VIEWER).document("mutation($id: ID!) { videoRate(videoId: $id, rating: 4) }").variable("id", videoId).execute().errors().verify();
        graphQl(EDITOR).document("mutation($id: ID!) { videoRate(videoId: $id, rating: 1) }").variable("id", videoId).execute().errors().verify();
        expectError(graphQl(VIEWER).document("mutation($id: ID!) { videoRate(videoId: $id, rating: 6) }").variable("id", videoId).execute(), "BAD_REQUEST");

        graphQl(VIEWER)
                .document("query($id: ID!) { video(id: $id) { myRating averageRating ratingCount } highestRated { id } }")
                .variable("id", videoId)
                .execute()
                .path("video.myRating").entity(Integer.class).isEqualTo(4)
                .path("video.averageRating").entity(Double.class).isEqualTo(2.5)
                .path("video.ratingCount").entity(Integer.class).isEqualTo(2)
                .path("highestRated[0].id").entity(String.class).isEqualTo(videoId);

        graphQl(VIEWER).document("mutation($id: ID!) { videoRate(videoId: $id, rating: 0) }").variable("id", videoId).execute().errors().verify();
        graphQl(VIEWER)
                .document("query($id: ID!) { video(id: $id) { myRating ratingCount } highestRated { id } }")
                .variable("id", videoId)
                .execute()
                .path("video.myRating").entity(Integer.class).isEqualTo(0)
                .path("video.ratingCount").entity(Integer.class).isEqualTo(1)
                .path("highestRated").entityList(Object.class).hasSize(0);
    }

    @Test
    void viewersLikeVideosAndSeeTheTopLists() throws Exception {
        final String videoId = readyVideo(folder, true);

        graphQl(VIEWER).document("mutation($id: ID!) { videoLike(videoId: $id, liked: true) videoRate(videoId: $id, rating: 5) }")
                .variable("id", videoId).execute().errors().verify();
        graphQl(EDITOR).document("mutation($id: ID!) { videoLike(videoId: $id, liked: true) }").variable("id", videoId).execute().errors().verify();

        graphQl(VIEWER)
                .document("""
                        query($id: ID!) {
                          video(id: $id) { liked likeCount }
                          likedVideos { id }
                          rated: topVideos(by: RATED) { id }
                          liked: topVideos(by: LIKED) { id }
                          sorted: videos(filter: {sort: LIKES, liked: true}) { id }
                        }""")
                .variable("id", videoId)
                .execute()
                .path("video.liked").entity(Boolean.class).isEqualTo(true)
                .path("video.likeCount").entity(Integer.class).isEqualTo(2)
                .path("likedVideos[0].id").entity(String.class).isEqualTo(videoId)
                .path("rated[0].id").entity(String.class).isEqualTo(videoId)
                .path("liked[0].id").entity(String.class).isEqualTo(videoId)
                .path("sorted[0].id").entity(String.class).isEqualTo(videoId);

        graphQl(VIEWER).document("mutation($id: ID!) { videoLike(videoId: $id, liked: false) }").variable("id", videoId).execute().errors().verify();
        graphQl(VIEWER).document("query($id: ID!) { video(id: $id) { liked likeCount } likedVideos { id } }").variable("id", videoId).execute()
                .path("video.liked").entity(Boolean.class).isEqualTo(false)
                .path("video.likeCount").entity(Integer.class).isEqualTo(1)
                .path("likedVideos").entityList(Object.class).hasSize(0);
    }

    @Test
    void viewersKeepPlaylistsOfVideosAndClips() throws Exception {
        final String videoId = readyVideo(folder, true);

        graphQl(EDITOR).document("mutation($id: ID!) { chaptersSet(videoId: $id, chapters: [{startSeconds: 0, title: \"Ouvertyr\"}, {startSeconds: 2, title: \"Final\"}]) { id } }")
                .variable("id", videoId).execute().errors().verify();

        final String playlistId = graphQl(VIEWER).document("mutation { playlistCreate(input: {name: \"Mina favoriter\", isPublic: true}) { id owned } }")
                .execute().path("playlistCreate.id").entity(String.class).get();

        graphQl(VIEWER).document("mutation($p: ID!, $v: ID!) { a: playlistAddItem(playlistId: $p, videoId: $v) { id } b: playlistAddItem(playlistId: $p, videoId: $v, startSeconds: 2) { id } }")
                .variable("p", playlistId).variable("v", videoId).execute().errors().verify();
        graphQl(VIEWER).document("query($p: ID!) { playlist(id: $p) { name itemCount items { title startSeconds video { id liked } } } }")
                .variable("p", playlistId).execute()
                .path("playlist.itemCount").entity(Integer.class).isEqualTo(2)
                .path("playlist.items[0].startSeconds").valueIsNull()
                .path("playlist.items[1].title").entity(String.class).isEqualTo("Final")
                .path("playlist.items[1].video.id").entity(String.class).isEqualTo(videoId);

        // Others can play a public playlist but not change it
        graphQl(EDITOR).document("{ playlists { name owned ownerName } }").execute()
                .path("playlists[0].owned").entity(Boolean.class).isEqualTo(false);
        expectError(graphQl(EDITOR).document("mutation($p: ID!) { playlistDelete(id: $p) }").variable("p", playlistId).execute(), "NOT_FOUND");

        graphQl(VIEWER).document("mutation($p: ID!) { playlistDelete(id: $p) }").variable("p", playlistId).execute().errors().verify();
        graphQl(VIEWER).document("{ playlists { id } }").execute().path("playlists").entityList(Object.class).hasSize(0);
    }

    @Test
    void viewersKeepTheirPlaceAndAWatchList() throws Exception {
        final String videoId = readyVideo(folder, true);

        graphQl(VIEWER).document("mutation($id: ID!) { progressSave(videoId: $id, positionSeconds: 4) }").variable("id", videoId).execute();
        graphQl(VIEWER).document("mutation($id: ID!) { watchListAdd(videoId: $id) }").variable("id", videoId).execute();

        graphQl(VIEWER)
                .document("{ continueWatching { id progressSeconds finished } watchList { id inWatchList } }")
                .execute()
                .path("continueWatching[0].id").entity(String.class).isEqualTo(videoId)
                .path("continueWatching[0].progressSeconds").entity(Integer.class).isEqualTo(4)
                .path("continueWatching[0].finished").entity(Boolean.class).isEqualTo(false)
                .path("watchList[0].inWatchList").entity(Boolean.class).isEqualTo(true);
        // Progress and the watch list are the viewer's own
        graphQl(EDITOR).document("{ continueWatching { id } watchList { id } }").execute()
                .path("continueWatching").entityList(Object.class).hasSize(0)
                .path("watchList").entityList(Object.class).hasSize(0);

        graphQl(VIEWER).document("mutation($id: ID!) { progressSave(videoId: $id, positionSeconds: 10) }").variable("id", videoId).execute();
        graphQl(VIEWER).document("{ continueWatching { id } }").execute().path("continueWatching").entityList(Object.class).hasSize(0);
    }

    @Test
    void viewersSeeWhatTheyWatchedLatelyMostRecentFirst() throws Exception {
        final String started = readyVideo(folder, true);
        final String finished = readyVideo(folder, true);
        final String opened = readyVideo(folder, true);
        final String save = "mutation($id: ID!, $at: Int!) { progressSave(videoId: $id, positionSeconds: $at) }";

        graphQl(VIEWER).document(save).variables(Map.of("id", finished, "at", 10)).execute().errors().verify();
        graphQl(VIEWER).document(save).variables(Map.of("id", started, "at", 4)).execute().errors().verify();
        graphQl(VIEWER).document(save).variables(Map.of("id", opened, "at", 0)).execute().errors().verify();

        graphQl(VIEWER).document("{ recentlyWatched { id finished lastWatchedAt } }").execute()
                .path("recentlyWatched[*].id").entityList(String.class).containsExactly(started, finished)
                .path("recentlyWatched[1].finished").entity(Boolean.class).isEqualTo(true)
                .path("recentlyWatched[1].lastWatchedAt").hasValue();
        graphQl(VIEWER).document("query($id: ID!) { video(id: $id) { lastWatchedAt } }").variable("id", opened).execute()
                .path("video.lastWatchedAt").valueIsNull();
        // Everyone's own
        graphQl(EDITOR).document("{ recentlyWatched { id } }").execute().path("recentlyWatched").entityList(Object.class).hasSize(0);
        expectError(graphQl(NO_ACCESS).document("{ recentlyWatched { id } }").execute(), "FORBIDDEN");

        // And sorted by most watched, the finished one comes first
        graphQl(VIEWER).document("{ videos(filter: {sort: WATCHED}) { id watchCount } }").execute()
                .path("videos[0].id").entity(String.class).isEqualTo(finished)
                .path("videos[0].watchCount").entity(Integer.class).isEqualTo(1);
    }

    @Test
    void viewersClearTheirPlaceOrMarkAVideoWatched() throws Exception {
        final String videoId = readyVideo(folder, true);

        graphQl(VIEWER).document("mutation($id: ID!) { progressSave(videoId: $id, positionSeconds: 4) }").variable("id", videoId).execute();
        graphQl(VIEWER).document("mutation($id: ID!) { progressClear(videoId: $id) }").variable("id", videoId).execute().errors().verify();
        graphQl(VIEWER)
                .document("query($id: ID!) { video(id: $id) { progressSeconds finished } continueWatching { id } }")
                .variable("id", videoId)
                .execute()
                .path("video.progressSeconds").valueIsNull()
                .path("video.finished").entity(Boolean.class).isEqualTo(false)
                .path("continueWatching").entityList(Object.class).hasSize(0);

        graphQl(VIEWER).document("mutation($id: ID!) { progressSave(videoId: $id, positionSeconds: 4) }").variable("id", videoId).execute();
        graphQl(VIEWER).document("mutation($id: ID!) { videoMarkWatched(videoId: $id) }").variable("id", videoId).execute().errors().verify();
        graphQl(VIEWER)
                .document("query($id: ID!) { video(id: $id) { progressSeconds finished } continueWatching { id } }")
                .variable("id", videoId)
                .execute()
                .path("video.progressSeconds").entity(Integer.class).isEqualTo(0)
                .path("video.finished").entity(Boolean.class).isEqualTo(true)
                .path("continueWatching").entityList(Object.class).hasSize(0);
    }

    @Test
    void subtitlesAreConvertedAndPlayed() throws Exception {
        final String videoId = readyVideo(folder, true);
        final MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();

        form.add("file", new ByteArrayResource("1\n00:00:01,000 --> 00:00:04,500\nOuvertyr\n".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "cleopatra.srt";
            }
        });
        form.add("language", "sv");
        form.add("label", "Svenska");
        http().post()
                .uri("/api/videos/{id}/subtitles", videoId)
                .header(HttpHeaders.AUTHORIZATION, token(EDITOR))
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve()
                .toBodilessEntity();

        final String url = graphQl(VIEWER)
                .document("query($id: ID!) { playback(videoId: $id) { subtitles { language url } } }")
                .variable("id", videoId)
                .execute()
                .path("playback.subtitles[0].language").entity(String.class).isEqualTo("sv")
                .path("playback.subtitles[0].url").entity(String.class).get();
        final String uuid = url.split("/")[6];

        assertThat(Files.readString(MEDIA.resolve("hls").resolve(uuid).resolve("subtitles").resolve("sv.vtt")))
                .startsWith("WEBVTT").contains("00:00:01.000 --> 00:00:04.500");
    }

    @Test
    void onlyReadyVideosArePlayedOrPublished() {
        final String videoId = graphQl(EDITOR)
                .document("mutation { videoCreate(input: {spexIds: [\"00000000-0000-7000-8000-000000000001\"], kindId: \"00000000-0000-7000-8000-00000000b003\"}) { id } }")
                .execute()
                .path("videoCreate.id").entity(String.class).get();

        expectError(graphQl(EDITOR).document("query($id: ID!) { playback(videoId: $id) { masterUrl } }").variable("id", videoId).execute(),
                "BAD_REQUEST");
        expectError(graphQl(EDITOR).document("mutation($id: ID!) { videoPublish(id: $id, published: true) { id } }").variable("id", videoId).execute(),
                "BAD_REQUEST");
    }

    @Test
    void editorsPublishTheReadyVideosGivenOrEveryUnpublishedOne() throws Exception {
        final String first = readyVideo(folder, false);
        final String second = readyVideo(folder, false);
        final String waiting = graphQl(EDITOR)
                .document("mutation { videoCreate(input: {spexIds: [\"00000000-0000-7000-8000-000000000001\"]}) { id } }")
                .execute()
                .path("videoCreate.id").entity(String.class).get();

        expectError(graphQl(VIEWER).document("mutation { videosPublish }").execute(), "FORBIDDEN");
        // The video waiting for its file is left as it is, and an unknown id does not stop the others
        graphQl(EDITOR).document("mutation($ids: [ID!]) { videosPublish(ids: $ids) }").variable("ids", java.util.List.of("00000000-0000-7000-8000-0000000000ff", waiting, first))
                .execute().path("videosPublish").entity(Integer.class).isEqualTo(1);
        graphQl(EDITOR).document("mutation { videosPublish }").execute().path("videosPublish").entity(Integer.class).isEqualTo(1);
        graphQl(EDITOR).document("mutation { videosPublish }").execute().path("videosPublish").entity(Integer.class).isEqualTo(0);

        graphQl(VIEWER).document("{ videos { id publishedAt } }").execute()
                .path("videos[*].id").entityList(String.class).hasSize(2).contains(first, second)
                .path("videos[*].publishedAt").entityList(String.class).hasSize(2);
        // Each is published as videoPublish publishes it: in the audit log
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM audit_entry WHERE action = 'PUBLISH' AND entity_type = 'VIDEO'")
                .query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void trashedVideosAreDeletedOnlyByAdmins() throws Exception {
        final String videoId = readyVideo(folder, true);

        graphQl(EDITOR).document("mutation($id: ID!) { videoTrash(id: $id) { trashedAt } }").variable("id", videoId).execute()
                .path("videoTrash.trashedAt").hasValue();
        graphQl(VIEWER).document("{ videos { id } }").execute().path("videos").entityList(Object.class).hasSize(0);

        expectError(graphQl(EDITOR).document("mutation($id: ID!) { videoDelete(id: $id) }").variable("id", videoId).execute(), "FORBIDDEN");
        graphQl(ADMIN).document("mutation($id: ID!) { videoDelete(id: $id) }").variable("id", videoId).execute().errors().verify();
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM video").query(Long.class).single()).isZero();
        try (var files = Files.list(MEDIA.resolve("hls"))) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void viewersCannotSeeUnpublishedVideos() {
        final String videoId = graphQl(EDITOR)
                .document("mutation { videoCreate(input: {spexIds: [\"00000000-0000-7000-8000-000000000001\"], kindId: \"00000000-0000-7000-8000-00000000b002\"}) { id } }")
                .execute()
                .path("videoCreate.id").entity(String.class).get();

        graphQl(VIEWER)
                .document("query($id: ID!) { video(id: $id) { id } }")
                .variable("id", videoId)
                .execute()
                .path("video").valueIsNull();
        graphQl(VIEWER).document("{ videos(filter: {includeUnpublished: true}) { id } }").execute()
                .path("videos").entityList(Object.class).hasSize(0);
        graphQl(EDITOR).document("{ videos(filter: {includeUnpublished: true}) { id } }").execute()
                .path("videos[*].id").entityList(String.class).contains(videoId);
    }
}
