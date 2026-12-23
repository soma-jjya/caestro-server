package com.caestro.server.domain.subscription.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.caestro.server.domain.subscription.appstore.AppStoreServerApi;
import com.caestro.server.domain.subscription.appstore.AppStoreSubscription;
import com.caestro.server.domain.subscription.enums.SubscriptionStore;
import java.time.*;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class RecoveryPreviewTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-23T05:46:57Z"), ZoneOffset.UTC);
    private final AppStoreServerApi api = mock(AppStoreServerApi.class);
    private final RecoveryPreview preview = new RecoveryPreview(null, clock, api, "app");
    private RecoveryPreview.Candidate check(String env, String owner, Long price, String discount, String expires) {
        when(api.configured()).thenReturn(true);
        when(api.getSubscription("original")).thenReturn(Optional.of(new AppStoreSubscription(
                1, "original", "txn", "monthly", "app", clock.instant(), Instant.parse(expires),
                null, null, false, env, new AppStoreSubscription.Billing(price, discount, owner))));
        return preview.check(7, SubscriptionStore.APP_STORE, "monthly", "original", "monthly", true, null);
    }

    @Test void readOnlyCalendarEstimateUsesVerifiedDateAndPreservesCancellation() {
        var row = check("Production","PURCHASED",100L,null,"2027-01-16T19:37:00Z");
        assertThat(row.check()).isEqualTo("PAID_ACTIVE");
        assertThat(row.days()).isEqualTo(31);
        assertThat(row.renews()).isFalse();
        assertThat(row.proposedEnd()).isEqualTo(Instant.parse("2027-02-16T19:37:00Z").toEpochMilli());
        verify(api).configured();
        verify(api).getSubscription("original");
        verifyNoMoreInteractions(api);
    }

    @Test void skipsUnpaidUnverifiedAndFamilySharedTransactions() {
        String end = "2027-01-16T19:37:00Z";
        assertThat(check("Sandbox","PURCHASED",100L,null,end).days()).isNull();
        assertThat(check("Production","FAMILY_SHARED",100L,null,end).days()).isNull();
        assertThat(check("Production","PURCHASED",100L,"FREE_TRIAL",end).days()).isNull();
        assertThat(check("Production","PURCHASED",null,null,end).days()).isNull();
        assertThat(check("Production","PURCHASED",0L,null,end).days()).isNull();
        assertThat(check("Production","PURCHASED",100L,null,"2026-12-22T10:10:00Z").days()).isNull();
    }
}
