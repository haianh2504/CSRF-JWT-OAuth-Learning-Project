package org.example.backend.auth.security;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.util.ArrayList;
import java.util.List;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/** Cấu hình encoder/decoder HS256 dùng chung cho issue và verify access JWT. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(JwtProperties.class)
public class JwtSecurityConfiguration {

    /** Tạo HMAC key từ secret Base64 được provision ngoài source code. */
    @Bean
    public SecretKey jwtSigningKey(JwtProperties properties) {
        return new SecretKeySpec(properties.signingKeyBytes(), "HmacSHA256");
    }

    /** Cung cấp UTC clock dùng chung để claim và TTL có thể test deterministic. */
    @Bean
    public Clock applicationClock() {
        return Clock.systemUTC();
    }

    /** Cung cấp encoder HS256 để auth service phát hành access token. */
    @Bean
    public JwtEncoder jwtEncoder(SecretKey jwtSigningKey) {
        return NimbusJwtEncoder.withSecretKey(jwtSigningKey).build();
    }

    /** Cung cấp decoder HS256 cùng validator issuer, audience và access claims. */
    @Bean
    public JwtDecoder jwtDecoder(SecretKey jwtSigningKey, JwtProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtSigningKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(new AccessTokenValidator(properties));
        return decoder;
    }

    /** Validator tổng hợp để JWT chỉ hợp lệ với đúng issuer/audience và claim contract. */
    private static final class AccessTokenValidator implements OAuth2TokenValidator<Jwt> {

        private final OAuth2TokenValidator<Jwt> standardValidator;
        private final JwtProperties properties;

        /** Khởi tạo validator chuẩn và validator riêng cho access token. */
        private AccessTokenValidator(JwtProperties properties) {
            this.standardValidator = JwtValidators.createDefaultWithIssuer(properties.getIssuer());
            this.properties = properties;
        }

        /** Từ chối token thiếu claim bắt buộc, sai audience hoặc chứa role ngoài contract. */
        @Override
        public OAuth2TokenValidatorResult validate(Jwt jwt) {
            List<OAuth2Error> errors = new ArrayList<>();
            OAuth2TokenValidatorResult standardResult = standardValidator.validate(jwt);
            if (standardResult.hasErrors()) {
                standardResult.getErrors().forEach(errors::add);
            }
            if (jwt.getAudience().size() != 1 || !jwt.getAudience().contains(properties.getAudience())) {
                errors.add(error("invalid_token", "The JWT audience is invalid."));
            }
            if (jwt.getSubject() == null || jwt.getId() == null
                    || !isUuid(jwt.getId())
                    || !isUuid(jwt.getClaimAsString("sid"))
                    || !"access".equals(jwt.getClaimAsString("token-type"))) {
                errors.add(error("invalid_token", "The JWT access claims are invalid."));
            }
            Instant issuedAt = jwt.getIssuedAt();
            Instant expiresAt = jwt.getExpiresAt();
            if (issuedAt == null || expiresAt == null
                    || Duration.between(issuedAt, expiresAt).compareTo(Duration.ofMinutes(10)) > 0) {
                errors.add(error("invalid_token", "The JWT lifetime is invalid."));
            }
            if (jwt.getClaims().containsKey("role")) {
                errors.add(error("invalid_token", "The role claim is not supported."));
            }
            return errors.isEmpty()
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(errors);
        }

        /** Tạo lỗi validator không chứa token hoặc signing material. */
        private OAuth2Error error(String code, String description) {
            return new OAuth2Error(code, description, null);
        }

        /** Kiểm tra jti và sid có đúng UUID format trước khi dùng cho session logic. */
        private boolean isUuid(String value) {
            try {
                UUID.fromString(value);
                return true;
            } catch (IllegalArgumentException | NullPointerException exception) {
                return false;
            }
        }
    }
}
