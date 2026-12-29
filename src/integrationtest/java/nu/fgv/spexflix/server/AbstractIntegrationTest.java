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

package nu.fgv.spexflix.server;

import com.github.tomakehurst.wiremock.WireMockServer;
import dasniko.testcontainers.keycloak.KeycloakContainer;
import jakarta.ws.rs.core.Response;
import nu.fgv.spexflix.server.processing.Ffmpeg;
import nu.fgv.spexflix.server.processing.MediaStorage;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.ClientResource;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.json.JacksonJsonParser;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cache.CacheManager;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.graphql.test.tester.HttpGraphQlTester;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * MySQL and Keycloak (with the committed copy of {@code fgv-keycloak}'s realm plus fictitious users) in Testcontainers,
 * and WireMock standing in for Spexipedia's and Spexify's GraphQL APIs. The worker runs in the application, so
 * uploads are processed for real with ffmpeg. Every test starts from empty tables and an empty media folder.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integrationtest")
public abstract class AbstractIntegrationTest {

    protected static final String DOMAIN = "@spexflix.test";
    protected static final String VIEWER = "tittare" + DOMAIN;
    protected static final String EDITOR = "redaktor" + DOMAIN;
    protected static final String ADMIN = "admin" + DOMAIN;
    protected static final String NO_ACCESS = "utan" + DOMAIN;
    protected static final String BOTH = "bada" + DOMAIN;
    protected static final String PASSWORD = "s3cr3t-s3cr3t";
    protected static final String CLIENT_ID = "fgv-spexflix";
    protected static final String SPEXIFY_SERVICE_CLIENT_ID = "fgv-spexify-service";
    protected static final String MCP_CLIENT_ID = "fgv-spexflix-mcp";
    /**
     * A public client that the MCP endpoint accepts as authorized party in the tests, but whose tokens lack its
     * audience.
     */
    protected static final String UNBOUND_MCP_CLIENT_ID = "fgv-spexflix-mcp-unbound";
    protected static final String MCP_PATH = "/api/mcp";
    protected static final String SPEX_ID = "00000000-0000-7000-8000-000000000001";
    /**
     * Spexregister's GraphQL API, on the same WireMock server as Spexipedia's.
     */
    protected static final String SPEXREGISTER_GRAPHQL = "/spexregister/api/graphql";
    // Bound to 127.0.0.1, as the application (server.address): bound to every address, they may get a port that another
    // program listens on there, which then gets the requests
    protected static final WireMockServer SPEXIPEDIA = new WireMockServer(options().bindAddress("127.0.0.1").dynamicPort());
    protected static final WireMockServer SPEXIFY = new WireMockServer(options().bindAddress("127.0.0.1").dynamicPort());
    protected static final Path MEDIA = Path.of("build/integrationtest-data/media").toAbsolutePath();
    private static final String REALM = "fgv";
    private static final JacksonJsonParser JSON = new JacksonJsonParser();
    private static final Map<String, String> SECRETS = clientSecrets();
    private static final Map<String, String> TOKENS = new ConcurrentHashMap<>();
    @ServiceConnection
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withTmpFs(Map.of("/var/lib/mysql", "rw"))
            .withCommand("mysqld", "--innodb-flush-log-at-trx-commit=0", "--innodb-doublewrite=0", "--skip-log-bin", "--performance-schema=OFF");
    private static final KeycloakContainer KEYCLOAK = new KeycloakContainer("quay.io/keycloak/keycloak:26.8").withRealmImportFile("/realm/fgv.json");

    static {
        Startables.deepStart(MYSQL, KEYCLOAK).join();
        SPEXIPEDIA.start();
        SPEXIFY.start();
        prepareKeycloak();
    }

    @LocalServerPort
    protected int localPort;
    @Autowired
    protected JdbcClient jdbcClient;
    @Autowired
    protected MediaStorage storage;
    @Autowired
    protected Ffmpeg ffmpeg;
    @Autowired
    private CacheManager cacheManager;

    @DynamicPropertySource
    static void properties(final DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> KEYCLOAK.getAuthServerUrl() + "/realms/" + REALM);
        registry.add("spring.security.oauth2.client.registration.fgv-spexflix-service.client-secret", () -> SECRETS.get("fgv-spexflix-service"));
        registry.add("spexflix.keycloak.url", KEYCLOAK::getAuthServerUrl);
        registry.add("spexflix.media.root", MEDIA::toString);
        registry.add("spexflix.spexipedia.graphql-url", () -> SPEXIPEDIA.baseUrl() + "/api/graphql");
        // Tests pull the feed themselves
        registry.add("spexflix.spexipedia.sync-enabled", () -> "false");
        registry.add("spexflix.spexify.graphql-url", () -> SPEXIFY.baseUrl() + "/api/graphql");
        registry.add("spexflix.spexregister.graphql-url", () -> SPEXIPEDIA.baseUrl() + SPEXREGISTER_GRAPHQL);
    }

    /**
     * The client secrets in the committed realm copy, which are not real secrets.
     */
    private static Map<String, String> clientSecrets() {
        try (InputStream stream = AbstractIntegrationTest.class.getResourceAsStream("/realm/fgv.json")) {
            final Map<String, Object> realm = JSON.parseMap(new String(Objects.requireNonNull(stream).readAllBytes(), StandardCharsets.UTF_8));
            final Map<String, String> secrets = new ConcurrentHashMap<>();

            for (final Object client : (List<?>) realm.get("clients")) {
                if (client instanceof Map<?, ?> map && map.get("secret") instanceof String secret) {
                    secrets.put(String.valueOf(map.get("clientId")), secret);
                }
            }
            return secrets;
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void prepareKeycloak() {
        try (Keycloak admin = KEYCLOAK.getKeycloakAdminClient()) {
            final RealmResource realm = admin.realm(REALM);
            final ClientRepresentation web = realm.clients().findByClientId(CLIENT_ID).getFirst();

            web.setDirectAccessGrantsEnabled(true);
            realm.clients().get(web.getId()).update(web);

            final ClientRepresentation mcp = realm.clients().findByClientId(MCP_CLIENT_ID).getFirst();

            mcp.setDirectAccessGrantsEnabled(true);
            mcp.setConsentRequired(false);
            realm.clients().get(mcp.getId()).update(mcp);

            final ClientRepresentation unbound = new ClientRepresentation();

            unbound.setClientId(UNBOUND_MCP_CLIENT_ID);
            unbound.setPublicClient(true);
            unbound.setDirectAccessGrantsEnabled(true);
            realm.clients().create(unbound).close();

            createUser(realm, VIEWER, "Lisa", List.of("USER"));
            createUser(realm, EDITOR, "Erik", List.of("USER", "EDITOR"));
            createUser(realm, ADMIN, "Anna", List.of("USER", "ADMIN"));
            createUser(realm, NO_ACCESS, "Nils", List.of());
            grantClientRoles(realm, createUser(realm, BOTH, "Bodil", List.of("USER")), "fgv-spexify", List.of("USER"));
        }
    }

    private static String createUser(final RealmResource realm, final String email, final String firstName, final List<String> roles) {
        final CredentialRepresentation credential = new CredentialRepresentation();
        final UserRepresentation user = new UserRepresentation();

        credential.setType(CredentialRepresentation.PASSWORD);
        credential.setValue(PASSWORD);
        credential.setTemporary(false);
        user.setUsername(email);
        user.setEmail(email);
        user.setFirstName(firstName);
        user.setLastName("Test");
        user.setEnabled(true);
        user.setEmailVerified(true);
        user.setCredentials(List.of(credential));

        try (Response response = realm.users().create(user)) {
            final String path = response.getLocation().getPath();
            final String userId = path.substring(path.lastIndexOf('/') + 1);

            grantClientRoles(realm, userId, CLIENT_ID, roles);
            return userId;
        }
    }

    private static void grantClientRoles(final RealmResource realm, final String userId, final String clientId, final List<String> roles) {
        if (roles.isEmpty()) {
            return;
        }

        final ClientResource client = realm.clients().get(realm.clients().findByClientId(clientId).getFirst().getId());
        final List<RoleRepresentation> representations = roles.stream().map(role -> client.roles().get(role).toRepresentation()).toList();

        realm.users().get(userId).roles().clientLevel(client.toRepresentation().getId()).add(representations);
    }

    /**
     * A user as Spexregister's sample data creates them: with roles on Spexregister's client only.
     */
    protected static void createSpexregisterUser(final String email) {
        try (Keycloak admin = KEYCLOAK.getKeycloakAdminClient()) {
            final RealmResource realm = admin.realm(REALM);

            grantClientRoles(realm, createUser(realm, email, "Spexregister", List.of()), "fgv-spexregister", List.of("USER"));
        }
    }

    /**
     * The client roles a user has on {@code fgv-spexflix}, or empty when the user does not exist.
     */
    protected static List<String> spexflixRoles(final String email) {
        try (Keycloak admin = KEYCLOAK.getKeycloakAdminClient()) {
            final RealmResource realm = admin.realm(REALM);
            final List<UserRepresentation> users = realm.users().searchByEmail(email, true);

            if (users.isEmpty()) {
                return List.of();
            }

            final String clientUuid = realm.clients().findByClientId(CLIENT_ID).getFirst().getId();

            return realm.users().get(users.getFirst().getId()).roles().clientLevel(clientUuid).listAll().stream()
                    .map(RoleRepresentation::getName).sorted().toList();
        }
    }

    /**
     * A user's access token from {@code fgv-spexify}, by password grant.
     */
    protected static String token(final String user) {
        return TOKENS.computeIfAbsent(CLIENT_ID + ":" + user, _ -> requestToken(Map.of(
                "grant_type", "password", "client_id", CLIENT_ID, "client_secret", SECRETS.get(CLIENT_ID),
                "username", user, "password", PASSWORD, "scope", "openid")));
    }

    /**
     * A user's access token from a public client, e.g. {@value #MCP_CLIENT_ID}, by password grant.
     */
    protected static String publicClientToken(final String user, final String clientId) {
        return TOKENS.computeIfAbsent(clientId + ":" + user, _ -> requestToken(Map.of(
                "grant_type", "password", "client_id", clientId, "username", user, "password", PASSWORD, "scope", "openid")));
    }

    /**
     * A user's access token from the MCP client {@value #MCP_CLIENT_ID}.
     */
    protected static String mcpToken(final String user) {
        return publicClientToken(user, MCP_CLIENT_ID);
    }

    /**
     * Spexify's service account's access token, by client credentials.
     */
    protected static String spexifyServiceToken() {
        return serviceToken(SPEXIFY_SERVICE_CLIENT_ID);
    }

    /**
     * A service account's access token, by client credentials, e.g. {@code fgv-spexipedia-service}.
     */
    protected static String serviceToken(final String clientId) {
        return TOKENS.computeIfAbsent(clientId, _ -> requestToken(Map.of(
                "grant_type", "client_credentials", "client_id", clientId, "client_secret", SECRETS.get(clientId))));
    }

    /**
     * A user's ID token from {@code fgv-spexflix}, which the API must refuse in place of an access token.
     */
    protected static String idToken(final String user) {
        return "Bearer " + requestTokens(Map.of(
                "grant_type", "password", "client_id", CLIENT_ID, "client_secret", SECRETS.get(CLIENT_ID),
                "username", user, "password", PASSWORD, "scope", "openid")).get("id_token");
    }

    private static String requestToken(final Map<String, String> parameters) {
        return "Bearer " + requestTokens(parameters).get("access_token");
    }

    private static Map<String, Object> requestTokens(final Map<String, String> parameters) {
        final MultiValueMap<String, String> form = new LinkedMultiValueMap<>();

        parameters.forEach(form::add);

        final String response = RestClient.create()
                .post()
                .uri(KEYCLOAK.getAuthServerUrl() + "/realms/" + REALM + "/protocol/openid-connect/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(String.class);

        return JSON.parseMap(response);
    }

    /**
     * Asserts that the response has an error with the given {@code extensions.classification}, e.g. {@code FORBIDDEN}.
     */
    protected static void expectError(final GraphQlTester.Response response, final String code) {
        response.errors().satisfy(errors -> assertThat(errors)
                .as("errors")
                .anySatisfy(error -> assertThat(String.valueOf(error.getErrorType())).isEqualTo(code)));
    }

    /**
     * Spexipedia answering with spex {@value #SPEX_ID}, Cleopatra 2024.
     */
    protected static void spexipediaUp() {
        SPEXIPEDIA.resetAll();
        SPEXIPEDIA.stubFor(post(urlEqualTo("/api/graphql"))
                .withRequestBody(containing("SpexById"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        {"data": {"spex": {"id": "00000000-0000-7000-8000-000000000001", "year": "2024", "title": "Cleopatra", "revival": false,
                                           "retired": false, "parent": null, "poster": null,
                                           "category": {"id": "00000000-0000-7000-8000-000000000001", "name": "Chalmersspexet"}}}}""")));
    }

    /**
     * Spexregister answering that every member was active in these spex (role {@code MEDIA}).
     */
    protected static void activeIn(final String... spexIds) {
        final String ids = java.util.Arrays.stream(spexIds).map(id -> "\"" + id + "\"").collect(java.util.stream.Collectors.joining(", "));

        SPEXIPEDIA.stubFor(post(urlEqualTo(SPEXREGISTER_GRAPHQL))
                .withRequestBody(containing("MediaUserSpex"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json")
                        .withBody("{\"data\": {\"mediaUserSpex\": [" + ids + "]}}")));
    }

    protected static void spexipediaDown() {
        SPEXIPEDIA.resetAll();
        SPEXIPEDIA.stubFor(post(urlEqualTo("/api/graphql")).willReturn(aResponse().withStatus(503)));
    }

    /**
     * Spexify answering with one published track of spex {@value #SPEX_ID}.
     */
    protected static void spexifyUp() {
        SPEXIFY.resetAll();
        SPEXIFY.stubFor(post(urlEqualTo("/api/graphql"))
                .withRequestBody(containing("SpexTracks"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                        {"data": {"spexTracks": [{"id": "00000000-0000-7000-8000-000000000011", "title": "Ouvertyr", "discNumber": 1, "trackNumber": 1,
                                                  "albumId": "00000000-0000-7000-8000-000000000005", "albumTitle": "Cleopatra", "spexId": "00000000-0000-7000-8000-000000000001"}]}}""")));
    }

    @BeforeEach
    void resetState() throws IOException {
        jdbcClient.sql("SET FOREIGN_KEY_CHECKS = 0").update();
        for (final String table : List.of("import_key", "audit_entry", "video_collection_video", "video_collection", "video_rating", "watch_list_entry", "watch_progress", "processing_job", "video_spex",
                "chapter", "subtitle", "rendition", "playlist_item", "playlist", "video", "upload_session", "app_user", "spexipedia_category")) {
            jdbcClient.sql("TRUNCATE TABLE " + table).update();
        }
        jdbcClient.sql("SET FOREIGN_KEY_CHECKS = 1").update();
        // Released rather than deleted: ShedLock remembers which lock rows it has made and only updates them after that,
        // so a deleted row reads as a lock someone else holds and the job is skipped
        jdbcClient.sql("UPDATE shedlock SET lock_until = UTC_TIMESTAMP(3)").update();
        // Back to the video kinds of the migration, which a test may have changed
        jdbcClient.sql("DELETE FROM video_kind").update();
        jdbcClient.sql("""
                INSERT INTO video_kind (uuid, name_sv, name_en, aliases, position, created_by, created_at)
                VALUES ('00000000-0000-7000-8000-00000000b001', 'Föreställning', 'Show', 'originalföreställning\nnyuppsättning', 1, 'system', NOW(6)),
                       ('00000000-0000-7000-8000-00000000b006', 'Buskföreställning', 'Busk show', 'busk', 2, 'system', NOW(6)),
                       ('00000000-0000-7000-8000-00000000b002', 'Nummer', 'Number', '', 3, 'system', NOW(6)),
                       ('00000000-0000-7000-8000-00000000b003', 'Trailer', 'Trailer', '', 4, 'system', NOW(6)),
                       ('00000000-0000-7000-8000-00000000b004', 'Bakom kulisserna', 'Behind the scenes', 'rephelg', 5, 'system', NOW(6)),
                       ('00000000-0000-7000-8000-00000000b005', 'Övrigt', 'Other', '', 6, 'system', NOW(6))""").update();
        // Back to the defaults, which an admin test may have changed
        jdbcClient.sql("DELETE FROM settings").update();
        storage.wipe();
        cacheManager.getCacheNames().forEach(name -> Objects.requireNonNull(cacheManager.getCache(name)).clear());
        spexipediaUp();
        activeIn();
        spexifyUp();
    }

    protected HttpGraphQlTester graphQl(final @Nullable String user) {
        return graphQlWithToken(user == null ? null : token(user));
    }

    protected HttpGraphQlTester graphQlWithToken(final @Nullable String token) {
        return HttpGraphQlTester.create(WebTestClient.bindToServer()
                .baseUrl("http://localhost:%d/api/graphql".formatted(localPort))
                .responseTimeout(Duration.ofSeconds(60))
                .defaultHeaders(headers -> {
                    if (token != null) {
                        headers.set(HttpHeaders.AUTHORIZATION, token);
                    }
                    headers.set(HttpHeaders.ACCEPT_LANGUAGE, "en");
                })
                .build());
    }

    protected RestClient http() {
        return RestClient.builder().baseUrl("http://localhost:" + localPort).build();
    }

    /**
     * An H.264/AAC video of a test pattern and a tone, generated by ffmpeg, small enough to process in seconds.
     */
    protected Path video(final Path folder, final int seconds) throws IOException {
        final Path file = folder.resolve("cleopatra-" + seconds + ".mp4");

        ffmpeg.ffmpeg(List.of("-f", "lavfi", "-i", "testsrc=size=320x240:rate=25:duration=" + seconds,
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=" + seconds,
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest", file.toString()));
        return file;
    }


    /**
     * A video of spex {@value #SPEX_ID}, uploaded with tus and processed by the worker, and published when asked.
     */
    protected String readyVideo(final Path folder, final boolean publish) throws IOException, InterruptedException {
        final String videoId = graphQl(EDITOR)
                .document("mutation { videoCreate(input: {spexIds: [\"00000000-0000-7000-8000-000000000001\"]}) { id status } }")
                .execute()
                .path("videoCreate.status").entity(String.class).isEqualTo("UPLOADING")
                .path("videoCreate.id").entity(String.class).get();

        graphQl(EDITOR)
                .document("mutation($id: ID!, $upload: String!) { videoSetFile(id: $id, uploadId: $upload) { status } }")
                .variables(Map.of("id", videoId, "upload", upload(EDITOR, video(folder, 10))))
                .execute()
                .path("videoSetFile.status").entity(String.class).isEqualTo("PROCESSING");

        final Instant deadline = Instant.now().plus(Duration.ofMinutes(3));
        String status = "PROCESSING";

        while ("PROCESSING".equals(status) && Instant.now().isBefore(deadline)) {
            Thread.sleep(1_000);
            status = graphQl(EDITOR)
                    .document("query($id: ID!) { video(id: $id) { status } }")
                    .variable("id", videoId)
                    .execute()
                    .path("video.status").entity(String.class).get();
        }
        assertThat(status).as("status after processing").isEqualTo("READY");
        if (publish) {
            graphQl(EDITOR)
                    .document("mutation($id: ID!) { videoPublish(id: $id, published: true) { published } }")
                    .variable("id", videoId)
                    .execute()
                    .path("videoPublish.published").entity(Boolean.class).isEqualTo(true);
        }
        return videoId;
    }

    /**
     * Uploads a file with tus, in one chunk, as the given user, and returns the upload's id.
     */
    protected String upload(final String user, final Path file) throws IOException {
        final byte[] content = Files.readAllBytes(file);
        final String name = java.util.Base64.getEncoder().encodeToString(file.getFileName().toString().getBytes(StandardCharsets.UTF_8));
        final String location = Objects.requireNonNull(http().post()
                .uri("/api/uploads")
                .header(HttpHeaders.AUTHORIZATION, token(user))
                .header("Tus-Resumable", "1.0.0")
                .header("Upload-Length", String.valueOf(content.length))
                .header("Upload-Metadata", "filename " + name)
                .retrieve()
                .toBodilessEntity()
                .getHeaders()
                .getLocation()).toString();

        http().patch()
                .uri(location)
                .header(HttpHeaders.AUTHORIZATION, token(user))
                .header("Tus-Resumable", "1.0.0")
                .header("Upload-Offset", "0")
                .contentType(MediaType.parseMediaType("application/offset+octet-stream"))
                .body(content)
                .retrieve()
                .toBodilessEntity();
        return location.substring(location.lastIndexOf('/') + 1);
    }
}
