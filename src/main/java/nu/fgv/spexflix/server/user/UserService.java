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

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Who has used Spexflix, for admins. Access itself is granted and removed in Keycloak.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class UserService {

    private final AppUserRepository repository;
    private final CallerService callerService;

    public UserService(final AppUserRepository repository, final CallerService callerService) {
        this.repository = repository;
        this.callerService = callerService;
    }

    /**
     * ADMIN. Everyone who has used Spexflix, most recently seen first.
     */
    @Transactional(readOnly = true)
    public List<UserSummaryDto> users() {
        callerService.current().requireAdmin();
        return repository.findAllByOrderByLastSeenAtDesc().stream()
                .map(user -> new UserSummaryDto(user.getSubject(), user.getUsername(), user.getDisplayName(), user.getLastSeenAt()))
                .toList();
    }

    /**
     * @param id the user's subject in Keycloak, as the audit log names them
     */
    public record UserSummaryDto(String id, String username, @Nullable String displayName, Instant lastSeenAt) {
    }
}
