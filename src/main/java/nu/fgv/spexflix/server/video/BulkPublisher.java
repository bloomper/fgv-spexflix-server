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

import nu.fgv.spexflix.server.user.CallerService;
import nu.fgv.spexflix.server.util.error.BadRequestException;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Publishes many videos at once, after a migration: each exactly as publishing it on its own does (publishing date,
 * audit log), in a transaction of its own, so that what was published stays published if a later one fails.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class BulkPublisher {

    static final int MAX_IDS = 1000;

    private final VideoService videoService;
    private final CallerService callerService;

    public BulkPublisher(final VideoService videoService, final CallerService callerService) {
        this.videoService = videoService;
        this.callerService = callerService;
    }

    /**
     * EDITOR. Publishes the videos given, or without ids every unpublished one, when they are {@code READY} and outside
     * the trash; others, videos already published and unknown ones are left as they are.
     *
     * @return how many were published
     */
    public int videos(final @Nullable List<UUID> ids) {
        callerService.current().requireEditor();
        if (ids != null && ids.size() > MAX_IDS) {
            throw new BadRequestException("error.video.tooMany", MAX_IDS);
        }

        int published = 0;

        for (final UUID id : ids == null ? videoService.publishableIds() : ids.stream().distinct().toList()) {
            if (videoService.publishIfPublishable(id)) {
                published++;
            }
        }
        return published;
    }
}
