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

package nu.fgv.spexflix.server.audit;

import nu.fgv.spexflix.server.TestCallers;
import nu.fgv.spexflix.server.user.CallerService;
import nu.fgv.spexflix.server.util.StoredText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Who a change is logged as made by.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class AuditServiceTest {

    @Mock
    private AuditEntryRepository repository;
    @Mock
    private CallerService callerService;

    @Test
    void aChangeIsLoggedUnderTheCallerOrSpexflixItself() {
        final AuditService service = new AuditService(repository, callerService,
                Clock.fixed(Instant.parse("2026-11-01T10:00:00Z"), ZoneOffset.UTC));

        when(callerService.currentIfAny()).thenReturn(Optional.empty()).thenReturn(Optional.of(TestCallers.editor()));
        service.record("UPDATE", "VIDEO", null, StoredText.of("audit.settings.update"));
        verify(repository).save(argThat(entry -> "system".equals(entry.getActorSubject()) && "Spexflix".equals(entry.getActorName())));

        service.record("UPDATE", "VIDEO", null, StoredText.of("audit.settings.update"));
        verify(repository).save(argThat(entry -> TestCallers.editor().subject().equals(entry.getActorSubject())));
    }
}
