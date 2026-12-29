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

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Collections of videos, and what plays after a video: the next in a collection, else the next of the same spex.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class CollectionIntegrationTest extends AbstractIntegrationTest {

    @TempDir
    private Path folder;

    @Test
    void anEditorCollectsVideosThatViewersPlayInOrder() throws Exception {
        final String first = readyVideo(folder, true);
        final String second = readyVideo(folder, true);
        final String unpublished = readyVideo(folder, false);

        // Without a collection, the next video is the next of the same spex
        graphQl(VIEWER).document("query($id: ID!) { video(id: $id) { next { id } } }").variable("id", first).execute()
                .path("video.next.id").entity(String.class).isEqualTo(second);

        expectError(graphQl(VIEWER).document("mutation($ids: [ID!]!) { collectionCreate(input: {title: \"Alla år\", videoIds: $ids}) { id } }")
                .variable("ids", List.of(second, first)).execute(), "FORBIDDEN");

        final String collectionId = graphQl(EDITOR)
                .document("mutation($ids: [ID!]!) { collectionCreate(input: {title: \"Alla år\", description: \"Varje år\", videoIds: $ids}) { id videos { id } } }")
                .variable("ids", List.of(second, unpublished, first))
                .execute()
                .path("collectionCreate.videos[*].id").entityList(String.class).containsExactly(second, unpublished, first)
                .path("collectionCreate.id").entity(String.class).get();

        // Viewers see only the listed videos, in the collection's order, and play them in that order
        graphQl(VIEWER)
                .document("query($c: ID!, $v: ID!) { collections { id } collection(id: $c) { title videos { id } } video(id: $v) { collections { title } next { id } } }")
                .variables(Map.of("c", collectionId, "v", second))
                .execute()
                .path("collections[*].id").entityList(String.class).containsExactly(collectionId)
                .path("collection.title").entity(String.class).isEqualTo("Alla år")
                .path("collection.videos[*].id").entityList(String.class).containsExactly(second, first)
                .path("video.collections[*].title").entityList(String.class).containsExactly("Alla år")
                .path("video.next.id").entity(String.class).isEqualTo(first);

        graphQl(EDITOR)
                .document("mutation($id: ID!, $ids: [ID!]!) { collectionUpdate(id: $id, input: {title: \"Två år\", videoIds: $ids}) { title videos { id } } }")
                .variables(Map.of("id", collectionId, "ids", List.of(first)))
                .execute()
                .path("collectionUpdate.title").entity(String.class).isEqualTo("Två år")
                .path("collectionUpdate.videos[*].id").entityList(String.class).containsExactly(first);

        expectError(graphQl(EDITOR).document("mutation($id: ID!) { collectionDelete(id: $id) }").variable("id", collectionId).execute(), "FORBIDDEN");
        // Only one in the trash is deleted
        expectError(graphQl(ADMIN).document("mutation($id: ID!) { collectionDelete(id: $id) }").variable("id", collectionId).execute(), "BAD_REQUEST");
        graphQl(EDITOR).document("mutation($id: ID!) { collectionTrash(id: $id) { trashedAt } }").variable("id", collectionId).execute()
                .path("collectionTrash.trashedAt").hasValue();
        expectError(graphQl(EDITOR).document("mutation($id: ID!) { collectionDelete(id: $id) }").variable("id", collectionId).execute(), "FORBIDDEN");
        graphQl(ADMIN).document("mutation($id: ID!) { collectionDelete(id: $id) }").variable("id", collectionId).execute().errors().verify();
        graphQl(EDITOR).document("{ collections { id } }").execute().path("collections").entityList(Object.class).hasSize(0);
        // The change log narrows to collections, and to one collection
        graphQl(ADMIN)
                .document("query($id: ID!) { all: auditLog(filter: {entityType: \"COLLECTION\"}) { entries { action } } "
                        + "one: auditLog(filter: {entityId: $id, action: \"UPDATE\"}) { totalCount entries { actorId actorName } } auditActors { id } }")
                .variable("id", collectionId)
                .execute()
                .path("all.entries[*].action").entityList(String.class).containsExactly("DELETE", "TRASH", "UPDATE", "CREATE")
                .path("one.totalCount").entity(Integer.class).isEqualTo(1)
                .path("one.entries[0].actorId").hasValue()
                .path("auditActors").entityList(Object.class).hasSize(2);
        graphQl(VIEWER).document("query($id: ID!) { video(id: $id) { title } }").variable("id", first).execute()
                .path("video.title").hasValue();
    }

    @Test
    void mergedCollectionsAreInTheTrashOnlyAndAreRestoredWithTheirVideos() throws Exception {
        final String first = readyVideo(folder, true);
        final String second = readyVideo(folder, true);
        final String act1 = collection("Akt 1", first);
        final String act2 = collection("Akt 2", second);
        final String merge = "mutation($t: ID!, $s: [ID!]!) { collectionsMerge(targetId: $t, sourceIds: $s) { added trashed collection { videos { id } } } }";
        final String seen = "query($id: ID!, $video: ID!) { collections { id } collection(id: $id) { id } video(id: $video) { collections { id } } }";

        expectError(graphQl(VIEWER).document(merge).variables(Map.of("t", act1, "s", List.of(act2))).execute(), "FORBIDDEN");
        graphQl(EDITOR).document(merge).variables(Map.of("t", act1, "s", List.of(act2))).execute()
                .path("collectionsMerge.added").entity(Integer.class).isEqualTo(1)
                .path("collectionsMerge.trashed").entity(Integer.class).isEqualTo(1)
                .path("collectionsMerge.collection.videos[*].id").entityList(String.class).containsExactly(first, second);

        for (final String user : List.of(VIEWER, EDITOR, ADMIN)) {
            graphQl(user).document(seen).variables(Map.of("id", act2, "video", second)).execute()
                    .path("collections[*].id").entityList(String.class).containsExactly(act1)
                    .path("collection").valueIsNull()
                    .path("video.collections[*].id").entityList(String.class).containsExactly(act1);
        }
        graphQl(EDITOR).document("{ trashedCollections { id title trashedAt videos { id } } }").execute()
                .path("trashedCollections[*].id").entityList(String.class).containsExactly(act2)
                .path("trashedCollections[0].videos[*].id").entityList(String.class).containsExactly(second);
        expectError(graphQl(VIEWER).document("{ trashedCollections { id } }").execute(), "FORBIDDEN");
        expectError(graphQl(VIEWER).document("mutation($id: ID!) { collectionRestore(id: $id) { id } }").variable("id", act2).execute(), "FORBIDDEN");
        expectError(graphQl(VIEWER).document("mutation($id: ID!) { collectionTrash(id: $id) { id } }").variable("id", act1).execute(), "FORBIDDEN");
        expectError(graphQl(EDITOR).document(merge).variables(Map.of("t", act1, "s", List.of(act2))).execute(), "BAD_REQUEST");

        graphQl(EDITOR).document("mutation($id: ID!) { collectionRestore(id: $id) { trashedAt videos { id } } }").variable("id", act2).execute()
                .path("collectionRestore.trashedAt").valueIsNull()
                .path("collectionRestore.videos[*].id").entityList(String.class).containsExactly(second);
        graphQl(VIEWER).document(seen).variables(Map.of("id", act2, "video", second)).execute()
                .path("collections[*].id").entityList(String.class).containsExactly(act1, act2)
                .path("collection.id").entity(String.class).isEqualTo(act2);

        // Emptying the trash takes the collections in it, never their videos
        graphQl(EDITOR).document("mutation($id: ID!) { collectionTrash(id: $id) { id } }").variable("id", act2).execute().errors().verify();
        graphQl(ADMIN).document("mutation { trashEmpty }").execute().errors().verify();
        graphQl(EDITOR).document("{ trashedCollections { id } videos { id } }").execute()
                .path("trashedCollections").entityList(Object.class).hasSize(0)
                .path("videos").entityList(Object.class).hasSize(2);
    }

    @Test
    void aCollectionOutlivesAVideoDeletedForGood() throws Exception {
        final String first = readyVideo(folder, true);
        final String second = readyVideo(folder, true);
        final String third = readyVideo(folder, true);
        final String collectionId = collection("Alla år", first, second, third);

        graphQl(ADMIN).document("mutation($id: ID!) { videoTrash(id: $id) { id } videoDelete(id: $id) }").variable("id", second).execute().errors().verify();
        graphQl(VIEWER).document("query($id: ID!, $video: ID!) { collection(id: $id) { videos { id } } video(id: $video) { collections { id } next { id } } }")
                .variables(Map.of("id", collectionId, "video", first)).execute()
                .path("collection.videos[*].id").entityList(String.class).containsExactly(first, third)
                .path("video.collections[*].id").entityList(String.class).containsExactly(collectionId)
                .path("video.next.id").entity(String.class).isEqualTo(third);
    }

    private String collection(final String title, final String... videoIds) {
        return graphQl(EDITOR).document("mutation($title: String!, $ids: [ID!]!) { collectionCreate(input: {title: $title, videoIds: $ids}) { id } }")
                .variables(Map.of("title", title, "ids", List.of(videoIds))).execute()
                .path("collectionCreate.id").entity(String.class).get();
    }

    @Test
    void aCollectionRefusesVideosInTheTrash() throws Exception {
        final String videoId = readyVideo(folder, true);

        graphQl(EDITOR).document("mutation($id: ID!) { videoTrash(id: $id) { id } }").variable("id", videoId).execute();
        expectError(graphQl(EDITOR).document("mutation($ids: [ID!]!) { collectionCreate(input: {title: \"X\", videoIds: $ids}) { id } }")
                .variable("ids", List.of(videoId)).execute(), "BAD_REQUEST");
        expectError(graphQl(EDITOR).document("mutation { collectionCreate(input: {title: \" \", videoIds: []}) { id } }").execute(), "BAD_REQUEST");
    }
}
