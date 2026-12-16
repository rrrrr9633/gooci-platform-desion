package io.dsh.runtime.api.auth;

import io.dsh.runtime.control.ControlService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AssertionReplayMaintenance {
    private static final Logger LOG = LoggerFactory.getLogger(AssertionReplayMaintenance.class);
    private final ControlService control;
    public AssertionReplayMaintenance(ControlService control) { this.control = control; }
    @Scheduled(fixedDelayString = "${runtime.auth.replay-cleanup-ms:60000}", initialDelayString = "${runtime.auth.replay-cleanup-ms:60000}")
    public void removeExpiredAssertions() {
        try { control.purgeExpiredAssertions(); }
        catch (RuntimeException error) { LOG.warn("Expired assertion cleanup failed; replay records retained"); }
    }
}
