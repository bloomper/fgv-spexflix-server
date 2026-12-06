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
import nu.fgv.spexflix.server.util.error.BadRequestException;
import nu.fgv.spexflix.server.util.image.ImageConversion;
import nu.fgv.spexflix.server.util.image.SafeSvg;
import nu.fgv.spexflix.server.video.VideoDtos.VideoDto;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Posters and uploads of posters and subtitles, which GraphQL does not suit. Video itself is served by the media
 * server from signed addresses, never by Java. A thin adapter: {@link VideoService} decides access.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@RestController
public class MediaController {

    /**
     * For images, which editors upload: rendered as nothing else, and sandboxed should a browser open one as a page; an
     * SVG keeps its inline styles but runs no script and loads nothing.
     */
    static final String IMAGE_CONTENT_SECURITY_POLICY = SafeSvg.CONTENT_SECURITY_POLICY;
    private static final long MAX_IMAGE = 10L * 1024 * 1024;
    private static final MediaType SVG = MediaType.parseMediaType(SafeSvg.MEDIA_TYPE);
    private static final long MAX_SUBTITLE = 2L * 1024 * 1024;
    private static final Pattern SRT_TIME = Pattern.compile("(\\d{2}:\\d{2}:\\d{2}),(\\d{3})");

    private final VideoService videoService;
    private final MediaStorage storage;
    private final SpexService spexService;

    public MediaController(final VideoService videoService, final MediaStorage storage, final SpexService spexService) {
        this.videoService = videoService;
        this.storage = storage;
        this.spexService = spexService;
    }

    static String toWebVtt(final String text) {
        final String content = text.startsWith("﻿") ? text.substring(1) : text;

        if (content.startsWith("WEBVTT")) {
            return content;
        }
        if (!SRT_TIME.matcher(content).find()) {
            throw new BadRequestException("error.subtitle.invalid");
        }
        return "WEBVTT\n\n" + SRT_TIME.matcher(content.replace("\r\n", "\n")).replaceAll("$1.$2");
    }

