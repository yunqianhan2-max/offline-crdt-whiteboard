FROM gradle:9.5.0-jdk21@sha256:41cd88d5934d5880ea7e3ebd53d711155e7e1c989390f0f9fa3dfd7d6b742a28 AS build
USER root
WORKDIR /build
COPY settings.gradle build.gradle gradle.properties ./
COPY android-app/build.gradle android-app/build.gradle
COPY crdt-core/ crdt-core/
COPY sync-server/ sync-server/
RUN gradle --no-daemon --configure-on-demand :sync-server:bootJar

FROM eclipse-temurin:21-jre-jammy@sha256:a8bff88f760e87e0c8844f8461f807c203fd5e8f78c951c843024647e965eaf5
WORKDIR /opt/whiteboard
COPY --from=build /build/sync-server/build/libs/sync-server-*.jar server.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/whiteboard/server.jar"]
