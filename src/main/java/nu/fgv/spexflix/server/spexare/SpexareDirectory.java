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

package nu.fgv.spexflix.server.spexare;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import nu.fgv.spexflix.server.config.SpexregisterProperties;
import org.jspecify.annotations.Nullable;
import org.springframework.graphql.client.ClientGraphQlResponse;
import org.springframework.graphql.client.HttpSyncGraphQlClient;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Published spexare in Spexregister (role {@code MEDIA}), for credits: their names by id, and searching them by name
 * for editors to pick. A name is shown as Spexipedia shows it ({@link SpexareName}) and never stored: each is kept in
 * memory for at most ten minutes, and so is the answer that a spexare is not published. The names a page needs are
 * asked for at once. When Spexregister cannot be reached, or none is configured, names not kept are unknown; after a
 * failure Spexregister is left alone for a while, so that during an outage one request waits for the timeout, not
 * every one.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Slf4j
@Service
public class SpexareDirectory {

    static final String BY_IDS = """
            query MediaSpexare($ids: [ID!]!) {
                mediaSpexare(ids: $ids) { id nickname name firstName lastName }
            }""";
    static final String SEARCH = """
            query MediaSpexareSearch($q: String!) {
                mediaSpexareSearch(q: $q) { id nickname name firstName lastName }
            }""";
    static final Duration KEEP = Duration.ofMinutes(10);
    static final Duration QUIET_AFTER_FAILURE = Duration.ofSeconds(30);

    private final HttpSyncGraphQlClient graphQlClient;
    private final boolean enabled;
    private final Cache<UUID, Optional<String>> names = Caffeine.newBuilder().expireAfterWrite(KEEP).maximumSize(50_000).build();
    private volatile long quietUntil = System.nanoTime();

    public SpexareDirectory(final HttpSyncGraphQlClient spexregisterGraphQlClient, final SpexregisterProperties properties) {
        this.graphQlClient = spexregisterGraphQlClient;
        this.enabled = StringUtils.hasText(properties.graphqlUrl());
    }

    private static @Nullable SpexareDto toDto(final @Nullable Node node) {
        if (node == null || node.id() == null) {
            return null;
        }

        final String label = SpexareName.label(node.name(), node.firstName(), node.lastName(), node.nickname());

        return label == null ? null : new SpexareDto(node.id(), label);
    }

    /**
     * The names of the published spexare among the ids; a spexare that is not published, or whose name is unknown
     * because Spexregister cannot be reached, is left out.
     */
    public Map<UUID, String> names(final Collection<UUID> ids) {
        final Map<UUID, String> result = new HashMap<>();
        final Set<UUID> missing = new LinkedHashSet<>();

        for (final UUID id : ids) {
            final Optional<String> known = names.getIfPresent(id);

            if (known == null) {
                missing.add(id);
            } else {
                known.ifPresent(name -> result.put(id, name));
            }
        }
        if (!missing.isEmpty() && available()) {
            final List<Node> found = ask(BY_IDS, "ids", List.copyOf(missing), "mediaSpexare");

            if (found != null) {
                for (final Node node : found) {
                    final SpexareDto spexare = toDto(node);

                    if (spexare != null && missing.remove(spexare.id())) {
                        names.put(spexare.id(), Optional.of(spexare.name()));
                        result.put(spexare.id(), spexare.name());
                    }
                }
                missing.forEach(id -> names.put(id, Optional.empty()));
            }
        }
        return result;
    }

    /**
     * The name of a published spexare, or empty.
     */
    public Optional<String> name(final UUID id) {
        return Optional.ofNullable(names(List.of(id)).get(id));
    }

    /**
     * Published spexare whose name or nickname contains every word, by surname; empty when Spexregister cannot be
     * reached.
     */
    public List<SpexareDto> search(final String q) {
        if (!StringUtils.hasText(q) || !available()) {
            return List.of();
        }

        final List<Node> found = ask(SEARCH, "q", q.strip(), "mediaSpexareSearch");

        if (found == null) {
            return List.of();
        }
        final List<SpexareDto> result = found.stream().map(SpexareDirectory::toDto).filter(Objects::nonNull).toList();

        result.forEach(spexare -> names.put(spexare.id(), Optional.of(spexare.name())));
        return result;
    }

    private boolean available() {
        return enabled && System.nanoTime() - quietUntil >= 0;
    }

    private @Nullable List<Node> ask(final String document, final String variable, final Object value, final String field) {
        try {
            final ClientGraphQlResponse response = graphQlClient.document(document).variable(variable, value).executeSync();

            if (!response.isValid() || !response.getErrors().isEmpty()) {
                log.warn("Spexregister answered {} with errors: {}", field, response.getErrors());
                quiet();
                return null;
            }
            return response.field(field).toEntityList(Node.class);
        } catch (final RuntimeException e) {
            log.warn("Could not ask Spexregister for {}: {}", field, e.getMessage());
            quiet();
            return null;
        }
    }

    private void quiet() {
        quietUntil = System.nanoTime() + QUIET_AFTER_FAILURE.toNanos();
    }

    /**
     * A published spexare: their id and name as shown, nicknames between ”.
     */
    public record SpexareDto(UUID id, String name) {
    }

    record Node(@Nullable UUID id, @Nullable String nickname, @Nullable String name, @Nullable String firstName,
                @Nullable String lastName) {
    }
}
