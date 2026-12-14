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

package nu.fgv.spexflix.server.config;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Spexregister, asked (role {@code MEDIA} on {@code fgv-spexregister}) which spex a member was active in, for videos
 * shown only to those active in their spex, and for the names of the spexare credited on videos.
 *
 * @param graphqlUrl    Spexregister's GraphQL API, e.g. {@code http://spexregister-api:8080/api/graphql}; empty for
 *                      none, and then such videos are seen by editors only and credited spexare are unnamed
 * @param participation how long the answer for a member is kept
 * @author Anders Jacobsson
 * @since 1.0
 */
@ConfigurationProperties(prefix = "spexflix.spexregister")
public record SpexregisterProperties(@Nullable String graphqlUrl, @Nullable Duration participation) {
}
