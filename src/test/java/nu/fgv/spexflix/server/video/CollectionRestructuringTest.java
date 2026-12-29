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

import nu.fgv.spexflix.server.TestCallers;
import nu.fgv.spexflix.server.audit.AuditService;
import nu.fgv.spexflix.server.user.CallerService;
import nu.fgv.spexflix.server.util.StoredText;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static nu.fgv.spexflix.server.util.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Merging collections and splitting one: which videos go where, and what is refused.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class CollectionRestructuringTest {

    private static final Instant NOW = Instant.parse("2026-11-01T10:00:00Z");
    @Mock
    private VideoCollectionRepository repository;
    @Mock
    private CallerService callerService;
    @Mock
    private AuditService auditService;

    private CollectionRestructuring restructuring;

    @BeforeEach
    void setUp() {
        restructuring = new CollectionRestructuring(repository, callerService, auditService, Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(callerService.current()).thenReturn(TestCallers.editor());
    }

    private VideoCollection collection(final long id, final String title, final Video... videos) {
        final VideoCollection collection = new VideoCollection();

        collection.setId(id);
        collection.setUuid(uuid((int) id));
        collection.setTitle(title);
        collection.getVideos().addAll(List.of(videos));
        lenient().when(repository.findByUuid(collection.getUuid())).thenReturn(Optional.of(collection));
        return collection;
    }

    private static Video video(final long id) {
        final Video video = new Video();

        video.setId(id);
        video.setUuid(uuid((int) id));
        video.setTitle("Film " + id);
        return video;
    }

    @Test
    void mergeAppendsTheOtherVideosInOrderWithoutRepeatingOneAndTrashesTheOtherCollections() {
        final Video one = video(1);
        final Video two = video(2);
        final Video three = video(3);
        final Video four = video(4);
        final VideoCollection target = collection(10, "Akt 1", one, two);
        final VideoCollection act2 = collection(11, "Akt 2", two, three);
        final VideoCollection act3 = collection(12, "Akt 3", four);

        act2.setDescription("Andra akten");

        final CollectionRestructuring.MergeResult result = restructuring.merge(target.getUuid(),
                List.of(act2.getUuid(), act3.getUuid(), target.getUuid()));

        assertThat(result).isEqualTo(new CollectionRestructuring.MergeResult(target.getUuid(), 2, 2));
        assertThat(target.getVideos()).containsExactly(one, two, three, four);
        assertThat(target.getDescription()).isEqualTo("Andra akten");
        assertThat(target.getTitle()).isEqualTo("Akt 1");
        // In the trash with the videos they had, so that they can be restored
        assertThat(List.of(act2, act3)).extracting(VideoCollection::getTrashedAt).containsOnly(NOW);
        assertThat(act2.getVideos()).containsExactly(two, three);
        assertThat(target.isTrashed()).isFalse();
        verify(repository, never()).delete(any());
        verify(auditService).record("UPDATE", "COLLECTION", target.getUuid(),
                StoredText.of("audit.collection.mergeToTrash", "Akt 1", "Akt 2 (2), Akt 3 (1)", "2"));
    }

    @Test
    void mergeSkipsThePlaceOfAVideoDeletedForGood() {
        final Video one = video(1);
        final VideoCollection target = collection(10, "Akt 1");
        final VideoCollection source = collection(11, "Akt 2", one);

        source.getVideos().addFirst(null);

        assertThat(restructuring.merge(target.getUuid(), List.of(source.getUuid())).added()).isEqualTo(1);
        assertThat(target.getVideos()).containsExactly(one);
    }

    @Test
    void aCollectionInTheTrashIsNeitherMergedNorSplit() {
        final Video one = video(1);
        final VideoCollection target = collection(10, "Akt 1", one, video(2));
        final VideoCollection trashed = collection(11, "Akt 2", video(3), video(4));

        trashed.setTrashedAt(NOW);

        assertThatThrownBy(() -> restructuring.merge(target.getUuid(), List.of(trashed.getUuid())))
                .hasMessageContaining("error.collection.trashed");
        assertThatThrownBy(() -> restructuring.merge(trashed.getUuid(), List.of(target.getUuid())))
                .hasMessageContaining("error.collection.trashed");
        assertThatThrownBy(() -> restructuring.split(trashed.getUuid(), List.of(uuid(3)), "N"))
                .hasMessageContaining("error.collection.trashed");
        assertThat(target.getVideos()).hasSize(2);
    }

    @Test
    void viewersNeitherMergeNorSplit() {
        final VideoCollection target = collection(10, "Akt 1", video(1), video(2));

        when(callerService.current()).thenReturn(TestCallers.viewer());

        assertThatThrownBy(() -> restructuring.merge(target.getUuid(), List.of(uuid(11)))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> restructuring.split(target.getUuid(), List.of(uuid(1)), "N")).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void mergeNeedsAnotherCollection() {
        final VideoCollection target = collection(10, "Akt 1", video(1));

        assertThatThrownBy(() -> restructuring.merge(target.getUuid(), List.of(target.getUuid())))
                .hasMessageContaining("error.collection.mergeNothing");
    }

    @Test
    void splitMovesTheChosenVideosToANewCollectionInTheirOrder() {
        final Video one = video(1);
        final Video two = video(2);
        final Video three = video(3);
        final VideoCollection source = collection(10, "Hela föreställningen", one, two, three);

        final UUID created = restructuring.split(source.getUuid(), List.of(three.getUuid(), two.getUuid()), " Bakom kulisserna ");

        assertThat(created).isNotNull();
        assertThat(source.getVideos()).containsExactly(one);
        verify(repository).save(org.mockito.ArgumentMatchers.argThat((VideoCollection saved) ->
                saved.getTitle().equals("Bakom kulisserna") && saved.getVideos().equals(List.of(two, three))));
    }

    @Test
    void splitRefusesEverythingNothingAnUnknownVideoAndNoTitle() {
        final Video one = video(1);
        final Video two = video(2);
        final VideoCollection source = collection(10, "A", one, two);

        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(one.getUuid(), two.getUuid()), "N"))
                .hasMessageContaining("error.collection.splitAll");
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(), "N"))
                .hasMessageContaining("error.collection.splitVideos");
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(uuid(99)), "N"))
                .hasMessageContaining("error.collection.splitVideos");
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(one.getUuid()), " "))
                .hasMessageContaining("error.collection.invalid");
    }
}
