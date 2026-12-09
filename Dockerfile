FROM eclipse-temurin:22-jdk AS build

WORKDIR /app

COPY gradlew gradlew.bat settings.gradle.kts build.gradle.kts ./
COPY modules/domain/build.gradle.kts ./modules/domain/
COPY modules/repository/build.gradle.kts ./modules/repository/
COPY modules/services/build.gradle.kts ./modules/services/
COPY modules/http/build.gradle.kts ./modules/http/
COPY modules/server/build.gradle.kts ./modules/server/
COPY gradle ./gradle
COPY libs ./libs

RUN chmod +x ./gradlew

COPY modules/domain ./modules/domain
COPY modules/repository ./modules/repository
COPY modules/services ./modules/services
COPY modules/http ./modules/http
COPY modules/server ./modules/server

RUN ./gradlew :server:compileKotlin --no-daemon --console=plain --stacktrace
RUN ./gradlew :server:installDist --no-daemon --console=plain --stacktrace

FROM eclipse-temurin:22-jre

WORKDIR /app

ENV PORT=8080

COPY --from=build /app/modules/server/build/install/ShoppingCart ./

EXPOSE 8080

CMD ["./bin/ShoppingCart"]
