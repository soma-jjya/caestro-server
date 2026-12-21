package com.caestro.server.domain.subscription.coupon;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.caestro.server.domain.user.entity.User;
import com.caestro.server.domain.user.repository.UserRepository;
import com.caestro.server.global.jwt.JwtProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "catalog.studio-key=coupon-flow-test")
@AutoConfigureMockMvc
@Transactional
class CouponFlowTest {
    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @Autowired UserRepository users;
    @Autowired ObjectMapper json;

    @Test void studioToSignedInWalletAndPro() throws Exception {
        var user = users.save(User.builder().oauthProvider("test").oauthId(UUID.randomUUID().toString())
                .nickname("test").role(User.Role.USER).build());
        String auth = "Bearer " + jwt.generateAccessToken(user.getId(), User.Role.USER);
        String studio = "/catalog/studio/coupons";
        String wallet = "/subscriptions/coupons";
        String code = UUID.randomUUID().toString().substring(0, 12);
        mvc.perform(get(studio).header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(get(wallet)).andExpect(status().is4xxClientError());
        var create = new CouponService.Create(code, "Pass", "weekly", 2, null, Instant.now().plusSeconds(600));
        var campaign = mvc.perform(post(studio).header("X-Studio-Key", "coupon-flow-test")
                        .contentType("application/json").content(json.writeValueAsBytes(create)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.claimed").value(0))
                .andReturn().getResponse().getContentAsString();
        var pass = mvc.perform(post(wallet).header("Authorization", auth)
                        .contentType("application/json").content(json.writeValueAsBytes(new CouponController.Claim(code))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.claimedAt").isNumber())
                .andReturn().getResponse().getContentAsString();
        mvc.perform(put(studio + "/" + json.readTree(campaign).get("id").asLong())
                        .header("X-Studio-Key", "coupon-flow-test").contentType("application/json")
                        .content("{\"enabled\":false,\"capacity\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.claimed").value(1));
        mvc.perform(get(wallet).header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].period").value("weekly"));
        mvc.perform(post(wallet + "/" + json.readTree(pass).get("id").asLong() + "/activate")
                        .header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.expiresAt").isNumber());
        mvc.perform(get("/subscriptions/me").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.couponWalletAvailable").value(true))
                .andExpect(jsonPath("$.store").value("COUPON")).andExpect(jsonPath("$.autoRenewing").value(false));
        mvc.perform(get(studio).header("X-Studio-Key", "coupon-flow-test"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].activated").value(1));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"weekly", "monthly", "quarterly", "half_yearly"})
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void checkRollsBackAndLeavesLastSeatForTheCustomer(String period) throws Exception {
        String code = UUID.randomUUID().toString().substring(0, 16);
        String studio = "/catalog/studio/coupons";
        var request = new CouponService.Create(code, "Check", period, 1, null, Instant.now().plusSeconds(600));
        var payload = json.writeValueAsBytes(new CouponController.Claim(code));
        long before = users.count();
        mvc.perform(post(studio).header("X-Studio-Key", "coupon-flow-test")
                        .contentType("application/json").content(json.writeValueAsBytes(request)))
                .andExpect(status().isOk());
        mvc.perform(post(studio + "/check").contentType("application/json").content(payload))
                .andExpect(status().is4xxClientError());
        mvc.perform(post(studio + "/check").header("X-Studio-Key", "coupon-flow-test")
                        .contentType("application/json").content(payload))
                .andExpect(status().isOk()).andExpect(jsonPath("$.verified").value(true))
                .andExpect(jsonPath("$.period").value(period));
        org.junit.jupiter.api.Assertions.assertEquals(before, users.count());
        mvc.perform(get(studio).header("X-Studio-Key", "coupon-flow-test"))
                .andExpect(jsonPath("$[0].claimed").value(0)).andExpect(jsonPath("$[0].activated").value(0));
        var user = users.save(User.builder().oauthProvider("test").oauthId(UUID.randomUUID().toString())
                .nickname("test").role(User.Role.USER).build());
        String auth = "Bearer " + jwt.generateAccessToken(user.getId(), User.Role.USER);
        for (int retry = 0; retry < 2; retry++) {
            mvc.perform(post("/subscriptions/coupons").header("Authorization", auth)
                            .contentType("application/json").content(payload))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.period").value(period));
        }
        mvc.perform(get("/subscriptions/coupons").header("Authorization", auth))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(post(studio + "/check").header("X-Studio-Key", "coupon-flow-test")
                        .contentType("application/json").content(payload))
                .andExpect(status().isConflict());
        mvc.perform(get(studio).header("X-Studio-Key", "coupon-flow-test"))
                .andExpect(jsonPath("$[0].claimed").value(1)).andExpect(jsonPath("$[0].activated").value(0));
    }
}
