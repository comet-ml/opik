package com.comet.opik.domain;

import com.google.common.hash.Hashing;
import com.google.common.net.InetAddresses;
import lombok.NonNull;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The first stage of a PII check: values whose shape and checksum, or the label the text gives them, make them
 * certain enough to fail the check without asking the decision model. A class with no pattern here, or a text where
 * none matches, is left to the model's question.
 * <p>
 * Every pattern runs in time linear in the text: a run of characters is only entered at its start, and repetitions
 * are bounded or possessive.
 */
final class PiiPatterns {

    private static final Pattern EMAIL = Pattern.compile(
            "(?<![\\w.%+-])[\\w.%+-]++@([A-Za-z0-9-]++(?:\\.[A-Za-z0-9-]++)++)");
    private static final Pattern TOP_LEVEL_DOMAIN = Pattern.compile("[A-Za-z]{2,24}");
    private static final Pattern URL = Pattern.compile(
            "(?i)\\b(?:https?|ftp)://[a-z0-9\\[]|(?<![\\w.@-])www\\.[a-z0-9-]++\\.[a-z]");

    private static final Pattern IPV4 = Pattern.compile("(?<![\\d.])(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}"
            + "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?!\\d|\\.\\d)");
    /** A dotted number right after one of these is a version or a section, not an address. */
    private static final Pattern VERSION_BEFORE = Pattern.compile(
            "(?i)(?:\\b(?:version|ver|release|build|v|section|sec|chapter|clause|step|rule)|§)\\s*\\.?\\s*$");
    private static final int VERSION_LOOKBACK = 12;
    private static final Pattern IPV6 = Pattern.compile("(?<![\\w:.])\\[?((?:[0-9A-Fa-f]{0,4}:){2,7}"
            + "(?:[0-9A-Fa-f]{0,4}|\\d{1,3}(?:\\.\\d{1,3}){3}))(?:%\\w+)?\\]?(?![\\w:])");

    /** Two letters, two digits and the rest, which may run into the next words: the country fixes the length. */
    private static final Pattern IBAN = Pattern.compile("(?i)(?<![a-z0-9])[a-z]{2}\\d{2}(?:[ -]?[a-z0-9]){11,30}");
    /** The IBAN length of each country in the ISO 13616 registry. */
    private static final Map<String, Integer> IBAN_LENGTHS = Arrays.stream(("AD24 AE23 AL28 AT20 AZ28 BA20 BE16 "
            + "BG22 BH22 BI27 BR29 BY28 CH21 CR22 CY28 CZ24 DE22 DJ27 DK18 DO28 EE20 EG29 ES24 FI18 FK18 FO18 FR27 GB22 "
            + "GE22 GI23 GL18 GR27 GT28 HN28 HR21 HU28 IE22 IL23 IQ23 IS26 IT27 JO30 KW30 KZ20 LB28 LC32 LI21 LT20 LU20 "
            + "LV21 LY25 MC27 MD24 ME22 MK19 MN20 MR27 MT31 MU30 NI28 NL18 NO15 OM23 PK24 PL28 PS29 PT25 QA29 RO24 RS22 "
            + "RU33 SA24 SC31 SD18 SE24 SI19 SK24 SM27 SO23 ST25 SV28 TL23 TN24 TR26 UA29 VA22 VG24 XK20 YE30")
            .split(" "))
            .collect(Collectors.toUnmodifiableMap(entry -> entry.substring(0, 2),
                    entry -> Integer.parseInt(entry.substring(2))));

    private static final Pattern ETHEREUM = Pattern.compile("(?<!\\w)0x[0-9a-fA-F]{40}(?!\\w)");
    private static final Pattern BECH32 = Pattern.compile("(?i)(?<!\\w)(?:bc|ltc|tb)1[02-9ac-hj-np-z]{11,71}(?!\\w)");
    private static final String BECH32_CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l";
    private static final int[] BECH32_GENERATOR = {0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3};
    private static final Set<Integer> BECH32_CONSTANTS = Set.of(1, 0x2bc830a3);
    private static final Pattern BASE58 = Pattern.compile("(?<!\\w)[13LM][1-9A-HJ-NP-Za-km-z]{25,34}(?!\\w)");
    private static final String BASE58_ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";
    /** Version bytes: Bitcoin pay-to-key and pay-to-script, Litecoin pay-to-key and pay-to-script. */
    private static final Set<Integer> BASE58_VERSIONS = Set.of(0x00, 0x05, 0x30, 0x32);