    /**
     * The first bytes of a file, enough to tell what image it is, without reading all of it.
     */
    private static byte[] head(final Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return in.readNBytes(16);
        }
    }

    /**
     * The type of a JPEG, PNG, WebP or GIF image, by its first bytes, or null for anything else.
     */
    static @Nullable MediaType imageType(final byte[] content) {
        final @Nullable String extension = imageExtension(content);

        return extension == null ? null : switch (extension) {
            case "png" -> MediaType.IMAGE_PNG;
            case "webp" -> MediaType.parseMediaType("image/webp");
            case "gif" -> MediaType.IMAGE_GIF;
            default -> MediaType.IMAGE_JPEG;
        };
    }

    /**
     * The extension of a JPEG, PNG, WebP or GIF image, by its first bytes, or null for anything else.
     */
    static @Nullable String imageExtension(final byte[] content) {
        if (content.length > 3 && (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8) {
            return "jpg";
        }
        if (content.length > 8 && (content[0] & 0xFF) == 0x89 && content[1] == 'P' && content[2] == 'N' && content[3] == 'G') {
            return "png";
        }
        if (content.length > 12 && content[0] == 'R' && content[8] == 'W' && content[9] == 'E' && content[10] == 'B' && content[11] == 'P') {
            return "webp";
        }
        if (content.length > 6 && content[0] == 'G' && content[1] == 'I' && content[2] == 'F' && content[3] == '8'
                && (content[4] == '7' || content[4] == '9') && content[5] == 'a') {
            return "gif";
        }
        return null;
    }

    /**
     * A poster as it is stored: JPEG, PNG, WebP, GIF and SVG as they are; TIFF as PNG and HEIC/HEIF as JPEG, which
     * browsers and Spexipedia's pages cannot show. An SVG with script or references outside it is refused
     * ({@link SafeSvg}), and one a browser cannot draw is invalid; one that passes is kept as a vector. A Chromecast never gets the uploaded poster (it shows the
     * frame beside the playlist), so no raster copy is needed.
     */
    static PosterImage posterImage(final byte[] content) {
        final @Nullable String extension = imageExtension(content);

        if (extension != null) {
            return new PosterImage(content, extension);
        }
        try {
            if (ImageConversion.isTiff(content)) {
                return new PosterImage(ImageConversion.tiffToPng(content), "png");
            }
            if (ImageConversion.isHeif(content)) {
                return new PosterImage(ImageConversion.heifToJpeg(content), "jpg");
            }
            if (SafeSvg.isSvg(content)) {
                if (!SafeSvg.isSafe(content)) {
                    throw new BadRequestException("error.poster.svg");
                }
                if (!SafeSvg.isDrawable(content)) {
                    throw new BadRequestException("error.poster.invalid");
                }
                return new PosterImage(content, "svg");
            }
        } catch (final IOException _) {
            throw new BadRequestException("error.poster.invalid");
        }
        throw new BadRequestException("error.poster.invalid");
    }

    /**
     * An image to store as the poster, with the extension of its type.
     */
    record PosterImage(byte[] content, String extension) {
    }

    /**
     * The uploaded poster, else the frame taken in processing, else the spex poster (its SVG when it is one, else its
     * JPEG; {@link SpexService#poster}), else 404. An SVG is sandboxed whichever it is.
     */
    @GetMapping("/api/videos/{id}/poster")
    public ResponseEntity<?> poster(@PathVariable final UUID id) throws IOException {
        final Video video = videoService.visible(id);
        final Path uploaded = storage.uploadedPoster(video);
        final Path frame = storage.poster(video);
        final Path file = video.isPosterUploaded() && Files.isRegularFile(uploaded) ? uploaded : Files.isRegularFile(frame) ? frame : null;

        if (file != null) {
            return ResponseEntity.ok()
                    .contentType(file.getFileName().toString().endsWith(".svg") ? SVG
                            : Objects.requireNonNullElse(imageType(head(file)), MediaType.IMAGE_JPEG))
                    .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePrivate())
                    // Uploaded by an editor: never sniffed as anything but an image, nor run as a page
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Security-Policy", IMAGE_CONTENT_SECURITY_POLICY)
                    .body(new FileSystemResource(file));
        }
        if (video.mainSpex() != null) {
            return spexService.poster(video.mainSpex().getId())
                    .<ResponseEntity<?>>map(poster -> ResponseEntity.ok()
                            .contentType(MediaType.parseMediaType(poster.contentType()))
                            .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePrivate())
                            .header("X-Content-Type-Options", "nosniff")
                            .header("Content-Security-Policy", IMAGE_CONTENT_SECURITY_POLICY)
                            .body(poster.content()))
                    .orElseGet(() -> ResponseEntity.notFound().build());
        }
        return ResponseEntity.notFound().build();
    }

    @PostMapping("/api/videos/{id}/poster")
    public VideoDto uploadPoster(@PathVariable final UUID id, @RequestParam("file") final MultipartFile file) throws IOException {
        if (file.isEmpty() || file.getSize() > MAX_IMAGE) {
            throw new BadRequestException("error.poster.invalid");
        }

        final PosterImage poster = posterImage(file.getBytes());

        return videoService.posterUpload(id, poster.content(), poster.extension());
    }

    /**
     * A subtitle file in WebVTT, or SubRip, which is converted to WebVTT.
     */
    @PostMapping("/api/videos/{id}/subtitles")
    public VideoDto uploadSubtitle(@PathVariable final UUID id, @RequestParam("file") final MultipartFile file,
                                   @RequestParam("language") final String language,
                                   @RequestParam("label") final String label) throws IOException {
        if (file.isEmpty() || file.getSize() > MAX_SUBTITLE) {
            throw new BadRequestException("error.subtitle.invalid");
        }
        return videoService.subtitleSet(id, language, label, toWebVtt(new String(file.getBytes(), StandardCharsets.UTF_8))
                .getBytes(StandardCharsets.UTF_8));
    }
}
