package com.caestro.server.domain.subscription.coupon;

import static org.assertj.core.api.Assertions.*;
import com.caestro.server.domain.user.entity.User;
import com.caestro.server.domain.user.repository.UserRepository;
import com.caestro.server.domain.subscription.entity.Subscription;
import com.caestro.server.domain.subscription.repository.SubscriptionRepository;
import com.caestro.server.domain.subscription.service.SubscriptionService;
import com.caestro.server.domain.subscription.enums.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.*;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.*;

@DataJpaTest(properties={"spring.test.database.replace=NONE","spring.datasource.url=jdbc:h2:mem:coupons;DB_CLOSE_DELAY=-1","spring.datasource.driver-class-name=org.h2.Driver","spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"},showSql=false)
@ContextConfiguration(classes=CouponServiceTest.Config.class)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class CouponServiceTest {
    @Configuration(proxyBeanMethods=false)
    @EnableJpaAuditing
    @EntityScan(basePackageClasses={User.class,Subscription.class,Coupon.class})
    @EnableJpaRepositories(basePackageClasses={UserRepository.class,SubscriptionRepository.class})
    @Import({CouponService.class, SubscriptionService.class})
    static class Config {
        @Bean Clock clock(){return Clock.systemDefaultZone();}
    }
    @Autowired CouponService coupons;
    @Autowired SubscriptionService pro;
    @Autowired UserRepository users;
    Long user(boolean guest) {
        return users.save(User.builder().oauthProvider(guest?null:"test").oauthId(UUID.randomUUID().toString())
                .nickname("coupon").role(User.Role.USER).build()).getId();
    }
    CouponService.Campaign create(String period,int capacity) {
        return coupons.create(new CouponService.Create(UUID.randomUUID().toString().substring(0,12),
                "테스트",period,capacity,null,Instant.now().plusSeconds(3600)));
    }
    @Test void registrationAndUseAreSeparateAndIdempotent(){
        var c=create("weekly",1);
        Long id=user(false), other=user(false);
        var pass=coupons.claim(id,c.code().toLowerCase(Locale.ROOT));
        assertThat(coupons.claim(id,c.code()).id()).isEqualTo(pass.id());
        assertThat(pro.isActivePremium(id)).isFalse();
        assertThatThrownBy(()->coupons.claim(other,c.code())).isInstanceOf(CouponService.Rejected.class);
        assertThatThrownBy(()->coupons.activate(other,pass.id())).isInstanceOf(CouponService.Rejected.class);
        coupons.edit(c.id(),false,2);
        assertThatThrownBy(()->coupons.claim(other,c.code())).isInstanceOf(CouponService.Rejected.class);
        var used=coupons.activate(id,pass.id());
        assertThat(used.expiresAt()-used.usedAt()).isEqualTo(Duration.ofDays(7).toMillis());
        assertThat(coupons.activate(id,pass.id()).expiresAt()).isEqualTo(used.expiresAt());
        assertThat(pro.getMySubscription(id).store()).isEqualTo(SubscriptionStore.COUPON);
        assertThat(pro.isActivePremium(id)).isTrue();
        var next=coupons.claim(id,create("monthly",3).code());
        assertThatThrownBy(()->coupons.activate(id,next.id())).isInstanceOf(CouponService.Rejected.class);
        assertThat(coupons.wallet(id).getFirst().usedAt()).isNull();
        assertThat(coupons.edit(c.id(),true,2).activated()).isOne();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"monthly,1","quarterly,3","half_yearly,6"})
    void grantsCalendarMonthsOnce(String period, int months) {
        Long uid = user(false);
        var pass = coupons.claim(uid, create(period, 1).code());
        var used = coupons.activate(uid, pass.id());
        var start = Instant.ofEpochMilli(used.usedAt()).atZone(ZoneId.of("Asia/Seoul"));
        assertThat(used.expiresAt()).isEqualTo(start.plusMonths(months).toInstant().toEpochMilli());
        assertThat(coupons.activate(uid, pass.id()).expiresAt()).isEqualTo(used.expiresAt());
        var membership = pro.getMySubscription(uid);
        assertThat(membership.basePlanId()).isEqualTo(period);
        assertThat(membership.autoRenewing()).isFalse();
    }

    @Test void clampsToMonthEndInKoreaAndRejectsUnknownTerms() {
        // Aug 31, 00:30 KST => Feb 29, 00:30 KST in a leap year.
        assertThat(CouponService.expiresAt(Instant.parse("2023-08-30T15:30:00Z"), "half_yearly"))
                .isEqualTo(Instant.parse("2024-02-28T15:30:00Z"));
        assertThat(CouponService.expiresAt(Instant.parse("2026-11-30T00:00:00Z"), "quarterly"))
                .isEqualTo(Instant.parse("2027-02-28T00:00:00Z"));
        assertThatThrownBy(() -> create("annual", 1)).isInstanceOf(CouponService.Rejected.class);
        assertThatThrownBy(() -> create(null, 1)).isInstanceOf(CouponService.Rejected.class);
    }

    @Test void onlyOneClaimForLastSeat() throws Exception {
        var c=create("monthly",1);
        var start=new CyclicBarrier(2);
        try(var pool=Executors.newFixedThreadPool(2)) {
            List<Future<Long>> results=new ArrayList<>();
            for(Long uid:List.of(user(false),user(false))){
                results.add(pool.submit(()->{
                    start.await(5,TimeUnit.SECONDS);
                    try { coupons.claim(uid,c.code()); return uid; }
                    catch(CouponService.Rejected rejected){ return null; }
                }));
            }
            List<Long> winners=new ArrayList<>();
            for(var f:results) {Long id=f.get(10,TimeUnit.SECONDS);if(id!=null)winners.add(id);}
            assertThat(winners).hasSize(1);
            Long uid=winners.getFirst();
            var used=coupons.activate(uid,coupons.wallet(uid).getFirst().id());
            assertThat(used.expiresAt()).isEqualTo(Instant.ofEpochMilli(used.usedAt()).atZone(ZoneId.of("Asia/Seoul"))
                    .plusMonths(1).toInstant().toEpochMilli());
        }
    }
    @Test void rejectsGuestAndInvalidWindow(){
        var c=create("weekly",2);
        assertThatThrownBy(()->coupons.claim(user(true),c.code())).isInstanceOf(CouponService.Rejected.class);
        assertThatThrownBy(()->coupons.create(new CouponService.Create("TEST123","test","weekly",3,null,Instant.EPOCH)))
                .isInstanceOf(CouponService.Rejected.class);
    }

    @Autowired SubscriptionRepository subscriptions;

    @Test void paidTimeSurvivesCancellationAndWinsOverAnInactiveRow() {
        Long uid = user(false);
        var owner = users.findById(uid).orElseThrow();
        var now = LocalDateTime.now();
        var pass = coupons.claim(uid, create("monthly", 1).code());
        subscriptions.save(Subscription.builder().user(owner).plan(SubscriptionPlan.PREMIUM)
                .store(SubscriptionStore.APP_STORE).status(SubscriptionStatus.CANCELED)
                .startedAt(now.minusDays(7)).expiresAt(now.plusDays(30)).autoRenewing(false).build());
        var paid = subscriptions.save(Subscription.builder().user(owner).plan(SubscriptionPlan.PREMIUM)
                .store(SubscriptionStore.GOOGLE_PLAY).status(SubscriptionStatus.ACTIVE)
                .startedAt(now.minusDays(2)).expiresAt(now.plusDays(5)).autoRenewing(false).build());
        assertThat(pro.getMySubscription(uid).store()).isEqualTo(SubscriptionStore.GOOGLE_PLAY);
        assertThatThrownBy(() -> coupons.activate(uid, pass.id())).isInstanceOf(CouponService.Rejected.class);
        assertThat(coupons.wallet(uid).getFirst().usedAt()).isNull();
        paid.markReplaced(now);
        subscriptions.save(paid);
        assertThat(coupons.activate(uid, pass.id()).usedAt()).isNotNull();
        assertThat(pro.getMySubscription(uid).store()).isEqualTo(SubscriptionStore.COUPON);
    }

    @Test void twoDevicesCannotActivateTwoDifferentPassesAtOnce() throws Exception {
        Long uid = user(false);
        var barrier = new CyclicBarrier(2);
        var first = coupons.claim(uid, create("monthly", 1).code());
        var second = coupons.claim(uid, create("weekly", 1).code());
        try (var pool = Executors.newFixedThreadPool(2)) {
            List<Future<Boolean>> attempts = new ArrayList<>();
            for (var pass : List.of(first, second)) {
                attempts.add(pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    try { coupons.activate(uid, pass.id()); return true; }
                    catch (CouponService.Rejected rejected) { return false; }
                }));
            }
            assertThat(attempts.getFirst().get(10, TimeUnit.SECONDS))
                    .isNotEqualTo(attempts.getLast().get(10, TimeUnit.SECONDS));
        }
        assertThat(coupons.wallet(uid).stream().filter(p -> p.usedAt() != null)).hasSize(1);
        assertThat(subscriptions.findByUserIdOrderByExpiresAtDesc(uid)).hasSize(1);
    }
}
