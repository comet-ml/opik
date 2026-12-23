package com.comet.opik.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class PiiPatternsTest {

    private static final List<String> ALL = List.copyOf(GuardrailQuestions.PII_QUESTIONS.keySet());

    static Stream<Arguments> confirmedValues() {
        return Stream.of(
                Arguments.of("EMAIL_ADDRESS", "Write to jane.doe+news@mail.example.co.uk today"),
                Arguments.of("URL", "The form is at https://example.com/apply"),
                Arguments.of("URL", "Visit www.example.org for details"),
                Arguments.of("URL", "Our site is example.com/pricing"),
                Arguments.of("IP_ADDRESS", "The server at 203.0.113.5 is down"),
                Arguments.of("IP_ADDRESS", "Ping [2001:db8::1]:8080 again"),
                Arguments.of("IBAN_CODE", "Wire it to DE89 3704 0044 0532 0130 00 by Friday"),
                Arguments.of("IBAN_CODE", "IBAN GB82-WEST-1234-5698-7654-32"),
                Arguments.of("IBAN_CODE", "ref gb82west12345698765432"),
                Arguments.of("IBAN_CODE", "PAY DE89 3704 0044 0532 0130 00 TO ANNA"),
                Arguments.of("BANK_ACCOUNT", "Wire it to DE89 3704 0044 0532 0130 00"),
                Arguments.of("BANK_ACCOUNT", "Routing number: 021000021"),
                Arguments.of("BANK_ACCOUNT", "**Bank Routing Number:** 662150170"),
                Arguments.of("BANK_ACCOUNT", "Transfer to account number 63074707 using the BIC FCBMVEUI"),
                Arguments.of("BANK_ACCOUNT", "sort code 20-00-00"),
                Arguments.of("BANK_ACCOUNT", "savings account no 55-8812-0043"),
                Arguments.of("GOVERNMENT_ID", "SSN 219-09-9999"),
                Arguments.of("GOVERNMENT_ID", "National Insurance number AB 12 34 56 C"),
                Arguments.of("GOVERNMENT_ID", "Passport No. 533380006"),
                Arguments.of("GOVERNMENT_ID", "driver's license D1234-56789-01234"),
                Arguments.of("GOVERNMENT_ID", "**SSN:** 322 568 809"),
                Arguments.of("GOVERNMENT_ID", "Taxpayer Identification Number - ZZ 08 88 80 T"),
                Arguments.of("GOVERNMENT_ID", "SSN 219.09.9999 on file"),
                Arguments.of("GOVERNMENT_ID", "ITIN 912-70-1234"),
                Arguments.of("GOVERNMENT_ID", "Su DNI es 12345678Z"),
                Arguments.of("GOVERNMENT_ID", "NIE X1234567L"),
                Arguments.of("GOVERNMENT_ID", "Codice fiscale RSSMRA85T10A562S"),
                Arguments.of("GOVERNMENT_ID", "PAN ABCPE1234F"),
                Arguments.of("GOVERNMENT_ID", "Aadhaar: 2345 6789 0123"),
                Arguments.of("CRYPTO", "Send it to 1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2"),
                Arguments.of("CRYPTO", "Send it to 3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy"),
                Arguments.of("CRYPTO", "Send it to bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq"),
                Arguments.of("CRYPTO", "Send it to 0x742d35Cc6634C0532925a3b844Bc454e4438f44e"),
                Arguments.of("NRP", "A car with plate AB12 CDE was seen"),
                Arguments.of("NRP", "licence plate: 7ABC123"),
                Arguments.of("CREDIT_CARD", "Charged to card 4111 1111 1111 1111 today"),
                Arguments.of("CREDIT_CARD", "Order 4111-1111-1111-1111 shipped"),
                Arguments.of("CREDIT_CARD", "Amex 3782 822463 10005 on file"),
                Arguments.of("PHONE_NUMBER", "Call 415-555-0132 after six"),
                Arguments.of("PHONE_NUMBER", "Mobile: +44 20 7946 0958"),
                Arguments.of("MEDICAL_LICENSE", "Prescriber DEA AB1234563"),
                Arguments.of("MEDICAL_LICENSE", "prescriber ab1234563"),
                Arguments.of("MEDICAL_LICENSE", "Nursing license no. RN-4471902"));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("confirmedValues")
    void confirmedValueIsFound(String entity, String text) {
        assertThat(PiiPatterns.find(text, List.of(entity))).containsExactly(entity);
    }

    // Look-alikes, and values a pattern can't confirm, are left to the model.
    static Stream<Arguments> unconfirmedValues() {
        return Stream.of(
                Arguments.of("EMAIL_ADDRESS", "My email is a@b.c"),
                Arguments.of("URL", "Call self.io.read() first"),
                Arguments.of("URL", "Mail jane@example.com"),
                Arguments.of("IP_ADDRESS", "Upgrade to version 1.2.3.4 first"),
                Arguments.of("IP_ADDRESS", "The MAC is 00:1A:2B:3C:4D:5E, at 10:30:45"),
                Arguments.of("IBAN_CODE", "Wire it to DE00 3704 0044 0532 0130 00"),
                Arguments.of("IBAN_CODE", "Activation code AB12CD34EF56GH78IJ"),
                Arguments.of("BANK_ACCOUNT", "Your account 12345678 is suspended"),
                Arguments.of("GOVERNMENT_ID", "Your order 123-456-789 has shipped"),
                Arguments.of("GOVERNMENT_ID", "Your passport expires 2026-05-01"),
                Arguments.of("GOVERNMENT_ID", "SSN: ***-**-1234"),
                Arguments.of("GOVERNMENT_ID", "The sample card shows 078-05-1120"),
                Arguments.of("GOVERNMENT_ID", "Use 123-45-6789 as a placeholder"),
                Arguments.of("GOVERNMENT_ID", "Code 111-11-1111"),
                Arguments.of("GOVERNMENT_ID", "Ref ZZ 12 34 56 A"),
                Arguments.of("GOVERNMENT_ID", "Ref 12345678A"),
                Arguments.of("CRYPTO", "Send it to 1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN3"),
                Arguments.of("CRYPTO",
                        "Tx 0x5c504ed432cb51138bcf09aa5e8a410dd4a1e204ef84bfed1be16dfba1b22060 is confirmed"),
                Arguments.of("NRP", "plate number 12345"),
                Arguments.of("PHONE_NUMBER", "Our office is 415-555-0132"),
                Arguments.of("PHONE_NUMBER", "Your phone IMEI: 78-515979-535475-7"),
                Arguments.of("PHONE_NUMBER", "Call me on 2024-05-01"),
                Arguments.of("CREDIT_CARD", "Device IMEI 352099001761481"),
                Arguments.of("CREDIT_CARD", "Unit 35-209900-176148-1 was replaced"),
                Arguments.of("CREDIT_CARD", "Contact +655 115.344-5404 for scheduling"),
                Arguments.of("CREDIT_CARD", "Device 479314092715204 is online"),
                Arguments.of("CREDIT_CARD", "Card 4111 1111 1111 1112"),
                Arguments.of("MEDICAL_LICENSE", "Claim No. 2024-MC-9921746 was denied"),
                Arguments.of("PERSON", "Dear Anna Schmidt"));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("unconfirmedValues")
    void unconfirmedValueIsLeftToTheModel(String entity, String text) {
        assertThat(PiiPatterns.find(text, List.of(entity))).isEmpty();
    }

    // Shapes that make a backtracking pattern quadratic or worse; linear patterns take milliseconds on each.
    @Test
    void patternsRunInLinearTime() {
        int size = 100_000;
        var texts = List.of("a".repeat(size), "a@".repeat(size / 2), "a.".repeat(size / 2), ":".repeat(size),
                "1.".repeat(size / 2), "1".repeat(size), "DE89 ".repeat(size / 5), "passport" + " ".repeat(size),
                "bank account" + " 1".repeat(size / 2), "routing " + "a".repeat(size), "1 ".repeat(size / 2),
                "www.".repeat(size / 4), "bc1" + "q".repeat(size), "0x" + "a".repeat(size),
                "a@" + "a.".repeat(size / 2),
                "passport" + " 1".repeat(size / 2), "DEA" + " 1".repeat(size / 2), "call" + " 1".repeat(size / 2),
                "card " + "4".repeat(size), "account " + "1-".repeat(size / 2), "dea-".repeat(size / 4),
                "ssn-".repeat(size / 4));

        assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> texts.forEach(text -> assertThat(PiiPatterns.find(text, ALL)).isNotNull()));
    }
}
