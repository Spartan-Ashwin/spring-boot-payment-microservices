package com.elos.payments.payment_validation_service.filter;

import com.elos.payments.payment_validation_service.security.NonceStore;
import com.elos.payments.payment_validation_service.util.HmacUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Validates incoming client HMAC-SHA256 signatures with constant-time comparison
 * and timestamp + Redis nonce replay protection.
 */
@Component
public class HmacFilter extends OncePerRequestFilter {

    private static final Logger logger = LoggerFactory.getLogger(HmacFilter.class);

    public static final String HMAC_HEADER = "X-Client-Signature";
    public static final String TIMESTAMP_HEADER = "X-Timestamp";
    public static final String NONCE_HEADER = "X-Nonce";
    public static final String KEY_ID_HEADER = "X-Key-Id";

    private static final List<String> EXCLUDED_PATHS = List.of(
            "/api/validate/rules/refresh",
            "/api/validate/rules",
            "/actuator/health"
    );

    private final HmacUtil hmacUtil;
    private final NonceStore nonceStore;
    private final String hmacSecret;
    private final String activeKeyId;
    private final String previousHmacSecret;
    private final String previousKeyId;
    private final long maxSkewSeconds;
    private final Duration nonceTtl;
    private final Clock clock;

    @Autowired
    public HmacFilter(
            HmacUtil hmacUtil,
            NonceStore nonceStore,
            @Value("${client.hmac.secret}") String hmacSecret,
            @Value("${client.hmac.key-id:v1}") String activeKeyId,
            @Value("${client.hmac.previous-secret:}") String previousHmacSecret,
            @Value("${client.hmac.previous-key-id:}") String previousKeyId,
            @Value("${security.hmac.max-skew-seconds:300}") long maxSkewSeconds,
            @Value("${security.hmac.nonce-ttl-seconds:600}") long nonceTtlSeconds) {
        this(hmacUtil, nonceStore, hmacSecret, activeKeyId, previousHmacSecret, previousKeyId,
                maxSkewSeconds, Duration.ofSeconds(nonceTtlSeconds), Clock.systemUTC());
    }

    public HmacFilter(
            HmacUtil hmacUtil,
            NonceStore nonceStore,
            String hmacSecret,
            long maxSkewSeconds,
            Duration nonceTtl,
            Clock clock) {
        this(hmacUtil, nonceStore, hmacSecret, "v1", "", "", maxSkewSeconds, nonceTtl, clock);
    }

    public HmacFilter(
            HmacUtil hmacUtil,
            NonceStore nonceStore,
            String hmacSecret,
            String activeKeyId,
            String previousHmacSecret,
            String previousKeyId,
            long maxSkewSeconds,
            Duration nonceTtl,
            Clock clock) {
        this.hmacUtil = hmacUtil;
        this.nonceStore = nonceStore;
        this.hmacSecret = hmacSecret;
        this.activeKeyId = activeKeyId;
        this.previousHmacSecret = previousHmacSecret == null ? "" : previousHmacSecret;
        this.previousKeyId = previousKeyId == null ? "" : previousKeyId;
        this.maxSkewSeconds = maxSkewSeconds;
        this.nonceTtl = nonceTtl;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String uri = request.getRequestURI();
        if (isExcluded(uri)) {
            filterChain.doFilter(request, response);
            return;
        }

        ContentCachingRequestWrapper requestWrapper = new ContentCachingRequestWrapper(request);

        String clientSignature = requestWrapper.getHeader(HMAC_HEADER);
        if (clientSignature == null || clientSignature.isBlank()) {
            writeUnauthorized(response, "MISSING_SIGNATURE", "Missing X-Client-Signature header.");
            return;
        }

        String timestampHeader = requestWrapper.getHeader(TIMESTAMP_HEADER);
        if (timestampHeader == null || timestampHeader.isBlank()) {
            writeUnauthorized(response, "MISSING_TIMESTAMP", "Missing X-Timestamp header.");
            return;
        }

        long requestEpochSeconds;
        try {
            requestEpochSeconds = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException ex) {
            writeUnauthorized(response, "INVALID_TIMESTAMP", "X-Timestamp must be epoch seconds.");
            return;
        }

        long nowEpochSeconds = Instant.now(clock).getEpochSecond();
        if (Math.abs(nowEpochSeconds - requestEpochSeconds) > maxSkewSeconds) {
            writeUnauthorized(response, "STALE_TIMESTAMP", "Request timestamp is outside the allowed skew window.");
            return;
        }

        String nonce = requestWrapper.getHeader(NONCE_HEADER);
        if (nonce == null || nonce.isBlank()) {
            writeUnauthorized(response, "MISSING_NONCE", "Missing X-Nonce header.");
            return;
        }

        try {
            String requestBody = new String(requestWrapper.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String canonicalPayload = hmacUtil.buildCanonicalPayload(timestampHeader.trim(), nonce.trim(), requestBody);

            String keyId = requestWrapper.getHeader(KEY_ID_HEADER);
            String resolvedSecret = resolveSecret(keyId);
            if (resolvedSecret == null || resolvedSecret.isBlank()) {
                writeUnauthorized(response, "UNKNOWN_KEY_ID", "Unknown or retired X-Key-Id.");
                return;
            }

            if (!hmacUtil.verifyHmac(clientSignature, canonicalPayload, resolvedSecret)) {
                logger.warn("Request rejected: invalid HMAC signature from IP: {}", request.getRemoteAddr());
                writeUnauthorized(response, "INVALID_SIGNATURE", "Invalid signature.");
                return;
            }

            // Record nonce only AFTER cryptographic verification succeeds so unauthenticated
            // callers cannot burn valid nonces or fill Redis.
            if (!nonceStore.claimNonce(nonce.trim(), nonceTtl)) {
                logger.warn("Request rejected: replayed nonce '{}' from IP: {}", nonce, request.getRemoteAddr());
                writeUnauthorized(response, "REPLAYED_NONCE", "Nonce has already been used.");
                return;
            }

        } catch (Exception e) {
            logger.error("Unexpected exception during HMAC verification.", e);
            response.setStatus(HttpStatus.INTERNAL_SERVER_ERROR.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"code\":\"HMAC_ERROR\",\"error\":\"Error during signature verification.\"}");
            return;
        }

        filterChain.doFilter(requestWrapper, response);
    }

    private String resolveSecret(String keyId) {
        if (keyId == null || keyId.isBlank() || keyId.trim().equals(activeKeyId)) {
            return hmacSecret;
        }
        if (!previousKeyId.isBlank() && keyId.trim().equals(previousKeyId) && !previousHmacSecret.isBlank()) {
            return previousHmacSecret;
        }
        return null;
    }

    private boolean isExcluded(String uri) {
        return EXCLUDED_PATHS.stream().anyMatch(path -> uri.equals(path) || uri.startsWith(path + "/"));
    }

    private void writeUnauthorized(HttpServletResponse response, String code, String message) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"code\":\"" + code + "\",\"error\":\"" + message + "\"}");
    }
}
