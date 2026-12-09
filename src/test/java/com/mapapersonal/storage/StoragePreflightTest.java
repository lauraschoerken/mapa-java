package com.mapapersonal.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;

class StoragePreflightTest {
    @TempDir Path root;

    StoragePreflight.Settings settings(Path data, String databaseUrl, Path media, boolean allowNew) {
        return new StoragePreflight.Settings(true, data, databaseUrl, media, allowNew);
    }
    String url(Path data) { return "jdbc:h2:file:" + data.resolve("mapa") + ";DB_CLOSE_ON_EXIT=FALSE"; }

    @Test void disabledInDevelopmentAndTests() {
        assertThatCode(() -> StoragePreflight.check(new StoragePreflight.Settings(false, root.resolve("missing"), "jdbc:h2:mem:x", root, false)))
            .doesNotThrowAnyException();
    }

    @Test void missingMountOrOperatorMarkerStopsStartupWithoutCreatingAnything() throws Exception {
        Path absent = root.resolve("not-mounted");
        assertThatThrownBy(() -> StoragePreflight.check(settings(absent, url(absent), absent.resolve("media"), false)))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("DATA_DIR");
        assertThat(absent).doesNotExist();
        Path empty = Files.createDirectories(root.resolve("empty"));
        assertThatThrownBy(() -> StoragePreflight.check(settings(empty, url(empty), empty.resolve("media"), true)))
            .hasMessageContaining(StoragePreflight.MARKER);
        try (var listing = Files.list(empty)) { assertThat(listing.count()).isZero(); }
    }

    @Test void migratedInstallRequiresTheDatabaseAndMediaInsideTheMarkedDirectory() throws Exception {
        Path data = Files.createDirectories(root.resolve("data"));
        Files.writeString(data.resolve(StoragePreflight.MARKER), "");
        assertThatThrownBy(() -> StoragePreflight.check(settings(data, url(data), data.resolve("media"), false)))
            .hasMessageContaining("ALLOW_NEW_DATABASE=true");
        Files.writeString(data.resolve("mapa.mv.db"), "synthetic");
        assertThatThrownBy(() -> StoragePreflight.check(settings(data, url(data), data.resolve("media"), false)))
            .hasMessageContaining("MEDIA_DIR");
        Files.createDirectories(data.resolve("media"));
        assertThatCode(() -> StoragePreflight.check(settings(data, url(data), data.resolve("media"), false))).doesNotThrowAnyException();
        assertThatThrownBy(() -> StoragePreflight.check(settings(data, url(data), data.resolve("media"), true)))
            .hasMessageContaining("Quita la variable");
        assertThatThrownBy(() -> StoragePreflight.check(settings(data, url(root.resolve("elsewhere")), data.resolve("media"), false)))
            .hasMessageContaining("DATABASE_URL");
        assertThatThrownBy(() -> StoragePreflight.check(settings(data, "jdbc:h2:mem:x", data.resolve("media"), false)))
            .hasMessageContaining("DATABASE_URL");
        assertThatThrownBy(() -> StoragePreflight.check(settings(data, url(data), root.resolve("other-disk"), false)))
            .hasMessageContaining("MEDIA_DIR");
    }

    @Test void newInstallIsAnExplicitOneTimeOptIn() throws Exception {
        Path data = Files.createDirectories(root.resolve("fresh"));
        Files.writeString(data.resolve(StoragePreflight.MARKER), "");
        assertThatCode(() -> StoragePreflight.check(settings(data, url(data), data.resolve("media"), true))).doesNotThrowAnyException();
    }
}
