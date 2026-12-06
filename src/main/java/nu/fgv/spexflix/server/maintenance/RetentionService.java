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

package nu.fgv.spexflix.server.maintenance;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import nu.fgv.spexflix.server.user.AppUserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

/**
 * Deletes the users not seen for 36 months (product spec 7), with their watch progress, watch list, ratings, likes
 * and playlists.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Slf4j
@Service
public class RetentionService {

    static final int USER_MONTHS = 36;

    private final AppUserRepository userRepository;
    private final Clock clock;

    public RetentionService(final AppUserRepository userRepository, final Clock clock) {
        this.userRepository = userRepository;
        this.clock = clock;
    }

    @SchedulerLock(name = "retention", lockAtMostFor = "PT30M")
    @Transactional
    public void run() {
        final Instant before = clock.instant().atOffset(ZoneOffset.UTC).minusMonths(USER_MONTHS).toInstant();
        final long deleted = userRepository.deleteByLastSeenAtBefore(before);

        log.info("Deleted {} users not seen for {} months", deleted, USER_MONTHS);
    }
}
