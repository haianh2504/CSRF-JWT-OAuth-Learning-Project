package org.example.backend.common.validation;

import java.net.IDN;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** Chứa các rule thuần để DTO validation và service dùng cùng một contract. */
public final class UserRegistrationRules {

    private static final int MAX_PASSWORD_CODE_POINTS = 64;
    private static final int MIN_PASSWORD_CODE_POINTS = 8;
    private static final int MAX_PASSWORD_UTF8_BYTES = 72;
    private static final int MAX_EMAIL_BYTES = 254;
    private static final int MAX_LOCAL_PART_BYTES = 64;
    private static final int MAX_DOMAIN_BYTES = 255;
    private static final Pattern DOT_ATOM_LOCAL_PART = Pattern.compile(
            "[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*"
    );

    private UserRegistrationRules() {
    }

    /** Chuẩn hóa email hợp lệ thành local-part lowercase và domain IDNA lowercase. */
    public static Optional<String> normalizeEmail(String email) {
        if (email == null) {
            return Optional.empty();
        }
        String candidate = email.strip();
        int atIndex = candidate.indexOf('@');
        if (candidate.isEmpty()
                || atIndex <= 0
                || atIndex != candidate.lastIndexOf('@')
                || atIndex == candidate.length() - 1
                || containsWhitespace(candidate)) {
            return Optional.empty();
        }

        String localPart = candidate.substring(0, atIndex);
        String domain = candidate.substring(atIndex + 1);
        String asciiDomain;
        try {
            asciiDomain = IDN.toASCII(domain, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }

        String normalizedEmail = localPart.toLowerCase(Locale.ROOT) + "@" + asciiDomain;
        if (!DOT_ATOM_LOCAL_PART.matcher(localPart).matches()
                || !hasOnlyAscii(localPart)
                || localPart.getBytes(StandardCharsets.US_ASCII).length > MAX_LOCAL_PART_BYTES
                || asciiDomain.isEmpty()
                || asciiDomain.getBytes(StandardCharsets.US_ASCII).length > MAX_DOMAIN_BYTES
                || normalizedEmail.getBytes(StandardCharsets.US_ASCII).length > MAX_EMAIL_BYTES) {
            return Optional.empty();
        }
        return Optional.of(normalizedEmail);
    }

    /** Kiểm tra password policy trước khi password được đưa vào BCrypt. */
    public static boolean isValidPassword(String password) {
        if (password == null || password.isEmpty()) {
            return false;
        }

        int codePointCount = password.codePointCount(0, password.length());
        boolean hasUppercase = false;
        boolean hasLowercase = false;
        boolean hasDecimalDigit = false;
        boolean hasPunctuationOrSymbol = false;

        for (int index = 0; index < password.length();) {
            int codePoint = password.codePointAt(index);
            hasUppercase |= Character.isUpperCase(codePoint);
            hasLowercase |= Character.isLowerCase(codePoint);
            hasDecimalDigit |= Character.isDigit(codePoint);
            hasPunctuationOrSymbol |= isPunctuationOrSymbol(codePoint);
            if (isNonPrintable(codePoint)) {
                return false;
            }
            index += Character.charCount(codePoint);
        }

        return codePointCount >= MIN_PASSWORD_CODE_POINTS
                && codePointCount <= MAX_PASSWORD_CODE_POINTS
                && password.getBytes(StandardCharsets.UTF_8).length <= MAX_PASSWORD_UTF8_BYTES
                && hasUppercase
                && hasLowercase
                && hasDecimalDigit
                && hasPunctuationOrSymbol;
    }

    /** Xác định whitespace không hợp lệ trong email. */
    private static boolean containsWhitespace(String value) {
        return value.codePoints().anyMatch(codePoint ->
                Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint));
    }

    /** Đảm bảo local-part không chứa Unicode ngoài contract hiện tại. */
    private static boolean hasOnlyAscii(String value) {
        return value.chars().allMatch(character -> character <= 0x7F);
    }

    /** Nhận diện Unicode punctuation/symbol được tính là ký tự đặc biệt. */
    private static boolean isPunctuationOrSymbol(int codePoint) {
        int type = Character.getType(codePoint);
        return type == Character.CONNECTOR_PUNCTUATION
                || type == Character.DASH_PUNCTUATION
                || type == Character.START_PUNCTUATION
                || type == Character.END_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION
                || type == Character.FINAL_QUOTE_PUNCTUATION
                || type == Character.OTHER_PUNCTUATION
                || type == Character.MATH_SYMBOL
                || type == Character.CURRENCY_SYMBOL
                || type == Character.MODIFIER_SYMBOL
                || type == Character.OTHER_SYMBOL;
    }

    /** Loại bỏ control/format code point để password chỉ chứa ký tự hiển thị được. */
    private static boolean isNonPrintable(int codePoint) {
        int type = Character.getType(codePoint);
        return Character.isISOControl(codePoint)
                || type == Character.FORMAT
                || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR
                || type == Character.SURROGATE
                || type == Character.UNASSIGNED
                || type == Character.PRIVATE_USE;
    }
}
