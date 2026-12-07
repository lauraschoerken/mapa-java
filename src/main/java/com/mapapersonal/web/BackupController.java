package com.mapapersonal.web;

import com.mapapersonal.config.ActiveSessions;
import com.mapapersonal.service.impl.BackupService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/backup")
public class BackupController {
    private final BackupService backups;
    private final ActiveSessions sessions;
    private final com.mapapersonal.service.impl.BackupArchiveService archives;
    public BackupController(BackupService backups, ActiveSessions sessions, com.mapapersonal.service.impl.BackupArchiveService archives) { this.backups = backups; this.sessions = sessions; this.archives = archives; }
    @GetMapping("/archive")
    public org.springframework.http.ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> archive() {
        var path = archives.export();
        return org.springframework.http.ResponseEntity.ok().header("Content-Disposition", "attachment; filename=\"entre-sitios-backup.zip\"")
            .header("Cache-Control", "no-store").contentType(org.springframework.http.MediaType.parseMediaType("application/zip"))
            .body(output -> { try { java.nio.file.Files.copy(path, output); } finally { archives.cleanup(path.getParent()); } });
    }
    @PostMapping(value="/archive/preview", consumes="multipart/form-data")
    public BackupService.Preview previewArchive(@RequestPart org.springframework.web.multipart.MultipartFile file) { return archives.preview(file); }
    @PostMapping(value="/archive/restore", consumes="multipart/form-data")
    public BackupService.Preview restoreArchive(@RequestPart org.springframework.web.multipart.MultipartFile file,
        @RequestParam BackupService.Mode mode, @RequestParam String confirmation) {
        var result = archives.restore(file, mode, confirmation); sessions.invalidateAll(); return result;
    }
    @GetMapping public BackupService.Snapshot export() { return backups.export(); }
    @PostMapping("/preview") public BackupService.Preview preview(@RequestBody BackupService.Snapshot input) { return backups.preview(input); }
    @PostMapping("/restore") public BackupService.Preview restore(@RequestBody BackupService.Restore input) {
        var result = backups.restore(input); sessions.invalidateAll(); return result;
    }
}
