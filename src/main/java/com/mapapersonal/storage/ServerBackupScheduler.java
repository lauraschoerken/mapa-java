package com.mapapersonal.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;
import java.time.ZoneId;

/** The only schedule for server copies. Disabled by default; when enabled, an unusable destination stops the startup. */
@Component
public class ServerBackupScheduler implements DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(ServerBackupScheduler.class);
    private ThreadPoolTaskScheduler scheduler;

    public ServerBackupScheduler(ServerBackupService backups) {
        if (!backups.scheduleEnabled()) return;
        ZoneId zone;
        try { CronExpression.parse(backups.cron()); zone = ZoneId.of(backups.zone()); }
        catch (RuntimeException error) { throw new IllegalStateException("BACKUP_CRON o BACKUP_ZONE no son válidos", error); }
        try { backups.destination(); }
        catch (ServerBackupService.BackupFailure failure) {
            throw new IllegalStateException("BACKUP_ENABLED=true pero el destino de copias no está listo: " + failure.code.message);
        }
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1); scheduler.setThreadNamePrefix("server-backup-"); scheduler.setDaemon(true);
        scheduler.initialize();
        scheduler.schedule(() -> backups.run("schedule"), new CronTrigger(backups.cron(), zone));
        log.info("Server backups scheduled with cron '{}' in zone {}", backups.cron(), zone);
    }

    @Override public void destroy() { if (scheduler != null) scheduler.shutdown(); }
}
