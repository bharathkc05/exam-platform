package com.examplatform.proctoring.web;

import com.examplatform.proctoring.application.TelemetryService;
import com.examplatform.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** {@code POST /api/attempts/{id}/telemetry} → 202 (ARCHITECTURE §6.2 proctoring; PRD LCK-8). */
@RestController
class TelemetryController {

    record TelemetryBatch(@NotNull UUID batchId,
                          @NotNull @Size(max = 50) List<TelemetryService.@Valid @NotNull ClientFlag> flags) {
    }

    record Accepted(int stored) {
    }

    private final TelemetryService telemetry;

    TelemetryController(TelemetryService telemetry) {
        this.telemetry = telemetry;
    }

    @PostMapping("/api/attempts/{attemptId}/telemetry")
    @PreAuthorize("hasRole('STUDENT')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Accepted ingest(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId,
                    @RequestBody @Valid TelemetryBatch batch) {
        return new Accepted(telemetry.ingest(user, attemptId, batch.batchId(), batch.flags()));
    }
}
