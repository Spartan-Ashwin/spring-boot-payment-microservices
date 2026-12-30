package com.elos.payments.payment_validation_service.filter;

import com.elos.payments.payment_validation_service.security.NonceStore;
import com.elos.payments.payment_validation_service.util.HmacUtil;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

class HmacFilterTest {

    private static final String TEST_SECRET = "unit-test-dummy-secret";
    private static final Instant FIXED_NOW = Instant.ofEpochSecond(1_700_000_000L);

    private final HmacUtil hmacUtil = new HmacUtil();
    private final InMemoryNonceStore nonceStore = new InMemoryNonceStore();
    private final HmacFilter filter = new HmacFilter(
            hmacUtil,
            nonceStore,
            TEST_SECRET,
            300,
            Duration.ofSeconds(600),
            Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
    );

    @Test
    void acceptsValidSignedRequestAndRejectsReplayedNonce() throws Exception {
        String body = "{\"merchantTransactionId\":\"tx-1\",\"amount\":99.50,\"currency\":\"USD\"}";
        String ts = String.valueOf(FIXED_NOW.getEpochSecond());
        String nonce = "nonce-abc-1";
        String sig = hmacUtil.calculateHmac(hmacUtil.buildCanonicalPayload(ts, nonce, body), TEST_SECRET);

        MockHttpServletResponse first = executeRequest(body, sig, ts, nonce);
        assertEquals(200, first.getStatus());

        MockHttpServletResponse replay = executeRequest(body, sig, ts, nonce);
        assertEquals(401, replay.getStatus());
        assertTrue(replay.getContentAsString().contains("REPLAYED_NONCE"));
    }

    @Test
    void rejectsStaleTimestampWithoutBurningNonce() throws Exception {
        String body = "{\"merchantTransactionId\":\"tx-2\"}";
        String staleTs = String.valueOf(FIXED_NOW.getEpochSecond() - 600);
        String nonce = "nonce-stale-1";
        String sig = hmacUtil.calculateHmac(hmacUtil.buildCanonicalPayload(staleTs, nonce, body), TEST_SECRET);

        MockHttpServletResponse res = executeRequest(body, sig, staleTs, nonce);
        assertEquals(401, res.getStatus());
        assertTrue(res.getContentAsString().contains("STALE_TIMESTAMP"));
        assertFalse(nonceStore.seen.contains(nonce));
    }

    @Test
    void rejectsInvalidSignatureWithoutBurningNonce() throws Exception {
        String body = "{\"merchantTransactionId\":\"tx-3\"}";
        String ts = String.valueOf(FIXED_NOW.getEpochSecond());
        String nonce = "nonce-bad-sig";

        MockHttpServletResponse res = executeRequest(body, "invalid-sig", ts, nonce);
        assertEquals(401, res.getStatus());
        assertTrue(res.getContentAsString().contains("INVALID_SIGNATURE"));
        assertFalse(nonceStore.seen.contains(nonce));
    }

    @Test
    void rejectsMissingRequiredHeaders() throws Exception {
        String body = "{\"merchantTransactionId\":\"tx-4\"}";

        assertEquals(401, executeRequest(body, null, "1700000000", "n1").getStatus());
        assertEquals(401, executeRequest(body, "sig", null, "n1").getStatus());
        assertEquals(401, executeRequest(body, "sig", "1700000000", null).getStatus());
    }

    @Test
    void supportsPreviousKeyDuringZeroDowntimeRotationAndRejectsUnknownKeyId() throws Exception {
        HmacFilter rotating = new HmacFilter(
                hmacUtil,
                new InMemoryNonceStore(),
                "new-secret-v2",
                "v2",
                "old-secret-v1",
                "v1",
                300,
                Duration.ofSeconds(600),
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
        );
        String body = "{\"merchantTransactionId\":\"tx-rot\"}";
        String ts = String.valueOf(FIXED_NOW.getEpochSecond());

        String sigOld = hmacUtil.calculateHmac(hmacUtil.buildCanonicalPayload(ts, "n-old", body), "old-secret-v1");
        MockHttpServletRequest oldReq = buildRequest(body, sigOld, ts, "n-old");
        oldReq.addHeader(HmacFilter.KEY_ID_HEADER, "v1");
        MockHttpServletResponse oldRes = new MockHttpServletResponse();
        rotating.doFilter(oldReq, oldRes, new MockFilterChain());
        assertEquals(200, oldRes.getStatus());

        String sigNew = hmacUtil.calculateHmac(hmacUtil.buildCanonicalPayload(ts, "n-new", body), "new-secret-v2");
        MockHttpServletRequest unknownReq = buildRequest(body, sigNew, ts, "n-new");
        unknownReq.addHeader(HmacFilter.KEY_ID_HEADER, "v0");
        MockHttpServletResponse unknownRes = new MockHttpServletResponse();
        rotating.doFilter(unknownReq, unknownRes, new MockFilterChain());
        assertEquals(401, unknownRes.getStatus());
        assertTrue(unknownRes.getContentAsString().contains("UNKNOWN_KEY_ID"));
    }

    private MockHttpServletResponse executeRequest(String body, String sig, String ts, String nonce) throws Exception {
        MockHttpServletRequest req = buildRequest(body, sig, ts, nonce);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res;
    }

    private MockHttpServletRequest buildRequest(String body, String sig, String ts, String nonce) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/validate/payment");
        req.setContentType("application/json");
        req.setContent(body.getBytes(StandardCharsets.UTF_8));
        if (sig != null) {
            req.addHeader(HmacFilter.HMAC_HEADER, sig);
        }
        if (ts != null) {
            req.addHeader(HmacFilter.TIMESTAMP_HEADER, ts);
        }
        if (nonce != null) {
            req.addHeader(HmacFilter.NONCE_HEADER, nonce);
        }
        return req;
    }

    private static final class InMemoryNonceStore implements NonceStore {
        private final Set<String> seen = ConcurrentHashMap.newKeySet();

        @Override
        public boolean claimNonce(String nonce, Duration ttl) {
            return seen.add(nonce);
        }
    }
}