    private static final Pattern ROUTING_NUMBER = Pattern.compile(
            "(?i)\\b(?:routing|aba|rtn|transit)\\b[^0-9\\n]{0,25}(\\d{9})(?!\\d)");
    private static final int[] ROUTING_WEIGHTS = {3, 7, 1};
    private static final Pattern SORT_CODE = Pattern.compile(
            "(?i)\\bsort[ -]?code\\b[\\s:#.-]{0,4}\\d{2}[- ]?\\d{2}[- ]?\\d{2}(?!\\d)");
    private static final Pattern BANK_ACCOUNT = Pattern.compile("(?i)\\b(?:(?:bank|checking|savings|current) account"
            + "|bban|a/c)\\b" + labelSuffix() + "([0-9][0-9 -]{4,30}[0-9])(?![\\d-])");

    private static final Pattern SSN = Pattern.compile(
            "(?<![\\d-])(?!000|666|9\\d\\d)\\d{3}([- ])(?!00)\\d{2}\\1(?!0000)\\d{4}(?![\\d-])");
    private static final Pattern NATIONAL_INSURANCE = Pattern.compile(
            "\\b[A-CEGHJ-PR-TW-Z][A-CEGHJ-NPR-TW-Z] ?\\d{2} ?\\d{2} ?\\d{2} ?[A-D]\\b");
    private static final Pattern LABELLED_SSN = Pattern.compile("(?i)\\b(?:ssn|social security(?: number| no\\.?)?"
            + "|social (?:number|no\\.?)|my social)\\b[\\s:#.]{0,6}(\\d[\\d .-]{7,12}\\d)");
    /** The value's first word, then words that start with a digit: "passport expires 2026" has no number. */
    private static final Pattern LABELLED_ID = Pattern.compile("(?i)\\b(?:passport|driver['’]?s? licen[cs]e"
            + "|driving licen[cs]e|national id(?:entity)?(?: card)?|id card|identity card|national insurance)\\b"
            + labelSuffix() + "([a-z0-9][a-z0-9-]*+(?: [0-9][a-z0-9-]*+)*+)");

    private static final Pattern UK_PLATE = Pattern.compile("\\b[A-Z]{2}\\d{2} ?[A-Z]{3}\\b");
    private static final Pattern LABELLED_PLATE = Pattern.compile("(?i)\\b(?:licen[cs]e plate(?: number| no\\.?)?"
            + "|number plate|plate (?:number|no\\.?)|registration mark|vrm)\\b\\s*+[:#]?\\s*+"
            + "([a-z0-9][a-z0-9 .-]{2,9}[a-z0-9])");

    private static final Map<String, Predicate<String>> DETECTORS = Map.of(
            "EMAIL_ADDRESS", PiiPatterns::email,
            "URL", URL.asPredicate(),
            "IP_ADDRESS", PiiPatterns::ipAddress,
            "IBAN_CODE", PiiPatterns::iban,
            "BANK_ACCOUNT", PiiPatterns::bankAccount,
            "GOVERNMENT_ID", PiiPatterns::governmentId,
            "CRYPTO", PiiPatterns::crypto,
            "NRP", PiiPatterns::plate);

    private PiiPatterns() {
    }

    /** The classes, of those given, with a value in the text certain enough to fail the check on. */
    static List<String> find(@NonNull String text, @NonNull List<String> entities) {
        return entities.stream()
                .filter(entity -> DETECTORS.getOrDefault(entity, any -> false).test(text))
                .toList();
    }

    /** What may sit between a label and its value: "no.", "number" or "#", and a colon. */
    private static String labelSuffix() {
        return "(?:\\s*+(?:no\\.?|number|num|#))?\\s*+[:#]?\\s*+";
    }

    /** Whether a match passes the check; a match that fails it is retried from its next character. */
    private static boolean found(Pattern pattern, String text, Predicate<Matcher> valid) {
        var matcher = pattern.matcher(text);
        for (int from = 0; from < text.length() && matcher.find(from); from = matcher.start() + 1) {
            if (valid.test(matcher)) {
                return true;
            }
        }
        return false;
    }

    private static boolean email(String text) {
        return found(EMAIL, text, matcher -> {
            var domain = matcher.group(1);
            return TOP_LEVEL_DOMAIN.matcher(domain.substring(domain.lastIndexOf('.') + 1)).matches();
        });
    }

    private static boolean ipAddress(String text) {
        return found(IPV4, text, matcher -> !VERSION_BEFORE.matcher(text)
                .region(Math.max(0, matcher.start() - VERSION_LOOKBACK), matcher.start())
                .useTransparentBounds(true)
                .find())
                || found(IPV6, text, matcher -> {
                    var address = matcher.group(1);
                    return address.chars().anyMatch(c -> Character.digit(c, 16) >= 0)
                            && InetAddresses.isInetAddress(address);
                });
    }

    private static boolean iban(String text) {
        return found(IBAN, text, matcher -> isIban(text, matcher.start(), matcher.end()));
    }

