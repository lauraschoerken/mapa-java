package com.mapapersonal.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * Local trigger for on-demand copies. It is a Unix socket inside the container (0600, owned by the app user), reachable
 * only with {@code docker exec}; it is not an HTTP endpoint and needs no account. Commands: BACKUP and STATUS.
 */
@Component
public class BackupControlSocket implements DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(BackupControlSocket.class);
    private ServerSocketChannel server;
    private Path socket;

    public BackupControlSocket(ServerBackupService backups, ObjectMapper mapper, @Value("${backup.control-socket:}") String path) throws IOException {
        if (path.isBlank() || !backups.configured()) return;
        socket = Path.of(path).toAbsolutePath().normalize();
        Path parent = socket.getParent();
        if (Files.getFileAttributeView(parent.getRoot(), java.nio.file.attribute.PosixFileAttributeView.class) != null && !Files.exists(parent))
            Files.createDirectories(parent, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        else Files.createDirectories(parent);
        Files.deleteIfExists(socket);
        server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(socket));
        try { Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------")); } catch (UnsupportedOperationException ignored) { /* Windows development */ }
        var thread = new Thread(() -> serve(backups, mapper), "backup-control");
        thread.setDaemon(true); thread.start();
        log.info("Backup control socket ready");
    }

    private void serve(ServerBackupService backups, ObjectMapper mapper) {
        while (server.isOpen()) {
            try (var client = server.accept()) {
                var buffer = ByteBuffer.allocate(64);
                while (buffer.hasRemaining() && client.read(buffer) > 0) { if (buffer.get(buffer.position() - 1) == '\n') break; }
                String command = new String(buffer.array(), 0, buffer.position(), StandardCharsets.US_ASCII).trim();
                Object response = switch (command) {
                    case "BACKUP" -> backups.run("manual");
                    case "STATUS" -> backups.status();
                    default -> java.util.Map.of("ok", false, "message", "Comando desconocido");
                };
                client.write(ByteBuffer.wrap((mapper.writeValueAsString(response) + "\n").getBytes(StandardCharsets.UTF_8)));
            } catch (ClosedChannelException closed) { return; }
            catch (IOException | RuntimeException error) { log.warn("Backup control request failed ({})", error.getClass().getSimpleName()); }
        }
    }

    @Override public void destroy() throws IOException {
        if (server != null) { server.close(); Files.deleteIfExists(socket); }
    }

    /** Client used by {@code java -jar app.jar backup-now|backup-status}. */
    public static String send(Path socket, String command) throws IOException {
        try (var channel = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            channel.write(ByteBuffer.wrap((command + "\n").getBytes(StandardCharsets.US_ASCII)));
            var output = new java.io.ByteArrayOutputStream();
            var buffer = ByteBuffer.allocate(8192);
            while (channel.read(buffer) > 0) { output.write(buffer.array(), 0, buffer.position()); buffer.clear(); }
            return output.toString(StandardCharsets.UTF_8);
        }
    }
}
