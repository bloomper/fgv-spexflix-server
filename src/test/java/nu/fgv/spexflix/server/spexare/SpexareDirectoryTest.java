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

import nu.fgv.spexflix.server.config.SpexregisterProperties;
import org.junit.jupiter.api.Test;
import org.springframework.graphql.client.ClientGraphQlResponse;
import org.springframework.graphql.client.HttpSyncGraphQlClient;

import java.time.Duration;
import java.util.List;

import static nu.fgv.spexflix.server.util.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spexare's names from Spexregister, kept for a while.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class SpexareDirectoryTest {

    private final HttpSyncGraphQlClient client = mock(HttpSyncGraphQlClient.class, RETURNS_DEEP_STUBS);
    private final SpexareDirectory directory = new SpexareDirectory(client,
            new SpexregisterProperties("http://spexregister/api/graphql", Duration.ofMinutes(10)));

    @Test
    void namesAreAskedForOnceAndAnUnpublishedSpexareIsRememberedAsSuch() {
        final ClientGraphQlResponse response = mock(ClientGraphQlResponse.class, RETURNS_DEEP_STUBS);

        when(response.isValid()).thenReturn(true);
        when(response.getErrors()).thenReturn(List.of());
        when(response.field("mediaSpexare").toEntityList(SpexareDirectory.Node.class)).thenReturn(List.of(
                new SpexareDirectory.Node(uuid(1), "Basen", null, "Bertil", "Basson")));
        when(client.document(anyString()).variable(anyString(), any()).executeSync()).thenReturn(response);

        assertThat(directory.names(List.of(uuid(1), uuid(2)))).containsOnlyKeys(uuid(1)).containsValue("Bertil ”Basen” Basson");
        assertThat(directory.names(List.of(uuid(2), uuid(1)))).containsOnlyKeys(uuid(1));
        assertThat(directory.name(uuid(2))).isEmpty();
        verify(client.document(anyString()).variable(anyString(), any()), times(1)).executeSync();
    }

    @Test
    void afterSpexregisterFailsNamesAreUnknownAndItIsLeftAloneForAWhile() {
        when(client.document(anyString()).variable(anyString(), any()).executeSync()).thenThrow(new IllegalStateException("timed out"));

        assertThat(directory.names(List.of(uuid(1)))).isEmpty();
        assertThat(directory.names(List.of(uuid(1)))).isEmpty();
        assertThat(directory.search("bertil")).isEmpty();
        verify(client.document(anyString()).variable(anyString(), any()), times(1)).executeSync();
    }

    @Test
    void withoutSpexregisterNothingIsAsked() {
        final SpexareDirectory none = new SpexareDirectory(client, new SpexregisterProperties(" ", null));

        assertThat(none.names(List.of(uuid(1)))).isEmpty();
        assertThat(none.search("bertil")).isEmpty();
        verify(client, times(0)).document(anyString());
    }
}