    /** The IBAN as long as its country's, ending where the characters end, with a valid mod-97 check. */
    private static boolean isIban(String text, int start, int end) {
        var length = IBAN_LENGTHS.get(text.substring(start, start + 2).toUpperCase(Locale.ROOT));
        if (length == null) {
            return false;
        }
        var iban = new StringBuilder(length);
        int index = start;
        for (; index < end && iban.length() < length; index++) {
            char c = text.charAt(index);
            if (c != ' ' && c != '-') {
                iban.append(Character.toUpperCase(c));
            }
        }
        if (iban.length() < length || (index < text.length() && Character.isLetterOrDigit(text.charAt(index)))) {
            return false;
        }
        int remainder = 0;
        for (int i = 0; i < length; i++) {
            // The country and check digits go last; a letter counts as two digits, A = 10.
            int value = Character.digit(iban.charAt((i + 4) % length), 36);
            remainder = ((value < 10 ? remainder * 10 : remainder * 100) + value) % 97;
        }
        return remainder == 1;
    }

    private static boolean crypto(String text) {
        return ETHEREUM.matcher(text).find()
                || found(BECH32, text, matcher -> isBech32(matcher.group()))
                || found(BASE58, text, matcher -> isBase58Address(matcher.group()));
    }

    private static boolean isBech32(String address) {
        var lower = address.toLowerCase(Locale.ROOT);
        int separator = lower.lastIndexOf('1');
        var prefix = lower.substring(0, separator);
        var values = new int[2 * prefix.length() + 1 + lower.length() - separator - 1];
        int next = 0;
        for (char c : prefix.toCharArray()) {
            values[next++] = c >> 5;
        }
        values[next++] = 0;
        for (char c : prefix.toCharArray()) {
            values[next++] = c & 31;
        }
        for (char c : lower.substring(separator + 1).toCharArray()) {
            values[next++] = BECH32_CHARSET.indexOf(c);
        }
        int checksum = 1;
        for (int value : values) {
            int top = checksum >>> 25;
            checksum = ((checksum & 0x1ffffff) << 5) ^ value;
            for (int i = 0; i < BECH32_GENERATOR.length; i++) {
                if (((top >> i) & 1) == 1) {
                    checksum ^= BECH32_GENERATOR[i];
                }
            }
        }
        return BECH32_CONSTANTS.contains(checksum);
    }

    /** A version byte, a 20-byte hash and the first 4 bytes of the double SHA-256 of both. */
    private static boolean isBase58Address(String address) {
        var number = BigInteger.ZERO;
        for (char c : address.toCharArray()) {
            number = number.multiply(BigInteger.valueOf(58)).add(BigInteger.valueOf(BASE58_ALPHABET.indexOf(c)));
        }
        byte[] bytes = number.toByteArray();
        int sign = bytes[0] == 0 ? 1 : 0;
        int zeros = 0;
        while (zeros < address.length() && address.charAt(zeros) == '1') {
            zeros++;
        }
        if (zeros + bytes.length - sign != 25) {
            return false;
        }
        var decoded = new byte[25];
        System.arraycopy(bytes, sign, decoded, zeros, bytes.length - sign);
        byte[] checksum = Hashing.sha256().hashBytes(Hashing.sha256().hashBytes(decoded, 0, 21).asBytes()).asBytes();
        return Arrays.equals(checksum, 0, 4, decoded, 21, 25) && BASE58_VERSIONS.contains(decoded[0] & 0xff);
    }

    private static boolean bankAccount(String text) {
        return iban(text)
                || found(ROUTING_NUMBER, text, matcher -> isRoutingNumber(matcher.group(1)))
                || SORT_CODE.matcher(text).find()
                || found(BANK_ACCOUNT, text, matcher -> digits(matcher.group(1)) >= 6);
    }

    /** The ABA checksum: digits weighted 3, 7, 1 sum to a multiple of 10. */
    private static boolean isRoutingNumber(String number) {
        int sum = 0;
        for (int i = 0; i < number.length(); i++) {
            sum += (number.charAt(i) - '0') * ROUTING_WEIGHTS[i % 3];
        }
        return sum % 10 == 0;
    }

    private static boolean governmentId(String text) {
        return SSN.matcher(text).find()
                || NATIONAL_INSURANCE.matcher(text).find()
                || found(LABELLED_SSN, text, matcher -> digits(matcher.group(1)) >= 9)
                || found(LABELLED_ID, text, matcher -> {
                    var value = matcher.group(1);
                    int space = value.indexOf(' ');
                    var first = space < 0 ? value : value.substring(0, space);
                    return (first.length() <= 2 || digits(first) > 0) && digits(value) >= 4;
                });
    }

    private static boolean plate(String text) {
        return UK_PLATE.matcher(text).find()
                || found(LABELLED_PLATE, text, matcher -> {
                    var value = matcher.group(1);
                    return digits(value) > 0 && value.chars().anyMatch(Character::isLetter);
                });
    }

    private static int digits(String value) {
        return (int) value.chars().filter(c -> c >= '0' && c <= '9').count();
    }
}
