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

import nu.fgv.spexflix.server.user.ParticipationService;
import nu.fgv.spexflix.server.TestCallers;
import nu.fgv.spexflix.server.audit.AuditService;
import nu.fgv.spexflix.server.util.StoredText;
import nu.fgv.spexflix.server.config.SpexflixProperties;
import nu.fgv.spexflix.server.processing.MediaStorage;
import nu.fgv.spexflix.server.processing.ProcessingJob;
import nu.fgv.spexflix.server.processing.ProcessingJobRepository;
import nu.fgv.spexflix.server.processing.Transcoder;
import nu.fgv.spexflix.server.spex.SpexDto;
import nu.fgv.spexflix.server.spex.SpexService;
import nu.fgv.spexflix.server.upload.UploadService;
import nu.fgv.spexflix.server.user.Caller;
import nu.fgv.spexflix.server.user.CallerService;
import nu.fgv.spexflix.server.util.error.BadRequestException;
import nu.fgv.spexflix.server.util.error.ResourceNotFoundException;
import nu.fgv.spexflix.server.video.VideoDtos.ChapterInput;
import nu.fgv.spexflix.server.video.VideoDtos.VideoDto;
import nu.fgv.spexflix.server.video.VideoDtos.VideoFilter;
import nu.fgv.spexflix.server.video.VideoDtos.VideoInput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.unit.DataSize;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.LongStream;

