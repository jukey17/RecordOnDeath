# Renders Flashback replays to mp4 with a real Minecraft client and without a screen, on the CPU (Mesa llvmpipe) or on a graphics card.
# Do not publish the image: it contains Minecraft and Flashback, which may not be redistributed.
# Minecraft 26.4.1 ships Linux natives for x86_64 only, so the image is linux/amd64.
FROM eclipse-temurin:25-jre@sha256:945247f9d092703e0c6be92243ef3c51640229e23ab34d353c8dcdc73e6cd4e6 AS fetch
RUN apt-get update && apt-get install -y --no-install-recommends python3 ca-certificates && rm -rf /var/lib/apt/lists/*
COPY launch.py fetch.json fabric-loader-0.20.1-26.4.1.json /opt/video/
RUN python3 -I /opt/video/launch.py fetch --cache /opt/client --os linux && chmod -R u=rwX,go=rX /opt/client

FROM gradle:9.9.4-jdk25-noble@sha256:7937eab684fdb57f8d6ab1a4cc144f649de8c3c5871dd5d81be9f03ff16e01f6 AS build
COPY --from=fetch /opt/client/mods/flashback.jar /build/flashback.jar
COPY mod/ /build/mod/
RUN cd /build/mod && FLASHBACK_JAR=/build/flashback.jar gradle --no-daemon -q build && cp build/libs/record-on-death-video-*.jar /build/record-on-death-video.jar

FROM eclipse-temurin:25-jre@sha256:945247f9d092703e0c6be92243ef3c51640229e23ab34d353c8dcdc73e6cd4e6
# Mesa provides OpenGL, in software and for graphics cards of AMD and Intel.
RUN apt-get update && apt-get install -y --no-install-recommends \
      python3 ffmpeg libgl1 libegl1 libgl1-mesa-dri \
    && rm -rf /var/lib/apt/lists/*
COPY --from=fetch /opt/client /opt/client
COPY --from=build /build/record-on-death-video.jar /opt/video/
COPY launch.py fetch.json fabric-loader-0.20.1-26.4.1.json entrypoint.sh replays.py skins.py render.py /opt/video/
RUN chmod 755 /opt/video/entrypoint.sh && useradd --uid 10790 --create-home render
USER render
# SDL draws off screen with EGL, so there is no X server. That works with a graphics card, too, which Xvfb does not.
# entrypoint.sh removes the first two for a graphics card.
ENV LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe SDL_VIDEO_DRIVER=offscreen
ENTRYPOINT ["/opt/video/entrypoint.sh"]
