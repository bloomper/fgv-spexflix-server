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

import nu.fgv.spexflix.server.processing.MediaStorage;
import nu.fgv.spexflix.server.spex.SpexService;
import nu.fgv.spexflix.server.util.AbstractApiTest;
import nu.fgv.spexflix.server.util.error.ResourceNotFoundException;
import nu.fgv.spexflix.server.video.VideoDtos.VideoDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.restdocs.payload.ResponseFieldsSnippet;
import org.springframework.restdocs.request.PathParametersSnippet;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static nu.fgv.spexflix.server.util.TestUuids.uuid;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.restdocs.headers.HeaderDocumentation.headerWithName;
import static org.springframework.restdocs.headers.HeaderDocumentation.responseHeaders;
import static org.springframework.restdocs.mockmvc.MockMvcRestDocumentation.document;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.get;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.multipart;
import static org.springframework.restdocs.operation.preprocess.Preprocessors.preprocessResponse;
import static org.springframework.restdocs.operation.preprocess.Preprocessors.prettyPrint;
import static org.springframework.restdocs.payload.PayloadDocumentation.fieldWithPath;
import static org.springframework.restdocs.payload.PayloadDocumentation.relaxedResponseFields;
import static org.springframework.restdocs.request.RequestDocumentation.parameterWithName;
import static org.springframework.restdocs.request.RequestDocumentation.partWithName;
import static org.springframework.restdocs.request.RequestDocumentation.pathParameters;
import static org.springframework.restdocs.request.RequestDocumentation.requestParts;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Documents the poster and subtitle endpoints. Video is served by the media server, not here.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@WebMvcTest(MediaController.class)
class MediaHttpApiTest extends AbstractApiTest {

    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F'};
    private static final byte[] GIF = {'G', 'I', 'F', '8', '9', 'a', 1, 0, 1, 0, 0, 0, 0};

    private final PathParametersSnippet videoId = pathParameters(parameterWithName("id").description("The id of the video"));
    private final ResponseFieldsSnippet videoFields = relaxedResponseFields(
            fieldWithPath("id").description("The id of the video"),
            fieldWithPath("title").description("The title of the video"),
            fieldWithPath("subtitles").description("The video's subtitles, by language")
    );

    @MockitoBean
    private VideoService videoService;

    @MockitoBean
    private MediaStorage storage;

    @MockitoBean
    private SpexService spexService;

    @TempDir
    private Path folder;

    private Video video;

    private static VideoDto videoDto() {
        return new VideoDto(uuid(1), "Cleopatra", 2024, new VideoKindService.VideoKindDto(uuid(101), "Föreställning", "Show", java.util.List.of(), 1), "Premiären",
                "2024-02-14", null, null, VideoStatus.READY, null, 7_200_000d, 1920, 1080, true,
                Instant.parse("2026-10-01T10:00:00Z"), null, "cleopatra.mkv", 4_000_000_000d, true, true, 600d,
                List.of(), List.of(), List.of(), Instant.parse("2026-09-30T10:00:00Z"), null, false);
    }

    @BeforeEach
    void setUpVideo() throws IOException {
        video = new Video();
        video.setId(1L);
        video.setTitle("Cleopatra");
        video.setPosterUploaded(true);
        when(storage.uploadedPoster(video)).thenReturn(Files.write(folder.resolve("poster-uploaded.jpg"), JPEG));
        when(storage.poster(video)).thenReturn(folder.resolve("poster.jpg"));
    }