import static nu.fgv.spexflix.server.util.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Who sees which videos, and the rules for editing them: files, publishing, posters, chapters, subtitles and the trash.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class VideoServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-01T10:00:00Z");
    private static final SpexDto CLEOPATRA = new SpexDto(uuid(7), "Cleopatra", 2024, false, null, uuid(1), "Chalmersspexet");
    private static final VideoKind SHOW = kind(1, "Föreställning", "Show");
    private final List<Video> videos = new ArrayList<>();
    @Mock
    private VideoRepository videoRepository;
    @Mock
    private ParticipationService participationService;
    @Mock
    private VideoKindService kindService;
    @Mock
    private ProcessingJobRepository jobRepository;
    @Mock
    private CallerService callerService;
    @Mock
    private SpexService spexService;
    @Mock
    private UploadService uploadService;
    @Mock
    private Transcoder transcoder;
    @Mock
    private AuditService auditService;
    @TempDir
    private Path root;
    private MediaStorage storage;
    private VideoService service;
    private Video ready;
    private Video waiting;

    static VideoKind kind(final long id, final String nameSv, final String nameEn) {
        final VideoKind kind = new VideoKind();

        kind.setId(id);
        kind.setUuid(uuid(100 + id));
        kind.setNameSv(nameSv);
        kind.setNameEn(nameEn);
        kind.setPosition((int) id);
        return kind;
    }

    private static Video video(final long id, final String title, final VideoStatus status, final boolean published) {
        final Video video = new Video();

        video.setId(id);
        video.setUuid(uuid(id));
        video.setTitle(title);
        video.setYear(2024);
        video.setKind(SHOW);
        video.setStatus(status);
        video.setPublished(published);
        return video;
    }

    private static void spex(final Video video, final UUID id, final UUID parentId, final UUID categoryId, final String categoryName) {
        final SpexRef ref = new SpexRef();

        ref.setId(id);
        ref.setParentId(parentId);
        ref.setCategoryId(categoryId);
        ref.setCategoryName(categoryName);
        video.getSpex().add(ref);
    }

    private void as(final Caller caller) {
        when(callerService.current()).thenReturn(caller);
    }

    @BeforeEach
    void setUp() {
        storage = new MediaStorage(new SpexflixProperties(null, null, null, null,
                new SpexflixProperties.Media(root, DataSize.ofGigabytes(1), "https://media.test", "key", null), null, null, null, null));
        service = new VideoService(videoRepository, kindService, jobRepository, callerService, spexService, uploadService, storage, transcoder,
                auditService, Clock.fixed(NOW, ZoneOffset.UTC), new VideoAudience(videoRepository, participationService));
        lenient().when(kindService.kindOrDefault(null)).thenReturn(SHOW);
        ready = video(1L, "Cleopatra", VideoStatus.READY, true);
        waiting = video(2L, "Väntar", VideoStatus.UPLOADING, false);
        videos.addAll(List.of(ready, waiting));
        lenient().when(videoRepository.findByUuid(any(UUID.class))).thenAnswer(invocation ->
                videos.stream().filter(video -> video.getUuid().equals(invocation.getArgument(0))).findFirst());
        lenient().doAnswer(invocation -> {
            final SpexDto spex = invocation.getArgument(0);
            final SpexRef ref = invocation.getArgument(1);

            ref.setId(spex.id());
            ref.setParentId(spex.parentId());
            ref.setTitle(spex.title());
            ref.setYear(spex.year());
            return null;
        }).when(spexService).copy(any(), any());
    }

    // ---------------------------------------------------------------------------------------------------- reading

    @Test
    void viewersSeeOnlyListedVideosAndEditorsTheRestWhenTheyAsk() {
        as(TestCallers.viewer());
        when(videoRepository.findListed()).thenReturn(List.of(ready));

        assertThat(service.videos(new VideoFilter(null, null, null, null, true))).extracting(VideoDto::title).containsExactly("Cleopatra");
        assertThat(service.video(uuid(2))).isNull();
        assertThatThrownBy(() -> service.visible(uuid(2))).isInstanceOf(ResourceNotFoundException.class);

        as(TestCallers.editor());
        when(videoRepository.findNotTrashed()).thenReturn(videos);
        assertThat(service.videos(new VideoFilter(null, null, null, null, true))).hasSize(2);
        assertThat(service.visible(uuid(2)).getTitle()).isEqualTo("Väntar");
    }

    @Test
    void thisDayListsTheCallersVideosOfSpexThatPremieredOnTheDateOldestFirst() {
        final Video older = video(3L, "Nobel", VideoStatus.READY, true);
        final Video rehearsal = video(4L, "Genrepet", VideoStatus.READY, true);
        final Video other = video(5L, "Napoleon", VideoStatus.READY, true);

        older.setYear(1975);
        rehearsal.setParticipantsOnly(true);
        spex(ready, uuid(7), null, null, null);
        spex(older, uuid(8), null, null, null);
        spex(rehearsal, uuid(7), null, null, null);
        spex(other, uuid(9), null, null, null);
        when(videoRepository.findListed()).thenReturn(List.of(ready, other, older));
        lenient().when(videoRepository.findListedForParticipants()).thenReturn(List.of(rehearsal));
        when(spexService.premieredToday()).thenReturn(Set.of(uuid(7), uuid(8)));

        as(TestCallers.viewer());
        when(participationService.spexOf(TestCallers.viewer().subject())).thenReturn(Set.of());
        assertThat(service.thisDay()).extracting(VideoDto::title).containsExactly("Nobel", "Cleopatra");

        // A video for participants is there for those active in its spex
        when(participationService.spexOf(TestCallers.viewer().subject())).thenReturn(Set.of(uuid(7)));
        assertThat(service.thisDay()).extracting(VideoDto::title).containsExactly("Nobel", "Cleopatra", "Genrepet");

        when(spexService.premieredToday()).thenReturn(Set.of());
        assertThat(service.thisDay()).isEmpty();

        as(TestCallers.noAccess());
        assertThatThrownBy(() -> service.thisDay()).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void videosAreFilteredByCategoryYearSpexAndKind() {
        as(TestCallers.viewer());
        spex(ready, uuid(7), null, uuid(1), null);
        when(videoRepository.findListed()).thenReturn(List.of(ready));

        assertThat(service.videos(new VideoFilter(uuid(1), 2024, uuid(7), SHOW.getUuid(), null))).hasSize(1);
        assertThat(service.videos(new VideoFilter(null, null, null, uuid(103), null))).isEmpty();
        assertThat(service.videos(new VideoFilter(uuid(2), null, null, null, null))).isEmpty();
        assertThat(service.videos(new VideoFilter(null, null, uuid(8), null, null))).isEmpty();
    }

    @Test
    void videosOfAnOriginalIncludeThoseOfItsRevivalsAndOfSeveralSpex() {
        as(TestCallers.viewer());

        final Video revival = video(3L, "Cleopatra 2028", VideoStatus.READY, true);
        final Video jubilee = video(4L, "Jubileet", VideoStatus.READY, true);

        spex(ready, uuid(7), null, uuid(1), "Chalmersspexet");
        spex(revival, uuid(70), uuid(7), uuid(1), "Chalmersspexet");
        spex(jubilee, uuid(8), null, uuid(2), "Bobspexet");
        spex(jubilee, uuid(70), uuid(7), uuid(1), "Chalmersspexet");
        when(videoRepository.findListed()).thenReturn(List.of(ready, revival, jubilee));

        assertThat(service.videos(new VideoFilter(null, null, uuid(7), null, null))).extracting(VideoDto::title)
                .containsExactly("Cleopatra", "Cleopatra 2028", "Jubileet");
        assertThat(service.videos(new VideoFilter(null, null, uuid(70), null, null))).extracting(VideoDto::title)
                .containsExactly("Cleopatra 2028", "Jubileet");
        assertThat(service.videos(new VideoFilter(uuid(2), null, null, null, null))).extracting(VideoDto::title)
                .as("by the main spex's category").containsExactly("Jubileet");
        assertThat(VideoDtos.toDto(jubilee).spex()).extracting(VideoDtos.VideoSpexDto::familyId).containsExactly(uuid(8), uuid(7));
    }

    @Test
    void categoriesAndYearsComeFromListedVideos() {
        as(TestCallers.viewer());

        final Video older = video(3L, "Nobel", VideoStatus.READY, true);

        older.setYear(1975);
        spex(ready, uuid(7), null, uuid(1), "Chalmersspexet");
        spex(older, uuid(8), null, uuid(1), "Chalmersspexet");
        when(videoRepository.findListed()).thenReturn(List.of(ready, older));

        assertThat(service.categories()).extracting(category -> category.name() + ":" + category.videoCount()).containsExactly("Chalmersspexet:2");
        assertThat(service.years()).containsExactly(2024, 1975);
    }

    @Test
    void searchNeedsTwoCharactersAndEscapesWildcards() {
        as(TestCallers.viewer());

        assertThat(service.search("c")).isEmpty();
        service.search("50%");
        verify(videoRepository).search("%50\\%%", false);
    }

    @Test
    void withoutUserNothingIsRead() {
        as(TestCallers.noAccess());

        assertThatThrownBy(() -> service.videos(null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.recent(5)).isInstanceOf(AccessDeniedException.class);
    }

    // ---------------------------------------------------------------------------------------------------- editing

    @Test
    void aNewVideoTakesTitleAndYearFromItsSpexAndChecksTheDate() {
        as(TestCallers.editor());
        when(spexService.byId(uuid(7))).thenReturn(CLEOPATRA);

        final VideoDto created = service.create(new VideoInput(List.of(uuid(7)), null, null, null, " Premiären ", "2024-02-14", null, null));

        assertThat(created.title()).isEqualTo("Cleopatra");
        assertThat(created.year()).isEqualTo(2024);
        assertThat(created.kind().nameEn()).isEqualTo("Show");
        assertThat(created.performance()).isEqualTo("Premiären");
        assertThat(created.performanceDate()).isEqualTo(LocalDate.of(2024, 2, 14).toString());
        assertThatThrownBy(() -> service.create(new VideoInput(List.of(uuid(7)), null, null, null, null, "14/2", null, null)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.create(new VideoInput(List.of(), " ", null, null, null, null, null, null)))
                .isInstanceOf(BadRequestException.class);
        // Only a video about a spex is for participants
        assertThat(service.create(new VideoInput(List.of(uuid(7)), null, null, null, null, null, null, true)).participantsOnly()).isTrue();
        assertThatThrownBy(() -> service.create(new VideoInput(List.of(), "Jubileum", null, null, null, null, null, true)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void viewersCannotEditAndTrashedVideosCannotBeEdited() {
        as(TestCallers.viewer());
        assertThatThrownBy(() -> service.publish(uuid(1), false)).isInstanceOf(AccessDeniedException.class);

        as(TestCallers.editor());
        ready.setTrashedAt(NOW);
        assertThatThrownBy(() -> service.publish(uuid(1), false)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.publish(uuid(99), false)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void onlyReadyVideosArePublishedAndTheDateIsSetOnce() {
        as(TestCallers.editor());
        assertThatThrownBy(() -> service.publish(uuid(2), true)).isInstanceOf(BadRequestException.class);

        ready.setPublished(false);
        service.publish(uuid(1), true);
        assertThat(ready.getPublishedAt()).isEqualTo(NOW);
        verify(auditService).record("PUBLISH", "VIDEO", uuid(1), StoredText.of("audit.video.publish", "Cleopatra"));
    }

    @Test
    void editorsPublishManyReadyVideosAtOnceAsEachOneIsPublished() {
        final Video imported = video(3L, "Napoleon", VideoStatus.READY, false);
        final Video trashed = video(4L, "Gamla", VideoStatus.READY, false);

        trashed.setTrashedAt(NOW);
        videos.addAll(List.of(imported, trashed));

        as(TestCallers.viewer());
        assertThatThrownBy(() -> service.publishAll(null)).isInstanceOf(AccessDeniedException.class);

        as(TestCallers.editor());
        assertThatThrownBy(() -> service.publishAll(List.of(uuid(99)))).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.publishAll(LongStream.rangeClosed(1, VideoService.MAX_BULK + 1)
                .mapToObj(n -> uuid(n)).toList())).isInstanceOf(BadRequestException.class);
        // The published one, the one not processed yet and the trashed one are left as they are
        assertThat(service.publishAll(List.of(uuid(1), uuid(2), uuid(3), uuid(3), uuid(4)))).isEqualTo(1);
        assertThat(imported.isPublished()).isTrue();
        assertThat(imported.getPublishedAt()).isEqualTo(NOW);
        assertThat(waiting.isPublished()).isFalse();
        assertThat(trashed.isPublished()).isFalse();
        verify(auditService).record("PUBLISH", "VIDEO", uuid(3), StoredText.of("audit.video.publish", "Napoleon"));

        imported.setPublished(false);
        when(videoRepository.findNotTrashed()).thenReturn(List.of(ready, waiting, imported));
        assertThat(service.publishAll(null)).isEqualTo(1);
        assertThat(imported.isPublished()).isTrue();
        assertThat(service.publishAll(null)).isZero();
    }

    @Test
    void theFirstFileBecomesTheOriginalAndIsQueued() throws Exception {
        as(TestCallers.editor());

        final Path upload = Files.write(root.resolve("upload"), new byte[]{1, 2, 3});

        when(uploadService.claim("u-1", TestCallers.editor())).thenReturn(upload);
        when(uploadService.fileName("u-1")).thenReturn("Cleopatra 2024.MKV");

        final VideoDto result = service.setFile(uuid(2), "u-1");

        assertThat(result.status()).isEqualTo(VideoStatus.PROCESSING);
        assertThat(storage.original(waiting)).hasBinaryContent(new byte[]{1, 2, 3});
        assertThat(waiting.getOriginalName()).isEqualTo("Cleopatra 2024.MKV");
        assertThat(waiting.getOriginalSize()).isEqualTo(3);

        final ArgumentCaptor<ProcessingJob> job = ArgumentCaptor.forClass(ProcessingJob.class);

        verify(jobRepository).save(job.capture());
        assertThat(job.getValue().getSource()).isEqualTo("originals/" + waiting.getUuid() + "/original.mkv");
        verify(uploadService).release("u-1");
    }

    @Test
    void aReplacementWaitsBesideTheOriginalAndTheVideoKeepsPlaying() throws Exception {
        as(TestCallers.editor());
        ready.setOriginalExtension("mp4");

        final Path upload = Files.write(root.resolve("upload"), new byte[]{4});

        when(uploadService.claim("u-2", TestCallers.editor())).thenReturn(upload);
        when(uploadService.fileName("u-2")).thenReturn("ny.mov");

        assertThat(service.setFile(uuid(1), "u-2").status()).isEqualTo(VideoStatus.READY);
        assertThat(storage.originals(ready).resolve("pending-" + NOW.toEpochMilli() + ".mov")).exists();
        verify(auditService).record("REPLACE", "VIDEO", uuid(1), StoredText.of("audit.video.replaceFile", "Cleopatra"));
    }

    @Test
    void aRolledBackFileGoesBackToItsUploadAndTheOriginalStays() throws Exception {
        as(TestCallers.editor());
        waiting.setStatus(VideoStatus.FAILED);
        waiting.setOriginalExtension("mkv");
        Files.createDirectories(storage.originals(waiting));

        final Path original = Files.write(storage.original(waiting), new byte[]{9});
        final Path upload = Files.write(root.resolve("upload"), new byte[]{1, 2});

        when(uploadService.claim("u-1", TestCallers.editor())).thenReturn(upload);
        when(uploadService.fileName("u-1")).thenReturn("ny.mkv");

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.setFile(uuid(2), "u-1");
            // Until the commit, the old original is set aside, not deleted
            assertThat(original).hasBinaryContent(new byte[]{1, 2});
            complete(TransactionSynchronization.STATUS_ROLLED_BACK);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        assertThat(original).hasBinaryContent(new byte[]{9});
        assertThat(upload).hasBinaryContent(new byte[]{1, 2});
        try (var files = Files.list(storage.originals(waiting))) {
            assertThat(files).containsExactly(original);
        }
    }

    @Test
    void aCommittedFileReplacesTheOriginalItWasSetAsideFor() throws Exception {
        as(TestCallers.editor());
        waiting.setStatus(VideoStatus.FAILED);
        waiting.setOriginalExtension("mp4");
        Files.createDirectories(storage.originals(waiting));

        final Path original = Files.write(storage.original(waiting), new byte[]{9});
        final Path upload = Files.write(root.resolve("upload"), new byte[]{1, 2});

        when(uploadService.claim("u-1", TestCallers.editor())).thenReturn(upload);
        when(uploadService.fileName("u-1")).thenReturn("ny.mkv");

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.setFile(uuid(2), "u-1");
            complete(TransactionSynchronization.STATUS_COMMITTED);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        assertThat(original).doesNotExist();
        assertThat(upload).doesNotExist();
        try (var files = Files.list(storage.originals(waiting))) {
            assertThat(files).containsExactly(storage.original(waiting));
        }
        assertThat(storage.original(waiting)).hasBinaryContent(new byte[]{1, 2});
    }

    @Test
    void aRolledBackReplacementGoesBackToItsUpload() throws Exception {
        as(TestCallers.editor());
        ready.setOriginalExtension("mp4");
        Files.createDirectories(storage.originals(ready));

        final Path original = Files.write(storage.original(ready), new byte[]{9});
        final Path upload = Files.write(root.resolve("upload"), new byte[]{4});

        when(uploadService.claim("u-2", TestCallers.editor())).thenReturn(upload);
        when(uploadService.fileName("u-2")).thenReturn("ny.mov");

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.setFile(uuid(1), "u-2");
            complete(TransactionSynchronization.STATUS_ROLLED_BACK);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        assertThat(upload).hasBinaryContent(new byte[]{4});
        try (var files = Files.list(storage.originals(ready))) {
            assertThat(files).containsExactly(original);
        }
    }

    private static void complete(final int status) {
        TransactionSynchronizationManager.getSynchronizations().forEach(synchronization -> synchronization.afterCompletion(status));
    }

    @Test
    void aFileIsNotTakenWhileTheVideoIsBeingProcessed() {
        as(TestCallers.editor());
        when(jobRepository.existsByVideoIdAndStatusIn(eq(2L), any())).thenReturn(true);

        assertThatThrownBy(() -> service.setFile(uuid(2), "u-1")).isInstanceOf(BadRequestException.class);
        verify(uploadService, never()).claim(any(), any());
    }

    @Test
    void onlyAdminsReprocessAndOnlyWithAnOriginal() throws Exception {
        as(TestCallers.editor());
        assertThatThrownBy(() -> service.reprocess(uuid(1))).isInstanceOf(AccessDeniedException.class);

        as(TestCallers.admin());
        assertThatThrownBy(() -> service.reprocess(uuid(1))).isInstanceOf(BadRequestException.class);

        ready.setOriginalExtension("mp4");
        Files.createDirectories(storage.originals(ready));
        Files.write(storage.original(ready), new byte[]{1});
        service.reprocess(uuid(1));
        verify(jobRepository).save(any(ProcessingJob.class));
        assertThat(ready.getStatus()).isEqualTo(VideoStatus.READY);
    }

    @Test
    void thePosterIsTakenFromTheOriginalOrElseTheTopRendition() throws Exception {
        as(TestCallers.editor());
        assertThatThrownBy(() -> service.posterFrame(uuid(2), 10)).isInstanceOf(BadRequestException.class);

        final Rendition rendition = new Rendition();

        rendition.setHeight(720);
        ready.getRenditions().add(rendition);
        ready.setOriginalKept(false);
        Files.createDirectories(storage.hls(ready));
        Files.write(storage.uploadedPoster(ready), new byte[]{1});

        service.posterFrame(uuid(1), 12.5);

        verify(transcoder).poster(storage.generation(ready, 0).resolve("720/index.m3u8"), storage.poster(ready), 12.5);
        assertThat(storage.uploadedPoster(ready)).doesNotExist();
        assertThat(ready.getPosterSeconds()).isEqualTo(12.5);
        assertThat(ready.isPosterUploaded()).isFalse();
    }

    @Test
    void anUploadedPosterIsWritten() {
        as(TestCallers.editor());

        service.posterUpload(uuid(1), new byte[]{(byte) 0xFF, (byte) 0xD8}, "jpg");

        assertThat(storage.uploadedPoster(ready)).exists().hasFileName("poster-uploaded.jpg");
        assertThat(ready.isPosterUploaded()).isTrue();
    }

    @Test
    void anUploadedGifIsKeptAsAGifAndReplacesTheEarlierPoster() {
        as(TestCallers.editor());

        service.posterUpload(uuid(1), new byte[]{(byte) 0xFF, (byte) 0xD8}, "jpg");
        service.posterUpload(uuid(1), "GIF89a".getBytes(java.nio.charset.StandardCharsets.US_ASCII), "gif");

        assertThat(storage.uploadedPoster(ready)).exists().hasFileName("poster-uploaded.gif");
        assertThat(storage.uploadedPoster(ready, "jpg")).doesNotExist();
        assertThatThrownBy(() -> service.posterUpload(uuid(1), new byte[]{1}, "tif")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void chaptersAreReplacedSortedAndValidated() {
        as(TestCallers.editor());

        service.setChapters(uuid(1), List.of(new ChapterInput(90, " Finalen ", null, null), new ChapterInput(0, "Ouvertyr", uuid(12), "Ouvertyr")));

        assertThat(ready.getChapters()).extracting(Chapter::getTitle).containsExactly("Ouvertyr", "Finalen");
        assertThat(ready.getChapters().getFirst().getSpexifyTrackId()).isEqualTo(uuid(12));
        assertThatThrownBy(() -> service.setChapters(uuid(1), List.of(new ChapterInput(-1, "Fel", null, null)))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.setChapters(uuid(1), List.of(new ChapterInput(1, " ", null, null)))).isInstanceOf(BadRequestException.class);
    }

    @Test
    void subtitlesAreStoredPerLanguageAndReplaced() {
        as(TestCallers.editor());

        service.subtitleSet(uuid(1), "sv", "Svenska", "WEBVTT".getBytes());
        service.subtitleSet(uuid(1), "sv", " Svenska (ny) ", "WEBVTT\n\n".getBytes());

        assertThat(ready.getSubtitles()).extracting(Subtitle::getLabel).containsExactly("Svenska (ny)");
        assertThat(storage.subtitle(ready, "sv")).hasBinaryContent("WEBVTT\n\n".getBytes());
        assertThatThrownBy(() -> service.subtitleSet(uuid(1), "svenska", "Svenska", new byte[0])).isInstanceOf(BadRequestException.class);

        service.subtitleRemove(uuid(1), "sv");
        assertThat(ready.getSubtitles()).isEmpty();
        assertThat(storage.subtitle(ready, "sv")).doesNotExist();
    }

    @Test
    void onlyAdminsDeleteAndOnlyFromTheTrash() throws Exception {
        as(TestCallers.admin());
        assertThatThrownBy(() -> service.delete(uuid(1))).isInstanceOf(BadRequestException.class);

        Files.createDirectories(storage.hls(ready));
        service.trash(uuid(1), true);
        service.delete(uuid(1));

        assertThat(storage.hls(ready)).doesNotExist();
        verify(videoRepository).delete(ready);
    }

    @Test
    void emptyingTheTrashDeletesEveryTrashedVideo() {
        as(TestCallers.admin());
        when(videoRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc()).thenReturn(List.of(ready, waiting));

        service.emptyTrash();

        verify(videoRepository).delete(ready);
        verify(videoRepository).delete(waiting);
    }
}
