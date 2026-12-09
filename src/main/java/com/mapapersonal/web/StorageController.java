package com.mapapersonal.web;

import com.mapapersonal.storage.ServerBackupService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin-only (see SecurityConfig: /api/admin/**). Exposes effective internal paths, free space and server copy status. */
@RestController
public class StorageController {
    private final ServerBackupService backups;
    public StorageController(ServerBackupService backups) { this.backups = backups; }
    @GetMapping("/api/admin/storage")
    public ResponseEntity<ServerBackupService.Storage> storage() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(backups.storage());
    }
}
