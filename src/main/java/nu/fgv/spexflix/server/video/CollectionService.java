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
import nu.fgv.spexflix.server.util.StoredText;
import nu.fgv.spexflix.server.user.Caller;
import nu.fgv.spexflix.server.user.CallerService;
import nu.fgv.spexflix.server.util.error.BadRequestException;
import nu.fgv.spexflix.server.util.error.ResourceNotFoundException;
import nu.fgv.spexflix.server.video.VideoDtos.VideoDto;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Collections of videos, and what plays after a video.
 *
 * <p>Listeners see a collection when at least one of its videos is listed, and only its listed videos. EDITOR creates
 * and changes collections, moves them to the trash and restores them; a collection in the trash is shown nowhere else.
 * Only ADMIN deletes one there for good. The videos stay.</p>
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class CollectionService {

    private static final int MAX_TITLE = 255;
    private static final int MAX_DESCRIPTION = 4000;

    /**
     * Videos of one spex in the order they are played one after another: by kind, then by performance date and title.
     */
    private static final Comparator<Video> SPEX_ORDER = Comparator
            .comparingInt((Video video) -> video.getKind().getPosition())
            .thenComparing(Video::getPerformanceDate, Comparator.nullsLast(Comparator.<LocalDate>naturalOrder()))
            .thenComparing(Video::getTitle)
            .thenComparing(Video::getId);

    private final VideoCollectionRepository repository;
    private final VideoRepository videoRepository;
    private final CallerService callerService;
    private final AuditService auditService;
    private final Clock clock;

    private final VideoAudience audience;

    public CollectionService(final VideoCollectionRepository repository, final VideoRepository videoRepository,
                             final CallerService callerService, final AuditService auditService, final VideoAudience audience,
                             final Clock clock) {
        this.clock = clock;
        this.audience = audience;
        this.repository = repository;
        this.videoRepository = videoRepository;
        this.callerService = callerService;
        this.auditService = auditService;
    }

    /**
     * A video deleted for good leaves its place in the list empty.
     */
    private boolean visible(final @Nullable Video video, final Caller caller) {
        return video != null && (caller.isEditor() ? !video.isTrashed() : audience.sees(video, caller));
    }

    private static @Nullable String blankToNull(final @Nullable String value, final int max) {
        if (!StringUtils.hasText(value)) {
            return null;
        }

        final String stripped = value.strip();

        return stripped.length() > max ? stripped.substring(0, max) : stripped;
    }

    private CollectionDto toDto(final VideoCollection collection, final Caller caller) {
        return new CollectionDto(collection.getUuid(), collection.getTitle(), collection.getDescription(),
                collection.getVideos().stream().filter(video -> visible(video, caller)).map(VideoDtos::toDto).toList(),
                collection.getTrashedAt(), collection.getCreatedAt(), collection.getLastModifiedAt());
    }

    /**
     * Listeners get the collections with a listed video; EDITOR gets every collection outside the trash.
     */
    @Transactional(readOnly = true)
    public List<CollectionDto> collections() {
        final Caller caller = callerService.current();

        caller.requireUser();
        return repository.findByTrashedAtIsNullOrderByTitleAsc().stream()
                .map(collection -> toDto(collection, caller))
                .filter(collection -> caller.isEditor() || !collection.videos().isEmpty())
                .toList();
    }

    @Transactional(readOnly = true)
    public @Nullable CollectionDto collection(final UUID id) {
        final Caller caller = callerService.current();

        caller.requireUser();
        return repository.findByUuid(id)
                .filter(collection -> !collection.isTrashed())
                .map(collection -> toDto(collection, caller))
                .filter(collection -> caller.isEditor() || !collection.videos().isEmpty())
                .orElse(null);
    }

    /**
     * The collections each video is in, by title, for the caller.
     */
    @Transactional(readOnly = true)
    public Map<UUID, List<CollectionRefDto>> collectionsOf(final Collection<UUID> videoIds) {
        final Caller caller = callerService.current();
        final Map<UUID, List<CollectionRefDto>> result = new LinkedHashMap<>();

        caller.requireUser();
        videoIds.forEach(id -> result.put(id, new ArrayList<>()));
        for (final VideoCollection collection : repository.findContaining(videoIds)) {
            final CollectionRefDto ref = new CollectionRefDto(collection.getUuid(), collection.getTitle());

            collection.getVideos().stream()
                    .filter(video -> visible(video, caller))
                    .map(Video::getUuid)
                    .filter(result::containsKey)
                    .forEach(id -> result.get(id).add(ref));
        }
        return result;
    }

    /**
     * What plays after a video: the next listed video in the first collection (by title) that has one after it, else
     * the next listed video of the same spex. Null when nothing follows.
     */
    @Transactional(readOnly = true)
    public @Nullable VideoDto next(final UUID videoId) {
        final Caller caller = callerService.current();

        caller.requireUser();

        final Video current = videoRepository.findByUuid(videoId).orElse(null);

        if (current == null) {
            return null;
        }
        for (final VideoCollection collection : repository.findContaining(List.of(videoId))) {
            final List<Video> videos = collection.getVideos().stream()
                    .filter(video -> video != null && (audience.sees(video, caller) || video.getId().equals(current.getId())))
                    .toList();
            final int index = videos.indexOf(current);

            if (index >= 0 && index + 1 < videos.size()) {
                return VideoDtos.toDto(videos.get(index + 1));
            }
        }

        final SpexRef main = current.mainSpex();

        if (main == null) {
            return null;
        }

        final List<Video> siblings = videoRepository.findAboutSpex(List.of(main.familyId())).stream()
                .filter(video -> audience.sees(video, caller) || video.getId().equals(current.getId()))
                .sorted(SPEX_ORDER)
                .toList();
        final int index = siblings.indexOf(current);

        return index >= 0 && index + 1 < siblings.size() ? VideoDtos.toDto(siblings.get(index + 1)) : null;
    }

    @Transactional
    public CollectionDto create(final CollectionInput input) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final VideoCollection collection = new VideoCollection();

        apply(collection, input);
        repository.save(collection);
        auditService.record("CREATE", "COLLECTION", collection.getUuid(), StoredText.of("audit.collection.create", collection.getTitle()));
        return toDto(collection, caller);
    }

    @Transactional
    public CollectionDto update(final UUID id, final CollectionInput input) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final VideoCollection collection = find(id);

        if (collection.isTrashed()) {
            throw new BadRequestException("error.collection.trashed");
        }
        apply(collection, input);
        auditService.record("UPDATE", "COLLECTION", collection.getUuid(), StoredText.of("audit.collection.update", collection.getTitle()));
        return toDto(collection, caller);
    }

    /**
     * EDITOR. The collections in the trash, the latest first.
     */
    @Transactional(readOnly = true)
    public List<CollectionDto> trashed() {
        final Caller caller = callerService.current();

        caller.requireEditor();
        return repository.findByTrashedAtIsNotNullOrderByTrashedAtDesc().stream().map(collection -> toDto(collection, caller)).toList();
    }

    /**
     * EDITOR. Moves a collection to the trash, or restores it with the videos it had.
     */
    @Transactional
    public CollectionDto trash(final UUID id, final boolean trashed) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final VideoCollection collection = find(id);

        collection.setTrashedAt(trashed ? clock.instant() : null);
        auditService.record(trashed ? "TRASH" : "RESTORE", "COLLECTION", collection.getUuid(),
                StoredText.of(trashed ? "audit.collection.trash" : "audit.collection.restore", collection.getTitle()));
        return toDto(collection, caller);
    }

    /**
     * ADMIN. Only a collection in the trash.
     */
    @Transactional
    public void delete(final UUID id) {
        callerService.current().requireAdmin();

        final VideoCollection collection = find(id);

        if (!collection.isTrashed()) {
            throw new BadRequestException("error.collection.notTrashed");
        }
        delete(collection);
    }

    /**
     * ADMIN. Deletes every collection in the trash.
     */
    @Transactional
    public void emptyTrash() {
        callerService.current().requireAdmin();
        repository.findByTrashedAtIsNotNullOrderByTrashedAtDesc().forEach(this::delete);
    }

    private void delete(final VideoCollection collection) {
        repository.delete(collection);
        auditService.record("DELETE", "COLLECTION", collection.getUuid(), StoredText.of("audit.collection.delete", collection.getTitle()));
    }

    private void apply(final VideoCollection collection, final CollectionInput input) {
        final String title = blankToNull(input.title(), MAX_TITLE);

        if (title == null) {
            throw new BadRequestException("error.collection.invalid");
        }

        final Set<UUID> ids = new LinkedHashSet<>(Objects.requireNonNullElse(input.videoIds(), List.of()));
        final Map<UUID, Video> videos = videoRepository.findByUuidIn(ids).stream()
                .collect(Collectors.toMap(Video::getUuid, Function.identity()));

        if (videos.size() != ids.size() || videos.values().stream().anyMatch(Video::isTrashed)) {
            throw new BadRequestException("error.collection.videos");
        }
        collection.setTitle(title);
        collection.setDescription(blankToNull(input.description(), MAX_DESCRIPTION));
        setVideos(collection, ids.stream().map(videos::get).toList());
    }

    /**
     * Gives a collection its videos in a new order. The old rows are deleted first: Hibernate would otherwise change them
     * one position at a time, and a video that moves would for a moment be in the collection twice, which the table's
     * unique key refuses.
     */
    private void setVideos(final VideoCollection collection, final List<Video> videos) {
        if (collection.getVideos().equals(videos)) {
            return;
        }
        if (!collection.getVideos().isEmpty()) {
            collection.getVideos().clear();
            repository.flush();
        }
        collection.getVideos().addAll(videos);
    }

    private VideoCollection find(final UUID id) {
        return repository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.collection.notFound", id));
    }

    /**
     * The optimistic-lock version of a collection, or null when it is gone.
     */
    @Transactional(readOnly = true)
    public @Nullable Long recordVersion(final UUID id) {
        return repository.findByUuid(id).map(VideoCollection::getVersion).orElse(null);
    }

    /**
     * EDITOR (an import's forget). Deletes an imported collection; its videos stay.
     */
    @Transactional
    public boolean forget(final UUID id) {
        callerService.current().requireEditor();

        final VideoCollection collection = repository.findByUuid(id).orElse(null);

        if (collection == null) {
            return false;
        }
        repository.delete(collection);
        return true;
    }

    public record CollectionDto(UUID id, String title, @Nullable String description, List<VideoDto> videos,
                                @Nullable Instant trashedAt, Instant createdAt, @Nullable Instant lastModifiedAt) {
    }

    public record CollectionRefDto(UUID id, String title) {
    }

    public record CollectionInput(String title, @Nullable String description, @Nullable List<UUID> videoIds) {
    }
}