    @Test
    void servesAPoster() throws Exception {
        when(videoService.visible(uuid(1))).thenReturn(video);

        mockMvc
                .perform(get("/api/videos/{id}/poster", uuid(1)).header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox"))
                .andDo(document(
                        "video-poster-get",
                        videoId,
                        secureRequestHeaders,
                        responseHeaders(
                                headerWithName(HttpHeaders.CONTENT_TYPE).description("The image's type; `image/svg+xml` for an SVG, uploaded or the spex poster as Spexipedia keeps it"),
                                headerWithName(HttpHeaders.CACHE_CONTROL).description("Private, for an hour"),
                                headerWithName("X-Content-Type-Options").description("`nosniff`: the image is never taken for anything else"),
                                headerWithName("Content-Security-Policy").description("Sandboxed, should a browser open the image as a page")
                        ),
                        security(List.of("USER"))
                ));
    }

    @Test
    void servesAnUploadedGifAsAGif() throws Exception {
        when(videoService.visible(uuid(1))).thenReturn(video);
        when(storage.uploadedPoster(video)).thenReturn(Files.write(folder.resolve("poster-uploaded.gif"), GIF));

        mockMvc
                .perform(get("/api/videos/{id}/poster", uuid(1)).header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/gif"));
    }

    @Test
    void servesAnUploadedSvgAsAnSvgThatRunsNothing() throws Exception {
        when(videoService.visible(uuid(1))).thenReturn(video);
        when(storage.uploadedPoster(video)).thenReturn(Files.writeString(folder.resolve("poster-uploaded.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 2 3\"><rect width=\"2\" height=\"3\"/></svg>"));

        mockMvc
                .perform(get("/api/videos/{id}/poster", uuid(1)).header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/svg+xml"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox"));
    }

    @Test
    void uploadsAnSvgPosterAsItIs() throws Exception {
        final byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 2 3\"><rect width=\"2\" height=\"3\"/></svg>"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);

        when(videoService.posterUpload(eq(uuid(1)), eq(svg), eq("svg"))).thenReturn(videoDto());

        mockMvc
                .perform(multipart("/api/videos/{id}/poster", uuid(1))
                        .file(new MockMultipartFile("file", "poster.svg", "image/svg+xml", svg))
                        .header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isOk());
    }

    @Test
    void uploadsAGifPoster() throws Exception {
        when(videoService.posterUpload(eq(uuid(1)), any(), eq("gif"))).thenReturn(videoDto());

        mockMvc
                .perform(multipart("/api/videos/{id}/poster", uuid(1))
                        .file(new MockMultipartFile("file", "poster.gif", "image/gif", GIF))
                        .header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isOk());
    }

    @Test
    void storesATiffPosterAsAPng() throws Exception {
        final java.io.ByteArrayOutputStream tiff = new java.io.ByteArrayOutputStream();

        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(3, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "tiff", tiff);
        when(videoService.posterUpload(eq(uuid(1)), any(), eq("png"))).thenReturn(videoDto());

        mockMvc
                .perform(multipart("/api/videos/{id}/poster", uuid(1))
                        .file(new MockMultipartFile("file", "poster.tiff", "image/tiff", tiff.toByteArray()))
                        .header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isOk());
    }

    @Test
    void refusesAnSvgPosterWithAScript() throws Exception {
        mockMvc
                .perform(multipart("/api/videos/{id}/poster", uuid(1))
                        .file(new MockMultipartFile("file", "poster.svg", "image/svg+xml",
                                "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verify(videoService, org.mockito.Mockito.never()).posterUpload(any(), any(), any());
    }

    @Test
    void uploadsAPoster() throws Exception {
        when(videoService.posterUpload(eq(uuid(1)), any(), eq("jpg"))).thenReturn(videoDto());

        mockMvc
                .perform(multipart("/api/videos/{id}/poster", uuid(1))
                        .file(new MockMultipartFile("file", "poster.jpg", "image/jpeg", JPEG))
                        .header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isOk())
                .andDo(document(
                        "video-poster-post",
                        preprocessResponse(prettyPrint()),
                        videoId,
                        requestParts(partWithName("file").description("A JPEG, PNG, WebP, GIF, TIFF, HEIC/HEIF or SVG image of at most 10 MB; TIFF is stored as PNG, HEIC/HEIF as JPEG and SVG kept as a vector")),
                        secureRequestHeaders,
                        videoFields,
                        security(List.of("USER", "EDITOR"))
                ));
    }

    @Test
    void uploadsASubtitle() throws Exception {
        when(videoService.subtitleSet(eq(uuid(1)), eq("sv"), eq("Svenska"), any())).thenReturn(videoDto());

        mockMvc
                .perform(multipart("/api/videos/{id}/subtitles", uuid(1))
                        .file(new MockMultipartFile("file", "cleopatra.srt", "application/x-subrip",
                                "1\n00:00:01,000 --> 00:00:04,500\nOuvertyr\n".getBytes(StandardCharsets.UTF_8)))
                        .param("language", "sv")
                        .param("label", "Svenska")
                        .header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isOk())
                .andDo(document(
                        "video-subtitle-post",
                        preprocessResponse(prettyPrint()),
                        videoId,
                        requestParts(partWithName("file").description("WebVTT, or SubRip, which is converted to WebVTT; at most 2 MB")),
                        secureRequestHeaders,
                        videoFields,
                        security(List.of("USER", "EDITOR"))
                ));
    }

    @Test
    void aVideoTheCallerMayNotSeeIsNotFound() throws Exception {
        when(videoService.visible(uuid(2))).thenThrow(new ResourceNotFoundException(Video.class, uuid(2)));

        mockMvc
                .perform(get("/api/videos/{id}/poster", uuid(2)).header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andDo(document(
                        "error",
                        preprocessResponse(prettyPrint()),
                        errorResponseFields
                ));
    }

    @Test
    void withoutAnUploadedPosterTheFrameOrTheSpexPosterIsShown() throws Exception {
        video.setPosterUploaded(false);
        when(videoService.visible(uuid(1))).thenReturn(video);
        when(storage.poster(video)).thenReturn(Files.write(folder.resolve("frame.jpg"), JPEG));
        mockMvc.perform(get("/api/videos/{id}/poster", uuid(1))).andExpect(status().isOk());

        when(storage.poster(video)).thenReturn(folder.resolve("missing.jpg"));
        final SpexRef spex = new SpexRef();

        spex.setId(uuid(7));
        video.getSpex().add(spex);
        when(spexService.poster(uuid(7))).thenReturn(java.util.Optional.of(new nu.fgv.spexflix.server.spex.SpexipediaClient.Poster(JPEG, "image/jpeg")));
        mockMvc.perform(get("/api/videos/{id}/poster", uuid(1))).andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox"));

        // An SVG spex poster is answered as it is, sandboxed like an uploaded one
        when(spexService.poster(uuid(7))).thenReturn(java.util.Optional.of(new nu.fgv.spexflix.server.spex.SpexipediaClient.Poster(
                "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(java.nio.charset.StandardCharsets.UTF_8), "image/svg+xml")));
        mockMvc.perform(get("/api/videos/{id}/poster", uuid(1))).andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/svg+xml"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox"));

        when(spexService.poster(uuid(7))).thenReturn(java.util.Optional.empty());
        mockMvc.perform(get("/api/videos/{id}/poster", uuid(1))).andExpect(status().isNotFound());

        video.getSpex().clear();
        mockMvc.perform(get("/api/videos/{id}/poster", uuid(1))).andExpect(status().isNotFound());
    }

    @Test
    void anythingButAnImageOrSubtitlesIsRefused() throws Exception {
        mockMvc.perform(multipart("/api/videos/{id}/poster", uuid(1)).file(new MockMultipartFile("file", "p.jpg", "image/jpeg", "<svg/>".getBytes())))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart("/api/videos/{id}/subtitles", uuid(1)).file(new MockMultipartFile("file", "s.srt", "text/plain", "bara text".getBytes()))
                        .param("language", "sv").param("label", "Svenska"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart("/api/videos/{id}/subtitles", uuid(1)).file(new MockMultipartFile("file", "s.srt", "text/plain", new byte[0]))
                        .param("language", "sv").param("label", "Svenska"))
                .andExpect(status().isBadRequest());
    }
}
