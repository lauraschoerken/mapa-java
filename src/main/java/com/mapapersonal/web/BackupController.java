package com.mapapersonal.web;

import com.mapapersonal.config.ActiveSessions;
import com.mapapersonal.service.impl.BackupService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/backup")
public class BackupController {
    private final BackupService backups;
    private final ActiveSessions sessions;
    public BackupController(BackupService backups, ActiveSessions sessions) { this.backups = backups; this.sessions = sessions; }
    @GetMapping public BackupService.Snapshot export() { return backups.export(); }
    @PostMapping("/preview") public BackupService.Preview preview(@RequestBody BackupService.Snapshot input) { return backups.preview(input); }
    @PostMapping("/restore") public BackupService.Preview restore(@RequestBody BackupService.Restore input) {
        var result = backups.restore(input); sessions.invalidateAll(); return result;
    }
}
