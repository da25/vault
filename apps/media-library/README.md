# Media Library

Independent Kotlin/Spring Boot application using Java 25, Gradle, PostgreSQL,
Flyway and generated jOOQ DAOs.

## Local development

Run commands from `apps/media-library`.

1. Start PostgreSQL with `docker compose up -d`.
2. Before the first build, apply `src/main/resources/db/migration` to this database
   using Flyway (for example, IntelliJ’s Flyway integration). jOOQ code generation
   reads the existing schema; it does not apply migrations. Subsequent application
   starts also run Flyway automatically.
3. Run `./gradlew bootRun`.
4. Open `http://127.0.0.1:8080/media` or `/actuator/health`.

The local database defaults are `127.0.0.1:64345/mydatabase`, user `myuser`,
password `secret`. These are public development defaults. `POSTGRES_PORT` changes
Compose’s published port and the local application URL. Set
`SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and
`SPRING_DATASOURCE_PASSWORD` for another database, including during code generation.
Use an explicit Spring profile other than `local` to disable local Compose startup.
Do not use development credentials for a remote database.

Generated sources and build output stay under `build/` and are not committed.
`./gradlew build` regenerates jOOQ sources and compiles the application.
