package com.caestro.server.domain.subscription.recovery;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.caestro.server.domain.dailylimit.enums.DailyAction;
import com.caestro.server.domain.dailylimit.service.DailyUsageService;
import com.caestro.server.domain.subscription.coupon.CouponService;
import com.caestro.server.domain.subscription.entity.Subscription;
import com.caestro.server.domain.subscription.enums.*;
import com.caestro.server.domain.subscription.repository.SubscriptionRepository;
import com.caestro.server.domain.subscription.service.SubscriptionService;
import com.caestro.server.domain.user.entity.User;
import com.caestro.server.domain.user.repository.UserRepository;
import com.caestro.server.global.jwt.JwtProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import jakarta.persistence.EntityManager;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "catalog.studio-key=coupon-flow-test")
@AutoConfigureMockMvc
class RecoveryMonthTest {
    private static final String PATH = "/subscriptions/recovery-month";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    @Autowired EntityManager db;
    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @Autowired UserRepository users;
    @Autowired SubscriptionRepository rows;
    @Autowired SubscriptionService subscriptions;
    @Autowired DailyUsageService daily;
    @Autowired RecoveryMonthService service;
    @Autowired CouponService coupons;
    @Autowired JdbcTemplate sql;
    @Autowired ObjectMapper json;

    private Long user(boolean guest) {
        return users.saveAndFlush(User.builder().role(User.Role.USER).nickname("tester")
                .deviceId(guest ? UUID.randomUUID().toString() : null)
                .oauthProvider(guest ? null : "test").oauthId(guest ? null : UUID.randomUUID().toString())
                .build()).getId();
    }

    private void enroll(Long id, Long storeSubscription) {
        sql.update("insert into pose_recovery_month(user_id, store_subscription_id) values (?,?)", id, storeSubscription);
    }

