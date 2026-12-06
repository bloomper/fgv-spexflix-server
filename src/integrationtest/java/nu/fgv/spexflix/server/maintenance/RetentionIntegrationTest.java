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

import nu.fgv.spexflix.server.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Retention (product spec 7): a user not seen for 36 months is deleted with what they kept in Spexflix.
 */
class RetentionIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MaintenanceJobs jobs;

    @Test
    void aUserNotSeenFor36MonthsIsDeletedWithTheirData() {
        graphQl(VIEWER).document("mutation { playlistCreate(input: {name: \"Mina favoriter\", isPublic: false}) { id } }")
                .execute().path("playlistCreate.id").hasValue();
        graphQl(ADMIN).document("{ me { username } }").execute().path("me.username").hasValue();
        jdbcClient.sql("UPDATE app_user SET last_seen_at = :t WHERE username = :u")
                .param("t", Timestamp.from(Instant.now().atOffset(ZoneOffset.UTC).minusMonths(37).toInstant()))
                .param("u", VIEWER)
                .update();

        assertThat(jobs.run(MaintenanceJob.RETENTION)).isTrue();
        assertThat(jobs.lastRun(MaintenanceJob.RETENTION)).hasValueSatisfying(run -> assertThat(run.succeeded()).isTrue());

        assertThat(jdbcClient.sql("SELECT username FROM app_user").query(String.class).list()).containsExactly(ADMIN);
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM playlist").query(Long.class).single()).isZero();
    }
}
