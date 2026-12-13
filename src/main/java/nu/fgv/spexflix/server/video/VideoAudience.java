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

import nu.fgv.spexflix.server.user.Caller;
import nu.fgv.spexflix.server.user.ParticipationService;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Who sees a listed video. Every member sees the published, processed videos outside the trash; a video for
 * participants only the members active in one of its spex, as Spexregister knows them, and editors. Spexipedia and
 * Spexify never get videos for participants ({@link Video#isListed()} and the repository's listed queries leave them
 * out).
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Component
public class VideoAudience {

    static final Comparator<Video> BY_YEAR_THEN_TITLE = Comparator
            .comparing(Video::getYear, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(Video::getTitle, Comparator.nullsLast(Comparator.naturalOrder()));

    private final VideoRepository videoRepository;
    private final ParticipationService participationService;

    public VideoAudience(final VideoRepository videoRepository, final ParticipationService participationService) {
        this.videoRepository = videoRepository;
        this.participationService = participationService;
    }

    /**
     * The spex the caller was active in; empty for editors (who see every video anyway) and service accounts.
     */
    public Set<UUID> participantIn(final Caller caller) {
        return caller.isUser() && !caller.isEditor()
                ? participationService.spexOf(caller.subject()) : Set.of();
    }

    /**
     * Whether the listed video is for the caller: every listed video, and one for participants when the caller is an
     * editor or was active in one of its spex.
     */
    public boolean sees(final Video video, final Caller caller) {
        if (video.isListed()) {
            return true;
        }
        if (!video.isParticipantsOnly() || !video.isListedForParticipants()) {
            return false;
        }
        return caller.isEditor() || video.isAboutAny(participantIn(caller));
    }

    /**
     * The listed videos for the caller, by year, newest first, then by title.
     */
    public List<Video> listed(final Caller caller) {
        final List<Video> everyone = videoRepository.findListed();

        if (!caller.isEditor() && participantIn(caller).isEmpty()) {
            return everyone;
        }

        final Set<UUID> spex = participantIn(caller);
        final List<Video> theirs = videoRepository.findListedForParticipants().stream()
                .filter(video -> caller.isEditor() || video.isAboutAny(spex))
                .toList();

        return theirs.isEmpty() ? everyone
                : Stream.concat(everyone.stream(), theirs.stream()).filter(Objects::nonNull).sorted(BY_YEAR_THEN_TITLE).toList();
    }
}
