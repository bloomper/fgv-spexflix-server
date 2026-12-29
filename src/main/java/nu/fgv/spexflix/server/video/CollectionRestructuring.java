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

import nu.fgv.spexflix.server.audit.AuditService;
import nu.fgv.spexflix.server.user.CallerService;
import nu.fgv.spexflix.server.util.StoredText;
import nu.fgv.spexflix.server.util.error.BadRequestException;
import nu.fgv.spexflix.server.util.error.ResourceNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Merging collections into one and splitting one into two, for videos an import grouped wrongly: the parts of one
 * show that arrived as several collections, or two shows in one. The videos themselves are never changed or deleted;
 * a collection is only a list of them. The collections merged into another go to the trash with their videos, where they
 * can be restored.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class CollectionRestructuring {

    /** How many collections one merge takes in. */
    static final int MAX_SOURCES = 20;
    /** As long as a collection's title may be. */
    private static final int MAX_TITLE = 255;

    /**
     * @param collectionId the collection the others were merged into
     * @param added        how many videos it gained (a video it already held is not added twice)
     * @param trashed      how many collections were put in the trash
     */
    public record MergeResult(UUID collectionId, int added, int trashed) {
    }

    private final VideoCollectionRepository repository;
    private final CallerService callerService;
    private final AuditService auditService;
    private final Clock clock;

    public CollectionRestructuring(final VideoCollectionRepository repository, final CallerService callerService,
                                   final AuditService auditService, final Clock clock) {
        this.repository = repository;
        this.callerService = callerService;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * EDITOR. Appends the videos of the other collections to the target's, in their order and without repeating a
     * video it already holds, and puts the other collections in the trash. The target keeps its title, and its
     * description unless it has none.
     */
    @Transactional
    public MergeResult merge(final UUID targetId, final List<UUID> sourceIds) {
        callerService.current().requireEditor();

        final List<UUID> others = sourceIds.stream().distinct().filter(id -> !id.equals(targetId)).toList();

        if (others.isEmpty()) {
            throw new BadRequestException("error.collection.mergeNothing");
        }
        if (others.size() > MAX_SOURCES) {
            throw new BadRequestException("error.collection.mergeTooMany", MAX_SOURCES);
        }

        final VideoCollection target = editable(targetId);
        final List<VideoCollection> sources = others.stream().map(this::editable).toList();
        int added = 0;

        for (final VideoCollection source : sources) {
            for (final Video video : videosOf(source)) {
                if (!target.getVideos().contains(video)) {
                    target.getVideos().add(video);
                    added++;
                }
            }
            if ((target.getDescription() == null || target.getDescription().isBlank()) && source.getDescription() != null) {
                target.setDescription(source.getDescription());
            }
            source.setTrashedAt(clock.instant());
        }
        auditService.record("UPDATE", "COLLECTION", target.getUuid(), StoredText.of("audit.collection.mergeToTrash", target.getTitle(),
                sources.stream().map(source -> source.getTitle() + " (" + videosOf(source).size() + ")").collect(Collectors.joining(", ")),
                String.valueOf(added)));
        return new MergeResult(target.getUuid(), added, sources.size());
    }

    /**
     * EDITOR. Moves the videos given into a new collection, in the order they have in this one. At least one video
     * must stay. Returns the new collection.
     */
    @Transactional
    public UUID split(final UUID id, final List<UUID> videoIds, final String title) {
        callerService.current().requireEditor();
        if (title == null || title.isBlank()) {
            throw new BadRequestException("error.collection.invalid");
        }

        final VideoCollection source = editable(id);
        final List<UUID> wanted = videoIds.stream().distinct().toList();
        final List<UUID> held = videosOf(source).stream().map(Video::getUuid).toList();

        if (wanted.isEmpty() || !held.containsAll(wanted)) {
            throw new BadRequestException("error.collection.splitVideos");
        }
        if (wanted.size() == held.size()) {
            throw new BadRequestException("error.collection.splitAll");
        }

        final VideoCollection created = new VideoCollection();
        final List<Video> moving = videosOf(source).stream().filter(video -> wanted.contains(video.getUuid())).toList();

        created.setTitle(title.strip().length() > MAX_TITLE ? title.strip().substring(0, MAX_TITLE) : title.strip());
        created.getVideos().addAll(moving);
        source.getVideos().removeAll(moving);
        repository.save(created);
        auditService.record("CREATE", "COLLECTION", created.getUuid(), StoredText.of("audit.collection.split", source.getTitle(),
                created.getTitle(), String.valueOf(moving.size())));
        return created.getUuid();
    }

    /**
     * The collection's videos; one deleted for good leaves its place in the list empty.
     */
    private static List<Video> videosOf(final VideoCollection collection) {
        return collection.getVideos().stream().filter(Objects::nonNull).toList();
    }

    private VideoCollection editable(final UUID id) {
        final VideoCollection collection = repository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.collection.notFound", id));

        if (collection.isTrashed()) {
            throw new BadRequestException("error.collection.trashed");
        }
        return collection;
    }
}
