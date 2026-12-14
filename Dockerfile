FROM maven:3.9.11-eclipse-temurin-17 AS build

WORKDIR /build

COPY pom.xml ./
COPY src ./src

RUN mvn -q -DskipTests package

# -------------------------------------------------------
FROM eclipse-temurin:17-jre
# -------------------------------------------------------

WORKDIR /app
COPY --from=build /build/target/contact-manager-pro.jar ./contact-manager-pro.jar

# All runtime-mutable files (contacts.db + -wal/-shm, audit.log + .1/.2/.3,
# contacts_export.csv, user-supplied import CSVs, the legacy contacts.csv
# and its .bak rename) live under /app/data. Setting WORKDIR here makes
# user.dir resolve to /app/data at runtime, so Path.of("contacts.db")
# in the source lands in this directory. The bind mount documented in
# the README (-v /host/path:/app/data) therefore covers every runtime
# file the app produces or consumes, instead of being silently inert
# with the app writing into the container's writable layer.
RUN mkdir -p /app/data
WORKDIR /app/data

# Note: container runs as root by default. See README "Docker — Security
# stance" for the rationale; this is a local dev tool, no production
# isolation requirements.

# HTTP API (--server / --hybrid modes); CLI default mode needs no port.
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/contact-manager-pro.jar"]
