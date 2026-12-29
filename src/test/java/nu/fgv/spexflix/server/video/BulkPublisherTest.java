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

import nu.fgv.spexflix.server.TestCallers;
import nu.fgv.spexflix.server.user.CallerService;
import nu.fgv.spexflix.server.util.error.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static nu.fgv.spexflix.server.util.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Publishing many videos at once: each one as on its own, and only by editors.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class BulkPublisherTest {

    @Mock
    private VideoService videoService;
    @Mock
    private CallerService callerService;
    @InjectMocks
    private BulkPublisher publisher;

    @BeforeEach
    void setUp() {
        when(callerService.current()).thenReturn(TestCallers.editor());
    }

    @Test
    void withoutIdsEveryPublishableVideoIsPublishedAndCounted() {
        when(videoService.publishableIds()).thenReturn(List.of(uuid(1), uuid(2), uuid(3)));
        when(videoService.publishIfPublishable(any(UUID.class))).thenReturn(true, false, true);

        assertThat(publisher.videos(null)).isEqualTo(2);
        verify(videoService, times(3)).publishIfPublishable(any(UUID.class));
    }

    @Test
    void theVideosGivenArePublishedOnceEach() {
        when(videoService.publishIfPublishable(any(UUID.class))).thenReturn(true);

        assertThat(publisher.videos(List.of(uuid(1), uuid(2), uuid(1)))).isEqualTo(2);
        verify(videoService).publishIfPublishable(uuid(1));
        verify(videoService).publishIfPublishable(uuid(2));
        verify(videoService, never()).publishableIds();
    }

    @Test
    void atMostAThousandAtATime() {
        assertThatThrownBy(() -> publisher.videos(Collections.nCopies(BulkPublisher.MAX_IDS + 1, uuid(1))))
                .isInstanceOf(BadRequestException.class);
        verify(videoService, never()).publishIfPublishable(any(UUID.class));
    }

    @Test
    void onlyEditorsPublish() {
        when(callerService.current()).thenReturn(TestCallers.viewer());

        assertThatThrownBy(() -> publisher.videos(null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> publisher.videos(List.of(uuid(1)))).isInstanceOf(AccessDeniedException.class);
        verify(videoService, never()).publishableIds();
    }
}
