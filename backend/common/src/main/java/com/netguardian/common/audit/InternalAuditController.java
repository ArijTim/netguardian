package com.netguardian.common.audit;

import java.time.Instant;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Lets auth-service merge every service's audit trail into GET /api/audit (internal network only). */
@RestController
@RequestMapping("/internal/audit")
public class InternalAuditController {

    private final AuditService audit;

    public InternalAuditController(AuditService audit) {
        this.audit = audit;
    }

    @GetMapping
    public List<AuditService.AuditEntry> latest(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                               @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                               @RequestParam(defaultValue = "200") int limit) {
        return audit.latest(from, to, Math.min(Math.max(limit, 1), 500));
    }
}
