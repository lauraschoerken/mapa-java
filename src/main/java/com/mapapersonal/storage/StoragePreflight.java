package com.mapapersonal.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.PropertyResolver;
import java.nio.file.*;

/**
 * Production storage check that runs before the database is opened. When {@code storage.require-marker=true}, the app
 * refuses to start unless the operator-provisioned marker exists in the data directory, so a missing or wrong mount
 * cannot silently produce an empty H2 database on the system disk. The app never creates the marker.
 */
public class StoragePreflight implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {
    public static final String MARKER = ".entre-sitios-storage";
    private static final Logger log = LoggerFactory.getLogger(StoragePreflight.class);

    public record Settings(boolean requireMarker, Path dataDirectory, String databaseUrl, Path mediaDirectory, boolean allowNewDatabase) {
        public static Settings from(PropertyResolver env) {
            return new Settings(
                env.getProperty("storage.require-marker", Boolean.class, false),
                Path.of(env.getProperty("storage.data-directory", "./data")).toAbsolutePath().normalize(),
                env.getProperty("spring.datasource.url", ""),
                Path.of(env.getProperty("media.directory", "./data/media")).toAbsolutePath().normalize(),
                env.getProperty("storage.allow-new-database", Boolean.class, false));
        }
    }

    @Override public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        try { check(Settings.from(event.getEnvironment())); }
        catch (IllegalStateException error) { log.error("Storage check failed: {}", error.getMessage()); throw error; }
    }

    /** Returns the H2 database file when it can be derived from the URL, or null for other databases. */
    public static Path databaseFile(String url) {
        if (url == null || !url.startsWith("jdbc:h2:file:")) return null;
        String path = url.substring("jdbc:h2:file:".length());
        int options = path.indexOf(';');
        if (options >= 0) path = path.substring(0, options);
        return Path.of(path + ".mv.db").toAbsolutePath().normalize();
    }

    public static void check(Settings settings) {
        if (!settings.requireMarker()) return;
        Path data = settings.dataDirectory();
        if (!Files.isDirectory(data)) throw new IllegalStateException("DATA_DIR " + data + " no existe. Revisa el montaje del disco; no se creará una base nueva");
        if (!Files.isRegularFile(data.resolve(MARKER), LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("Falta la marca " + MARKER + " en " + data + ". El administrador debe crearla en el disco esperado");
        Path database = databaseFile(settings.databaseUrl());
        if (database == null || !database.startsWith(data))
            throw new IllegalStateException("DATABASE_URL debe ser un fichero H2 dentro de DATA_DIR");
        Path media = settings.mediaDirectory();
        if (!media.startsWith(data)) {
            if (!Files.isDirectory(media)) throw new IllegalStateException("MEDIA_DIR " + media + " no existe. Revisa el montaje del disco de adjuntos");
            if (!Files.isRegularFile(media.resolve(MARKER), LinkOption.NOFOLLOW_LINKS))
                throw new IllegalStateException("Falta la marca " + MARKER + " en MEDIA_DIR " + media);
            if (!Files.isWritable(media)) throw new IllegalStateException("MEDIA_DIR no admite escritura para el proceso (UID/GID 10001)");
        }
        if (!Files.isWritable(data)) throw new IllegalStateException("DATA_DIR no admite escritura para el proceso (UID/GID 10001)");
        boolean exists = Files.isRegularFile(database);
        if (exists && settings.allowNewDatabase())
            throw new IllegalStateException("ALLOW_NEW_DATABASE=true solo sirve para el primer arranque de una instalación nueva. Quita la variable");
        if (!exists && !settings.allowNewDatabase())
            throw new IllegalStateException("No se encuentra " + database.getFileName() + " en DATA_DIR. Para una instalación nueva arranca una vez con ALLOW_NEW_DATABASE=true");
        if (exists && !Files.isDirectory(settings.mediaDirectory()))
            throw new IllegalStateException("Falta el directorio de adjuntos MEDIA_DIR junto a la base migrada");
        if (!exists) log.warn("Creating a new database because ALLOW_NEW_DATABASE=true; remove the variable after this first start");
    }
}