    @Test @Transactional void guestFirstOpenOnlyNeverCreatesAPurchase() throws Exception {
        Long id = user(true);
        Long other = user(false);
        enroll(id,null);
        enroll(other,null);
        String auth = "Bearer " + jwt.generateAccessToken(id, User.Role.USER);
        mvc.perform(post(PATH)).andExpect(status().is4xxClientError());
        mvc.perform(get("/subscriptions/me").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        assertThat(subscriptions.isActivePremium(id)).isFalse();
        var result = mvc.perform(post(PATH).header("Authorization", auth).param("userId", other.toString())
                        .contentType("application/json").content("{\"expiresAt\":1,\"months\":12}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.userId").value(id)).andReturn().getResponse().getContentAsString();
        var first = json.readTree(result);
        var next = service.open(id);
        assertThat(first.path("startsAt").asLong()).isEqualTo(next.startsAt());
        assertThat(first.path("expiresAt").asLong()).isEqualTo(next.expiresAt());
        assertThat(Instant.ofEpochMilli(next.startsAt()).atZone(SEOUL).plusMonths(1).toInstant().toEpochMilli())
                .isEqualTo(next.expiresAt());
        assertThat(subscriptions.isActivePremium(id)).isTrue();
        assertThat(subscriptions.isActivePremium(other)).isFalse();
        assertThat(daily.consume(id, DailyAction.FOURCUT_SAVE, "test").unlimited()).isTrue();
        assertThat(subscriptions.getMySubscription(id).active()).isFalse();
        assertThat(rows.findByUserIdOrderByExpiresAtDesc(id)).isEmpty();
        assertThat(rows.hasRecoveryAccess(id, next.startsAt() - 1)).isFalse();
        assertThat(rows.hasRecoveryAccess(id, next.startsAt())).isTrue();
        assertThat(rows.hasRecoveryAccess(id, next.expiresAt() - 1)).isTrue();
        assertThat(rows.hasRecoveryAccess(id, next.expiresAt())).isFalse();
    }

    @Test @Transactional void newAccountsAndStoreReservationsReceiveNoWindow() {
        Long after = user(true);
        Long paid = user(false);
        enroll(paid, 144L);
        assertThat(service.open(after).expiresAt()).isNull();
        assertThat(service.open(paid).startsAt()).isNull();
        assertThat(subscriptions.isActivePremium(paid)).isFalse();
        assertThat(rows.findByUserIdOrderByExpiresAtDesc(paid)).isEmpty();
    }

    @Test @Transactional void aPurchaseAfterCutoffIsNotOverwrittenOrExtended() {
        Long id = user(false);
        enroll(id, null);
        var end = LocalDateTime.now().plusDays(4).withNano(0);
        var paid = rows.saveAndFlush(Subscription.builder().user(users.getReferenceById(id))
                .plan(SubscriptionPlan.PREMIUM).status(SubscriptionStatus.ACTIVE).store(SubscriptionStore.APP_STORE)
                .autoRenewing(false).startedAt(end.minusMonths(1)).expiresAt(end).build());
        assertThat(service.open(id).startsAt()).isNull();
        assertThat(rows.findById(paid.getId()).orElseThrow().getExpiresAt()).isEqualTo(end);
        assertThat(subscriptions.getMySubscription(id).autoRenewing()).isFalse();
    }

    @Test @Transactional void expiredWindowNeverReopens() {
        Long id = user(false);
        sql.update("insert into pose_recovery_month(user_id,opened_at_ms,ends_at_ms) values (?,?,?)", id, 1, 100);
        assertThat(service.open(id).expiresAt()).isEqualTo(100L);
        assertThat(subscriptions.isActivePremium(id)).isFalse();
    }

    @Test @Transactional void savedPassCannotBeSpentDuringFreeAccess() {
        var id = user(false);
        enroll(id, null);
        var c = coupons.create(new CouponService.Create(UUID.randomUUID().toString().substring(0,12),
                "test", "monthly", 1, null, Instant.now().plusSeconds(1800)));
        var pass = coupons.claim(id,c.code());
        service.open(id);
        assertThatThrownBy(() -> coupons.activate(id,pass.id())).hasMessageContaining("Pro");
        assertThat(coupons.wallet(id).getFirst().usedAt()).isNull();
    }

    @Test void twoPhonesReceiveTheSameMonth() throws Exception {
        Long id = user(false);
        enroll(id, null);
        try (var pool = Executors.newFixedThreadPool(6)) {
            var gate = new CountDownLatch(1);
            List<Future<RecoveryMonthService.Window>> futures = new ArrayList<>();
            for (int i=0; i<6; i++) futures.add(pool.submit(() -> {gate.await(); return service.open(id);}));
            gate.countDown();
            var first = futures.getFirst().get(10, TimeUnit.SECONDS);
            assertThat(first.startsAt()).isPositive();
            for (var future : futures) {
                var current = future.get(10, TimeUnit.SECONDS);
                assertThat(current.startsAt()).isEqualTo(first.startsAt());
                assertThat(current.expiresAt()).isEqualTo(first.expiresAt());
            }
        } finally {
            sql.update("delete from pose_recovery_month where user_id=?",id);
            users.deleteById(id);
        }
    }

    @Test @Transactional void calendarMonthClampsInSeoulAndDoesNotRestartAtExpiry() {
        var id = user(true);
        enroll(id, null);
        Clock jan = Clock.fixed(Instant.parse("2027-01-30T16:01:00Z"), ZoneOffset.UTC);
        var grant = new RecoveryMonthService(db, rows, jan).open(id);
        assertThat(grant.expiresAt()).isEqualTo(Instant.parse("2027-02-27T16:01:00Z").toEpochMilli());
        Clock end = Clock.fixed(Instant.ofEpochMilli(grant.expiresAt()), ZoneOffset.UTC);
        assertThat(new RecoveryMonthService(db, rows, end).open(id).expiresAt()).isEqualTo(grant.expiresAt());
    }

    @Test @Transactional void previewIsStudioOnlyAndRedactsReceipts() throws Exception {
        Long id = user(false);
        var row = rows.saveAndFlush(Subscription.builder().user(users.getReferenceById(id))
                .plan(SubscriptionPlan.PREMIUM).status(SubscriptionStatus.ACTIVE).store(SubscriptionStore.GOOGLE_PLAY)
                .purchaseToken("sensitive-preview-fixture").autoRenewing(true).basePlanId("weekly")
                .startedAt(LocalDateTime.now().minusDays(1)).expiresAt(LocalDateTime.now().plusDays(6)).build());
        enroll(id,row.getId());
        var path = "/admin/ops/recovery-month";
        mvc.perform(get(path)).andExpect(status().is4xxClientError());
        mvc.perform(get(path).header("Authorization", "Bearer " + jwt.generateAccessToken(id, User.Role.USER)))
                .andExpect(status().isForbidden());
        var body = mvc.perform(get(path).header("X-Studio-Key","coupon-flow-test")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.candidates[0].userId").value(id))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("sensitive-preview-fixture", "purchaseToken", "nickname");
        sql.update("""
                insert into pose_recovery_renewal (user_id, request_id, submitted_at_ms, previous_end_ms,
                    days_requested, effective_end_ms, result) values (?,?,?,?,?,?,?)
                """, id, "private-request-id", 1L, 1000L, 30, 2592001000L, "EXTENDED");
        var audited = mvc.perform(get(path).header("X-Studio-Key","coupon-flow-test")).andExpect(status().isOk())
                .andExpect(jsonPath("$.candidates[0].operation").value("EXTENDED"))
                .andExpect(jsonPath("$.candidates[0].effectiveEnd").value(2592001000L))
                .andExpect(jsonPath("$.candidates[0].proposedEnd").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(audited).doesNotContain("private-request-id","sensitive-preview-fixture");

        assertThat(service.open(id).expiresAt()).isNull();
    }
}
