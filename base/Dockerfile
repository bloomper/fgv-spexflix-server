# syntax=docker.io/docker/dockerfile:1

# Base image for Jib (see build.gradle), which can't add operating system packages itself:
# ffprobe and ffmpeg probe and transcode uploaded films to HLS; the fonts are for the sample films' burnt-in titles;
# libheif's heif-convert turns HEIC/HEIF posters into JPEG, which every browser shows (SVG posters are kept as they are,
# so librsvg's rsvg-convert, which ImageConversion can call, is not needed).
# CI publishes it as bloomper/fgv-spexflix-server-base:25 before each image build, so ffmpeg gets security updates.
FROM eclipse-temurin:25-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg fonts-dejavu-core fontconfig \
        libheif-examples libheif-plugin-libde265 \
    && rm -rf /var/lib/apt/lists/*
