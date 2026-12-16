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

    /** What may sit between a label and its value: "no.", "number" or "#", then a colon, a dash, brackets, "**". */
    private static final String LABEL_SUFFIX = "(?:[\\s*]*+(?:no\\.?|number|num|#))?[\\s:#*().\\-–]*+";

    /**
     * A labelled value: its first word, then up to six words that start with a digit. Each word is at most 24
     * characters, so a label whose value fails its check costs a bounded scan: unbounded, "dea-dea-dea-…" rescans the
     * rest of the text from every label and goes quadratic.
     */
    private static String labelledValue(String wordCharacters) {
        var rest = "[%1$s]{0,23}+(?![%1$s])".formatted(wordCharacters);
        return "([a-z0-9]" + rest + "(?: [0-9]" + rest + "){0,6}+)";
    }

    // Domains are matched as one flat run and split in code: Java's regex engine recurses once per repetition of a
    // group, so a repeated "(\.label)" overflows the stack on a long dotted run.
    private static final Pattern EMAIL = Pattern.compile("(?<![\\w.%+-])[\\w.%+-]++@([A-Za-z0-9.-]++)");
    private static final Pattern TOP_LEVEL_DOMAIN = Pattern.compile("[A-Za-z]{2,24}");
    private static final Pattern URL_WITH_SCHEME = Pattern.compile(
            "(?i)\\b(?:https?|ftp)://[a-z0-9\\[]|(?<![\\w.@-])www\\.[a-z0-9-]++\\.[a-z]");
    private static final Pattern DOMAIN = Pattern.compile("(?i)(?<![\\w.@/-])[a-z0-9-]++\\.[a-z0-9.-]++(?![\\w@])");
    /** Endings that code and prose rarely produce: an attribute such as {@code self.io} is not a link. */
    private static final Set<String> DOMAIN_ENDINGS = Set.of("com", "org", "net", "edu", "gov", "info", "biz");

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

    /**
     * By shape alone, without the EIP-55 mixed-case checksum: "0x" and exactly 40 hex digits is specific enough, and a
     * mistyped address is still a wallet address. Single-case addresses, the common form, carry no checksum anyway.
     */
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
            "(?i)\\b(?:routing|aba|rtn)\\b[^0-9\\n]{0,25}\\d{9}(?!\\d)");
    private static final Pattern SORT_CODE = Pattern.compile(
            "(?i)\\bsort[ -]?code\\b[\\s:#.*-]{0,6}\\d{2}[- ]?\\d{2}[- ]?\\d{2}(?!\\d)");
    private static final Pattern BANK_ACCOUNT = Pattern.compile("(?i)\\b(?:(?:bank|checking|savings|current) account"
            + "|bban|a/c)\\b" + LABEL_SUFFIX + "([0-9][0-9 -]{4,30}[0-9])(?![\\d-])");
    /** An account number is a bank account's when a bank word is near it; alone it may be any customer account. */
    private static final Pattern ACCOUNT = Pattern.compile("(?i)\\b(?:account|acct)\\b" + LABEL_SUFFIX
            + "([0-9][0-9 -]{4,20}[0-9])(?![\\d-])");
    private static final Pattern BANK_WORD = Pattern.compile(
            "(?i)\\b(?:bank|banking|iban|swift|bic|sort code|routing|wire|transfer|deposit)\\b");
    private static final int BANK_WORD_DISTANCE = 60;

    // The shapes and checks below follow Presidio's recognizers (US SSN and ITIN, UK NINO, Spanish NIF and NIE,
    // Italian fiscal code, Indian PAN); its bare-digit ones (passport, licence, Aadhaar) fire on any number and are
    // left to the labels.
    private static final Pattern SSN = Pattern.compile(
            "(?<![\\d.-])(\\d{3})([- .])(\\d{2})\\2(\\d{4})(?![\\d-]|\\.\\d)");
    /** Numbers that are not issued, or are published as samples. */
    private static final List<String> SSN_NOT_ISSUED = List.of("000", "666", "9", "123456789", "98765432",
            "078051120");
    private static final Pattern ITIN = Pattern.compile(
            "(?<![\\d.-])9\\d{2}([- ])(?:5\\d|6[0-5]|7\\d|8[0-8]|9[0-24-9])\\1\\d{4}(?![\\d-])");
    private static final Pattern NATIONAL_INSURANCE = Pattern.compile(
            "\\b(?!BG|GB|NK|KN|NT|TN|ZZ)[A-CEGHJ-PR-TW-Z][A-CEGHJ-NPR-TW-Z] ?\\d{2} ?\\d{2} ?\\d{2} ?[A-D]\\b");
    private static final Pattern SPANISH_NIF = Pattern.compile("(?<![\\w-])(\\d{7,8})-?([A-Z])(?![\\w-])");
    private static final Pattern SPANISH_NIE = Pattern.compile("(?<![\\w-])([XYZ])-?(\\d{7})-?([A-Z])(?![\\w-])");
    private static final String SPANISH_CHECK_LETTERS = "TRWAGMYFPDXBNJZSQVHLCKE";
    private static final Pattern ITALIAN_FISCAL_CODE = Pattern.compile("(?i)(?<![\\w-])[A-Z]{6}[0-9LMNP-V]{2}"
            + "[A-EHLMPR-T][0-9LMNP-V]{2}[A-Z][0-9LMNP-V]{3}[A-Z](?![\\w-])");
    /** The fiscal code's check character: what each character at an odd position counts, 0-9 then A-Z. */
    private static final int[] FISCAL_CODE_ODD = {1, 0, 5, 7, 9, 13, 15, 17, 19, 21, 1, 0, 5, 7, 9, 13, 15, 17, 19,
            21, 2, 4, 18, 20, 11, 3, 6, 8, 12, 14, 16, 10, 22, 25, 24, 23};
    private static final Pattern INDIAN_PAN = Pattern
            .compile("(?<![\\w-])[A-Z]{3}[ABCFGHJLPT][A-Z]\\d{4}[A-Z](?![\\w-])");
    /** The value's first word, then words that start with a digit: "passport expires 2026" has no number. */
    private static final Pattern LABELLED_ID = Pattern.compile("(?i)\\b(?:passport|driver['’]?s? licen[cs]e"
            + "|driving licen[cs]e|national id(?:entity)?(?: card)?|id card|identity card|national insurance"
            + "|ni number|nino|ssn|social security (?:number|no\\.?)|my social(?: security)?|social insurance number"
            + "|taxpayer identification|tax id(?:entification)?|itin|tax file number|tfn|aadhaar|uidai"
            + "|permanent account number|pan (?:card|number|no\\.?)|nric|dni|nie|nif|codice fiscale|pesel"
            + "|documento nacional de identidad)\\b" + LABEL_SUFFIX + labelledValue("a-z0-9.-"));

    /** Not after a "+": "+655 115.344-5404" is an international phone number. */
    private static final Pattern CARD = Pattern.compile("(?<![\\w+-])[2-6](?:[ .-]?\\d){12,18}(?![\\w-])");
    private static final Pattern PHONE = Pattern.compile("(?<![\\w+])\\+?\\(?\\d[\\d ().-]{5,18}\\d(?![\\w])");
    private static final Pattern PHONE_LABEL = Pattern.compile(
            "(?i)\\b(?:phone|tel|telephone|mobile|cell|call|fax|whatsapp|text me|ring)\\b");
    private static final Pattern DATE = Pattern.compile("\\d{1,4}[-/.]\\d{1,2}[-/.]\\d{1,4}");
    /** An IMEI, in its usual grouping or named, is a device number even after "phone". */
    private static final Pattern IMEI = Pattern.compile("(?i)\\bimei\\b|^\\d{2}-\\d{6}-\\d{6}-\\d$");
    private static final int LABEL_DISTANCE = 30;

    /** Not inside a dashed code: "2024-MC-9921746" is a claim number whose tail happens to pass the check digit. */
    private static final Pattern DEA = Pattern
            .compile("(?<![\\w-])(?:[ABCDEFGHJKLMPRSTUX][A-Z9][ -]?\\d{3}[ -]?\\d{4}"
                    + "|(?i:[abcdefghjklmprstux][a-z9]\\d{7}))(?![\\w-])");
    private static final Pattern LABELLED_MEDICAL_LICENSE = Pattern.compile("(?i)\\b(?:dea(?: registration)?"
            + "|medical licen[cs]e|nursing licen[cs]e|rn licen[cs]e|pharmacist licen[cs]e|pharmacy licen[cs]e)\\b"
            + LABEL_SUFFIX + labelledValue("a-z0-9-"));

    private static final Pattern UK_PLATE = Pattern.compile("\\b[A-Z]{2}\\d{2} ?[A-Z]{3}\\b");
    private static final Pattern LABELLED_PLATE = Pattern.compile("(?i)\\b(?:licen[cs]e plate(?: number| no\\.?)?"
            + "|number plate|plate (?:number|no\\.?)|registration mark|vrm)\\b\\s*+[:#]?\\s*+"
            + "([a-z0-9][a-z0-9 .-]{2,9}[a-z0-9])");

    private static final Map<String, Predicate<String>> DETECTORS = Map.ofEntries(
            Map.entry("EMAIL_ADDRESS", PiiPatterns::email),
            Map.entry("URL", PiiPatterns::url),
            Map.entry("IP_ADDRESS", PiiPatterns::ipAddress),
            Map.entry("IBAN_CODE", PiiPatterns::iban),
            Map.entry("BANK_ACCOUNT", PiiPatterns::bankAccount),
            Map.entry("GOVERNMENT_ID", PiiPatterns::governmentId),
            Map.entry("CRYPTO", PiiPatterns::crypto),
            Map.entry("NRP", PiiPatterns::plate),
            Map.entry("CREDIT_CARD", PiiPatterns::card),
            Map.entry("PHONE_NUMBER", PiiPatterns::phone),
            Map.entry("MEDICAL_LICENSE", PiiPatterns::medicalLicense));

    private PiiPatterns() {
    }

    /** The classes, of those given, with a value in the text certain enough to fail the check on. */
    static List<String> find(@NonNull String text, @NonNull List<String> entities) {
        return entities.stream()
                .filter(entity -> DETECTORS.getOrDefault(entity, any -> false).test(text))
                .toList();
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

    /** Whether the pattern occurs within {@code distance} characters before {@code start}. */
    private static boolean before(Pattern pattern, String text, int start, int distance) {
        return pattern.matcher(text).region(Math.max(0, start - distance), start).useTransparentBounds(true).find();
    }

    private static boolean email(String text) {
        return found(EMAIL, text, matcher -> {
            var labels = labels(matcher.group(1));
            return labels.length >= 2 && TOP_LEVEL_DOMAIN.matcher(labels[labels.length - 1]).matches();
        });
    }

    private static boolean url(String text) {
        return URL_WITH_SCHEME.matcher(text).find() || found(DOMAIN, text, matcher -> {
            var labels = labels(matcher.group().toLowerCase(Locale.ROOT));
            int n = labels.length;
            return n >= 2 && (DOMAIN_ENDINGS.contains(labels[n - 1])
                    || (n >= 3 && "uk".equals(labels[n - 1]) && Set.of("co", "org").contains(labels[n - 2])));
        });
    }

    /** A domain's labels, a trailing full stop dropped; none when one is empty, as in "a..b". */
    private static String[] labels(String domain) {
        var labels = (domain.endsWith(".") ? domain.substring(0, domain.length() - 1) : domain).split("\\.", -1);
        return Arrays.stream(labels).anyMatch(String::isEmpty) ? new String[0] : labels;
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
                || ROUTING_NUMBER.matcher(text).find()
                || SORT_CODE.matcher(text).find()
                || found(BANK_ACCOUNT, text, matcher -> digits(matcher.group(1)) >= 6)
                || found(ACCOUNT, text, matcher -> digits(matcher.group(1)) >= 6
                        && BANK_WORD.matcher(text)
                                .region(Math.max(0, matcher.start() - BANK_WORD_DISTANCE),
                                        Math.min(text.length(), matcher.end() + BANK_WORD_DISTANCE))
                                .find());
    }

    private static boolean governmentId(String text) {
        return found(SSN, text, matcher -> isSsn(matcher.group(1) + matcher.group(3) + matcher.group(4)))
                || ITIN.matcher(text).find()
                || NATIONAL_INSURANCE.matcher(text).find()
                || found(SPANISH_NIF, text, matcher -> isSpanishCheckLetter(matcher.group(1), matcher.group(2)))
                || found(SPANISH_NIE, text, matcher -> isSpanishCheckLetter(
                        "XYZ".indexOf(matcher.group(1)) + matcher.group(2), matcher.group(3)))
                || found(ITALIAN_FISCAL_CODE, text, matcher -> isFiscalCode(matcher.group()))
                || INDIAN_PAN.matcher(text).find()
                || found(LABELLED_ID, text, matcher -> isLabelledNumber(matcher.group(1), 6));
    }

    private static boolean isSsn(String digits) {
        return digits.chars().distinct().count() > 1
                && !"00".equals(digits.substring(3, 5))
                && !"0000".equals(digits.substring(5))
                && SSN_NOT_ISSUED.stream().noneMatch(digits::startsWith);
    }

    private static boolean isSpanishCheckLetter(String number, String letter) {
        return SPANISH_CHECK_LETTERS.charAt(Integer.parseInt(number) % 23) == letter.charAt(0);
    }

    /** The 16th character: the odd positions counted by {@link #FISCAL_CODE_ODD}, the even ones by value, mod 26. */
    private static boolean isFiscalCode(String code) {
        var upper = code.toUpperCase(Locale.ROOT);
        int sum = 0;
        for (int i = 0; i < 15; i++) {
            int value = Character.digit(upper.charAt(i), 36);
            sum += i % 2 == 0 ? FISCAL_CODE_ODD[value] : (value < 10 ? value : value - 10);
        }
        return upper.charAt(15) == 'A' + sum % 26;
    }

    /**
     * Its first word holds a digit or is a short prefix such as "AB", and it has enough digits to be a number rather
     * than a masked one ("***-**-1234").
     */
    private static boolean isLabelledNumber(String value, int minDigits) {
        int space = value.indexOf(' ');
        var first = space < 0 ? value : value.substring(0, space);
        return (first.length() <= 2 || digits(first) > 0) && digits(value) >= minDigits;
    }

    /** A Luhn-valid number of a card issuer's length, unless it is an IMEI: those pass Luhn by design. */
    private static boolean card(String text) {
        return found(CARD, text, matcher -> {
            var number = matcher.group().replaceAll("[ .-]", "");
            return isIssuerLength(number) && isLuhn(number) && !IMEI.matcher(matcher.group()).find()
                    && !before(IMEI, text, matcher.start(), LABEL_DISTANCE);
        });
    }

    /**
     * The lengths the issuers use: Visa 13, 16 or 19 digits, Mastercard 16, American Express 15 (34, 37), Diners 14 to
     * 19 (30, 36, 38, 39), Discover, JCB and UnionPay 16 to 19. A 15-digit number is otherwise an IMEI or an ID.
     */
    private static boolean isIssuerLength(String number) {
        int length = number.length();
        return switch (number.charAt(0)) {
            case '4' -> length == 13 || length == 16 || length == 19;
            case '2', '5' -> length == 16;
            case '3' -> switch (number.charAt(1)) {
                case '4', '7' -> length == 15;
                case '5' -> length >= 16;
                case '0', '6', '8', '9' -> length == 14 || length >= 16;
                default -> false;
            };
            case '6' -> length >= 16;
            default -> false;
        };
    }

    private static boolean isLuhn(String number) {
        int sum = 0;
        for (int i = 0; i < number.length(); i++) {
            int digit = number.charAt(number.length() - 1 - i) - '0';
            sum += i % 2 == 1 ? (digit * 2 > 9 ? digit * 2 - 9 : digit * 2) : digit;
        }
        return sum % 10 == 0;
    }

    /** A number of phone length the text labels as a phone, that isn't a date. */
    private static boolean phone(String text) {
        return found(PHONE, text, matcher -> {
            int count = digits(matcher.group());
            return count >= 7 && count <= 15 && !DATE.matcher(matcher.group()).matches()
                    && !IMEI.matcher(matcher.group()).find()
                    && before(PHONE_LABEL, text, matcher.start(), LABEL_DISTANCE)
                    && !before(IMEI, text, matcher.start(), LABEL_DISTANCE);
        });
    }

    private static boolean medicalLicense(String text) {
        return found(DEA, text, matcher -> isDea(matcher.group()))
                || found(LABELLED_MEDICAL_LICENSE, text, matcher -> isLabelledNumber(matcher.group(1), 4));
    }

    /** The DEA check digit: the 1st, 3rd and 5th digits plus twice the 2nd, 4th and 6th, mod 10. */
    private static boolean isDea(String number) {
        var d = number.replaceAll("\\D", "");
        int sum = (d.charAt(0) - '0') + (d.charAt(2) - '0') + (d.charAt(4) - '0')
                + 2 * ((d.charAt(1) - '0') + (d.charAt(3) - '0') + (d.charAt(5) - '0'));
        return sum % 10 == d.charAt(6) - '0';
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
