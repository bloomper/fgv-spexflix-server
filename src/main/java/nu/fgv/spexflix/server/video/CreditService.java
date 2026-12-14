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
import nu.fgv.spexflix.server.spexare.SpexareDirectory;
import nu.fgv.spexflix.server.spexare.SpexareDirectory.SpexareDto;
import nu.fgv.spexflix.server.user.Caller;
import nu.fgv.spexflix.server.user.CallerService;
import nu.fgv.spexflix.server.util.StoredText;
import nu.fgv.spexflix.server.util.error.BadRequestException;
import nu.fgv.spexflix.server.util.error.ResourceNotFoundException;
import nu.fgv.spexflix.server.video.VideoDtos.VideoDto;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.text.Collator;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Who takes part in the videos ("Medverkande"), like Spexify's credits of its songs: editors list spexare, picked in
 * Spexregister, and people outside FGV by name, with what each does or plays, and everyone can see a person's videos.
 *
 * <p>A spexare is told apart by their id and shown by the name Spexregister has for them ({@link SpexareDirectory}),
 * so that each has one name; one Spexregister does not name (unpublished, or Spexregister unavailable) is shown to
 * editors only, without a name, so that saving the credits keeps them. Names of people outside FGV are told apart
 * without regard to case or surrounding space, and shown as first written. Listeners see the credits of listed videos;
 * EDITOR those of every video outside the trash.</p>
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class CreditService {

    static final int MAX_CREDITS = 300;
    private static final int MAX_TEXT = 255;
    private static final Collator COLLATOR = Collator.getInstance(Locale.of("sv"));

    private final VideoRepository videoRepository;
    private final CallerService callerService;
    private final AuditService auditService;
    private final VideoAudience audience;
    private final SpexareDirectory spexareDirectory;

    public CreditService(final VideoRepository videoRepository, final CallerService callerService, final AuditService auditService,
                         final VideoAudience audience, final SpexareDirectory spexareDirectory) {
        this.videoRepository = videoRepository;
        this.callerService = callerService;
        this.auditService = auditService;
        this.audience = audience;
        this.spexareDirectory = spexareDirectory;
    }

    static String key(final String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    private static @Nullable String clean(final @Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }

        final String stripped = value.strip().replaceAll("\\s+", " ");

        return stripped.length() > MAX_TEXT ? stripped.substring(0, MAX_TEXT) : stripped;
    }

    private boolean visible(final Video video, final Caller caller) {
        return caller.isEditor() ? !video.isTrashed() : audience.sees(video, caller);
    }

    private List<Video> visibleVideos(final Caller caller) {
        return caller.isEditor() ? videoRepository.findNotTrashed() : audience.listed(caller);
    }

    /**
     * The names of the spexare credited in the videos, asked for at once.
     */
    private Map<UUID, String> spexareNames(final Collection<Video> videos) {
        final Set<UUID> ids = new LinkedHashSet<>();

        videos.forEach(video -> video.getCredits().stream().map(Credit::getSpexareId).filter(Objects::nonNull).forEach(ids::add));
        return ids.isEmpty() ? Map.of() : spexareDirectory.names(ids);
    }

    /**
     * The name a credit is shown by: Spexregister's for a spexare, null when it has none to give.
     */
    private static @Nullable String shownName(final Credit credit, final Map<UUID, String> spexareNames) {
        return credit.getSpexareId() == null ? credit.getName() : spexareNames.get(credit.getSpexareId());
    }

    /**
     * The credits of some videos, in their order. A spexare without a name is left out, except for editors.
     */
    @Transactional(readOnly = true)
    public Map<UUID, List<CreditDto>> creditsOf(final Collection<UUID> videoIds) {
        final Caller caller = callerService.current();
        final Map<UUID, List<CreditDto>> result = new HashMap<>();

        caller.requireUser();

        final List<Video> videos = videoRepository.findByUuidIn(videoIds);
        final Map<UUID, String> names = spexareNames(videos);

        for (final Video video : videos) {
            result.put(video.getUuid(), video.getCredits().stream()
                    .map(credit -> new CreditDto(shownName(credit, names), credit.getRole(), credit.getSpexareId()))
                    .filter(credit -> credit.name() != null || caller.isEditor())
                    .toList());
        }
        return result;
    }

    /**
     * Everyone credited in the videos the caller sees, spexare by id and others by name, with how many videos each.
     * A spexare without a name is left out.
     */
    @Transactional(readOnly = true)
    public List<CreditCountDto> credits() {
        final Caller caller = callerService.current();

        caller.requireUser();

        final List<Video> videos = visibleVideos(caller);
        final Map<UUID, String> spexareNames = spexareNames(videos);
        final Map<String, CreditCountDto> people = new LinkedHashMap<>();
        final Map<String, Set<Long>> counted = new HashMap<>();

        for (final Video video : videos) {
            for (final Credit credit : video.getCredits()) {
                final String name = shownName(credit, spexareNames);

                if (name == null) {
                    continue;
                }

                final String key = credit.getSpexareId() == null ? "n:" + key(name) : "s:" + credit.getSpexareId();

                people.putIfAbsent(key, new CreditCountDto(name, 0, credit.getSpexareId()));
                counted.computeIfAbsent(key, _ -> new LinkedHashSet<>()).add(video.getId());
            }
        }
        return people.entrySet().stream()
                .map(entry -> new CreditCountDto(entry.getValue().name(), counted.get(entry.getKey()).size(), entry.getValue().spexareId()))
                .sorted(Comparator.comparing(CreditCountDto::name, COLLATOR))
                .toList();
    }

    /**
     * The videos the caller sees that credit a spexare, or someone outside FGV by name (regardless of case), newest
     * first, each with what they do in it. Exactly one of the two is given.
     */
    @Transactional(readOnly = true)
    public List<CreditedVideoDto> creditVideos(final @Nullable String name, final @Nullable UUID spexareId) {
        final Caller caller = callerService.current();

        caller.requireUser();
        if ((spexareId == null) == !StringUtils.hasText(name)) {
            throw new BadRequestException("error.credit.invalid");
        }

        final String wanted = name == null ? "" : key(name);
        final Predicate<Credit> matches = spexareId != null
                ? credit -> spexareId.equals(credit.getSpexareId())
                : credit -> credit.getSpexareId() == null && credit.getName() != null && key(credit.getName()).equals(wanted);

        return visibleVideos(caller).stream()
                .filter(video -> visible(video, caller))
                .flatMap(video -> video.getCredits().stream()
                        .filter(matches)
                        .findFirst()
                        .map(credit -> new CreditedVideoDto(VideoDtos.toDto(video), credit.getRole()))
                        .stream())
                .sorted(Comparator.comparing((CreditedVideoDto entry) -> entry.video().year(),
                        Comparator.nullsLast(Comparator.<Integer>reverseOrder())).thenComparing(entry -> entry.video().title()))
                .toList();
    }

    /**
     * A published spexare, by the name Spexregister has for them; empty when Spexregister does not name them.
     */
    @Transactional(readOnly = true)
    public Optional<SpexareDto> spexare(final UUID id) {
        callerService.current().requireUser();
        return spexareDirectory.name(id).map(name -> new SpexareDto(id, name));
    }

    /**
     * Published spexare matching a name, for editors to credit.
     */
    public List<SpexareDto> spexareSearch(final String q) {
        callerService.current().requireEditor();
        return spexareDirectory.search(q);
    }

    /**
     * Replaces a video's credits, kept in the given order: a spexare when an id is given, otherwise someone outside FGV
     * by name. Rows with neither are left out.
     */
    @Transactional
    public VideoDto setCredits(final UUID videoId, final List<CreditInput> inputs) {
        callerService.current().requireEditor();

        final Video video = videoRepository.findByUuid(videoId)
                .orElseThrow(() -> new ResourceNotFoundException("error.video.notFound", videoId));

        if (video.isTrashed()) {
            throw new BadRequestException("error.video.trashed");
        }

        final List<Credit> credits = inputs.stream()
                .filter(input -> input.spexareId() != null || clean(input.name()) != null)
                .map(input -> input.spexareId() != null
                        ? Credit.spexare(input.spexareId(), clean(input.role()))
                        : new Credit(Objects.requireNonNull(clean(input.name())), clean(input.role())))
                .toList();

        if (credits.size() > MAX_CREDITS) {
            throw new BadRequestException("error.credit.invalid");
        }
        video.getCredits().clear();
        video.getCredits().addAll(credits);
        auditService.record("UPDATE", "VIDEO", video.getUuid(), StoredText.of("audit.video.credits", video.getTitle()));
        return VideoDtos.toDto(video);
    }

    /**
     * A credit as shown: the name is null only for a spexare Spexregister does not name, shown to editors only.
     */
    public record CreditDto(@Nullable String name, @Nullable String role, @Nullable UUID spexareId) {
    }

    public record CreditCountDto(String name, int videoCount, @Nullable UUID spexareId) {
    }

    public record CreditedVideoDto(VideoDto video, @Nullable String role) {
    }

    public record CreditInput(@Nullable String name, @Nullable String role, @Nullable UUID spexareId) {
    }
}
