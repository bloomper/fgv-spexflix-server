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

import nu.fgv.spexflix.server.util.error.BadRequestException;
import nu.fgv.spexflix.server.util.image.ImageConversionTest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MediaControllerTest {

    @Test
    void convertsSubRipToWebVtt() {
        assertThat(MediaController.toWebVtt("1\r\n00:00:01,000 --> 00:00:04,500\r\nHej\r\n"))
                .isEqualTo("WEBVTT\n\n1\n00:00:01.000 --> 00:00:04.500\nHej\n");
        assertThat(MediaController.toWebVtt("﻿WEBVTT\n\n00:01.000 --> 00:02.000\nHej")).startsWith("WEBVTT");
        assertThatThrownBy(() -> MediaController.toWebVtt("just text")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void readsTheImageTypeFromTheContent() {
        assertThat(MediaController.imageType(new byte[]{(byte) 0xFF, (byte) 0xD8, 0, 0})).hasToString("image/jpeg");
        assertThat(MediaController.imageType(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0, 0, 0, 0, 0})).hasToString("image/png");
        assertThat(MediaController.imageType("RIFF0000WEBPVP8 ".getBytes())).hasToString("image/webp");
        assertThat(MediaController.imageType("GIF89a\u0001\u0000\u0001\u0000".getBytes())).hasToString("image/gif");
        assertThat(MediaController.imageType("GIF87a\u0001\u0000\u0001\u0000".getBytes())).hasToString("image/gif");
        assertThat(MediaController.imageExtension("GIF89a\u0001\u0000\u0001\u0000".getBytes())).isEqualTo("gif");
        assertThat(MediaController.imageType("GIF88a\u0001\u0000\u0001\u0000".getBytes())).isNull();
        assertThat(MediaController.imageType("<svg>".getBytes())).isNull();
        assertThat(MediaController.imageType(new byte[0])).isNull();
        assertThat(MediaController.imageType("RIFF0000WAVEfmt ".getBytes())).isNull();
    }

    @Test
    void keepsWebVttAndConvertsSubRipWithWindowsLineEnds() {
        assertThat(MediaController.toWebVtt("WEBVTT\n\n00:01.000 --> 00:02.000\nHej")).isEqualTo("WEBVTT\n\n00:01.000 --> 00:02.000\nHej");
        assertThat(MediaController.toWebVtt("\uFEFF1\r\n00:00:01,000 --> 00:00:02,000\r\nHej")).startsWith("WEBVTT\n\n1\n00:00:01.000");
    }

    @Test
    void aPosterOfAWebFormatIsKeptAsItIs() {
        final byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0};

        assertThat(MediaController.posterImage(jpeg).content()).isEqualTo(jpeg);
        assertThat(MediaController.posterImage(jpeg).extension()).isEqualTo("jpg");
    }

    @Test
    void aTiffPosterBecomesAPngAndAHeicOneAJpeg() throws IOException {
        assertThat(MediaController.posterImage(ImageConversionTest.tiff(3, 2)).extension()).isEqualTo("png");
        assertThat(MediaController.posterImage(ImageConversionTest.tiff(3, 2)).content()).startsWith(0x89, 'P', 'N', 'G');

        Assumptions.assumeTrue(ImageConversionTest.installed("heif-convert"), "heif-convert is not installed");
        assertThat(MediaController.posterImage(ImageConversionTest.heic()).extension()).isEqualTo("jpg");
        assertThat(MediaController.posterImage(ImageConversionTest.heic()).content()).startsWith(0xFF, 0xD8, 0xFF);
    }

    @Test
    void anSvgPosterIsKeptAsAVector() {
        final byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 2 3\"><rect width=\"2\" height=\"3\"/></svg>"
                .getBytes(StandardCharsets.UTF_8);
        final MediaController.PosterImage poster = MediaController.posterImage(svg);

        assertThat(poster.extension()).isEqualTo("svg");
        assertThat(poster.content()).isEqualTo(svg);
    }

    @Test
    void anSvgPosterABrowserCannotDrawIsInvalid() {
        for (final String svg : new String[]{"<svg/>", "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect", "<svg xmlns=\"urn:other\"/>"}) {
            assertThatThrownBy(() -> MediaController.posterImage(svg.getBytes(StandardCharsets.UTF_8)))
                    .as(svg)
                    .isInstanceOf(BadRequestException.class).hasFieldOrPropertyWithValue("detailMessageCode", "error.poster.invalid");
        }
    }

    @Test
    void anSvgPosterWithAScriptOrAnExternalReferenceIsRefused() {
        assertThatThrownBy(() -> MediaController.posterImage("<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>"
                .getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BadRequestException.class).hasFieldOrPropertyWithValue("detailMessageCode", "error.poster.svg");
        assertThatThrownBy(() -> MediaController.posterImage("<svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"https://example.com/a.png\"/></svg>"
                .getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BadRequestException.class).hasFieldOrPropertyWithValue("detailMessageCode", "error.poster.svg");
    }

    @Test
    void anythingElseIsNotAPoster() {
        assertThatThrownBy(() -> MediaController.posterImage("<html></html>".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BadRequestException.class).hasFieldOrPropertyWithValue("detailMessageCode", "error.poster.invalid");
    }
}
