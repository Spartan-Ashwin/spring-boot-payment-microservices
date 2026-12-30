package com.elos.payments.mock_trustly_service.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MockTrustlyControllerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void timeoutAfterApplyReplaysSameRefundWithoutDoubleExecution() {
        MockTrustlyController controller = new MockTrustlyController();
        controller.setMode(MockTrustlyController.FaultMode.TIMEOUT_AFTER_APPLY, 50, null);

        ObjectNode payload = mapper.createObjectNode();
        payload.put("transactionReferenceId", "tx-900");
        payload.put("amount", "199.00");

        // First call applies refund then simulates response delay/timeout.
        ResponseEntity<Map<String, Object>> first = controller.refund("refund:tx-900", payload);
        assertEquals(200, first.getStatusCode().value());
        String refundId = String.valueOf(first.getBody().get("refundId"));
        assertEquals(Boolean.FALSE, first.getBody().get("replayed"));

        // Retry with the same Idempotency-Key returns the original refundId without executing again.
        ResponseEntity<Map<String, Object>> retry = controller.refund("refund:tx-900", payload);
        assertEquals(200, retry.getStatusCode().value());
        assertEquals(refundId, String.valueOf(retry.getBody().get("refundId")));
        assertEquals(Boolean.TRUE, retry.getBody().get("replayed"));

        Map<String, Object> stats = controller.getRefunds().getBody();
        assertEquals(1, stats.get("executionCount"));
    }

    @Test
    void rejectsRefundWithoutIdempotencyKey() {
        MockTrustlyController controller = new MockTrustlyController();
        ObjectNode payload = mapper.createObjectNode();
        ResponseEntity<Map<String, Object>> res = controller.refund("", payload);
        assertEquals(400, res.getStatusCode().value());
    }
}
