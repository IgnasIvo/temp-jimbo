# =========================
# 1) Build the Micronaut bot (Java 21)
# =========================
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src

# (optional but speeds up builds)
COPY pom.xml .
RUN mvn -q -DskipTests dependency:go-offline

COPY src ./src
RUN mvn -q -DskipTests package

# =========================
# 2) Runtime: Java 21 + Lavalink + LavaSrc + your bot (single image)
# =========================
FROM eclipse-temurin:21-jre-alpine

# Tools: supervisor (2 processes), tini (PID1), curl (download jars), ca-certificates (TLS)
RUN apk add --no-cache supervisor tini curl ca-certificates \
 && update-ca-certificates

# ---- Paths ----
RUN mkdir -p /opt/Lavalink/plugins /opt/bot

# ---- Download Lavalink (DAVE support needs 4.2.0+) ----
# Pin to a known-good version. Change 4.2.0 -> newer if you want.
RUN curl -fsSL \
  https://github.com/lavalink-devs/Lavalink/releases/download/4.2.0/Lavalink.jar \
  -o /opt/Lavalink/Lavalink.jar

# ---- Download LavaSrc plugin (SoundCloud/web sources) ----
RUN curl -fsSL \
  https://maven.lavalink.dev/releases/com/github/topi314/lavasrc/lavasrc-plugin/4.8.1/lavasrc-plugin-4.8.1.jar \
  -o /opt/Lavalink/plugins/lavasrc-plugin-4.8.1.jar

# ---- Copy Lavalink config ----
# Put this file in your repo at: docker/lavalink-application.yml
COPY docker/lavalink-application.yml /opt/Lavalink/application.yml

# ---- Copy bot fat-jar ----
# This expects your Maven build produces: target/app.jar (as in the shade config I gave earlier)
COPY --from=build /src/target/jimmy-*.jar /opt/bot/app.jar

# ---- Supervisor config ----
# Put this file in your repo at: docker/supervisord.conf
COPY docker/supervisord.conf /etc/supervisord.conf

# Lavalink port (optional to expose; useful for debugging/health)
EXPOSE 2333

# Run both processes under supervisor, with tini as PID1
ENTRYPOINT ["/sbin/tini","--"]
CMD ["/usr/bin/supervisord","-c","/etc/supervisord.conf"]