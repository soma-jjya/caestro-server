package com.caestro.server.domain.subscription.coupon;

import com.caestro.server.global.ratelimit.RedisRateLimiter;
import com.caestro.server.global.security.CustomUserDetails;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class CouponController {
    private final CouponService service;
    private final RedisRateLimiter limiter;
    private final CouponRegistrationCheck registrationCheck;
    public record Claim(String code) {}
    public record Update(boolean enabled, int capacity) {}

    @GetMapping("/catalog/studio/coupons")
    public List<CouponService.Campaign> campaigns() { return service.campaigns(); }

    @PostMapping("/catalog/studio/coupons")
    public CouponService.Campaign create(@RequestBody CouponService.Create request) {
        try { return service.create(request); }
        catch (DataIntegrityViolationException | org.hibernate.exception.ConstraintViolationException e) {
            throw new CouponService.Rejected(HttpStatus.CONFLICT, "이미 등록한 코드입니다.");
        }
    }

    @PostMapping("/catalog/studio/coupons/check")
    public CouponRegistrationCheck.Result check(@RequestBody Claim request) {
        return registrationCheck.verify(request.code());
    }

    @PutMapping("/catalog/studio/coupons/{id}")
    public CouponService.Campaign edit(@PathVariable long id, @RequestBody Update req) {
        return service.edit(id, req.enabled(), req.capacity());
    }

    @GetMapping("/subscriptions/coupons")
    public List<CouponService.Pass> wallet(@AuthenticationPrincipal CustomUserDetails user) {
        return service.wallet(user.getUserId());
    }

    @PostMapping("/subscriptions/coupons")
    public CouponService.Pass claim(@AuthenticationPrincipal CustomUserDetails user, @RequestBody Claim request) {
        if (!limiter.tryAcquire("rl:coupon:claim:" + user.getUserId(), 10, Duration.ofMinutes(5)))
            throw new CouponService.Rejected(HttpStatus.TOO_MANY_REQUESTS, "잠시 후 다시 시도해 주세요.");
        return service.claim(user.getUserId(), request.code());
    }

    @PostMapping("/subscriptions/coupons/{id}/activate")
    public CouponService.Pass activate(@AuthenticationPrincipal CustomUserDetails user, @PathVariable long id) {
        return service.activate(user.getUserId(), id);
    }

    @ExceptionHandler(CouponService.Rejected.class)
    public ResponseEntity<Map<String,String>> rejected(CouponService.Rejected error) {
        return ResponseEntity.status(error.status).body(Map.of("message", error.getMessage()));
    }
}
