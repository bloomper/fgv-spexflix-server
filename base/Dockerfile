# syntax=docker.io/docker/dockerfile:1

# Base image for Jib (see build.gradle), which can't add operating system packages itself:
# ffprobe and ffmpeg probe and transcode uploaded films to HLS; the fonts are for the sample films' burnt-in titles;
# libheif's heif-convert and librsvg's rsvg-convert turn HEIC/HEIF and SVG posters into images every browser shows.
# CI publishes it as bloomper/fgv-spexflix-server-base:25 before each image build, so ffmpeg gets security updates.
FROM eclipse-temurin:25-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg fonts-dejavu-core fontconfig \
        libheif-examples libheif-plugin-libde265 librsvg2-bin \
    && rm -rf /var/lib/apt/lists/*
