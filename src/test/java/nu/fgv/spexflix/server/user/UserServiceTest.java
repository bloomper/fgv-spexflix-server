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

package nu.fgv.spexflix.server.user;

import nu.fgv.spexflix.server.TestCallers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The admin's list of who has used Spexflix.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    private static final Instant SEEN = Instant.parse("2026-11-01T10:00:00Z");
    @Mock
    private AppUserRepository repository;
    @Mock
    private CallerService callerService;
    @InjectMocks
    private UserService service;

    @Test
    void adminsSeeWhoHasUsedSpexflixAndWhen() {
        final AppUser tina = new AppUser();

        tina.setSubject("s-tina");
        tina.setUsername("tina@example.org");
        tina.setDisplayName("Tina Tittare");
        tina.setLastSeenAt(SEEN);
        when(callerService.current()).thenReturn(TestCallers.admin());
        when(repository.findAllByOrderByLastSeenAtDesc()).thenReturn(List.of(tina));

        assertThat(service.users()).containsExactly(new UserService.UserSummaryDto("s-tina", "tina@example.org", "Tina Tittare", SEEN));
    }

    @Test
    void nobodyElseSeesTheUsers() {
        when(callerService.current()).thenReturn(TestCallers.editor());
        assertThatThrownBy(() -> service.users()).isInstanceOf(AccessDeniedException.class);

        when(callerService.current()).thenReturn(TestCallers.viewer());
        assertThatThrownBy(() -> service.users()).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(repository);
    }
}
