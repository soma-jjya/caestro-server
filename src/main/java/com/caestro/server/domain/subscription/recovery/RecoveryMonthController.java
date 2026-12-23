package com.caestro.server.domain.subscription.recovery;

import com.caestro.server.global.security.CustomUserDetails;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class RecoveryMonthController {
    private final RecoveryMonthService service;

    @PostMapping("/subscriptions/recovery-month")
    public ResponseEntity<RecoveryMonthService.Window> open(@AuthenticationPrincipal CustomUserDetails principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.open(principal.getUserId()));
    }
}
