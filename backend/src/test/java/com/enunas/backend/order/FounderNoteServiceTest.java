package com.enunas.backend.order;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class FounderNoteServiceTest {

    private static final String URL = "https://enunas.com";

    @Test
    void sendTimeIsTheNextBerlinDayAtVaryingUnevenAfternoonMinutes() {
        var berlin = ZoneId.of("Europe/Berlin");
        var random = new Random(1);
        // Early, late, either side of UTC midnight, and across both clock changes.
        for (String paid : List.of("2026-06-10T00:10", "2026-06-10T23:50", "2026-01-15T00:30",
                "2026-03-28T12:00", "2026-10-24T12:00")) {
            var paidAt = LocalDateTime.parse(paid).atZone(berlin);
            Set<LocalTime> times = new HashSet<>();
            for (int i = 0; i < 500; i++) {
                var due = FounderNoteService.sendTimeAfter(paidAt.toInstant(), random)
                        .atZone(ZoneOffset.UTC).withZoneSameInstant(berlin);
                assertThat(due.toLocalDate()).as(paid).isEqualTo(paidAt.toLocalDate().plusDays(1));
                assertThat(due.toLocalTime()).as(paid).isBetween(LocalTime.of(11, 0), LocalTime.of(17, 59));
                assertThat(due.getMinute() % 5).as(paid).isNotZero();
                assertThat(due.getSecond()).isZero();
                times.add(due.toLocalTime());
            }
            assertThat(times).as("not the same time for everyone").hasSizeGreaterThan(100);
        }
    }

    @Test
    void greetsByFirstNameAndNamesTheBrand() {
        String text = FounderNoteService.text(" Lena ", List.of("StreetLabel"), URL);

        assertThat(text).startsWith("Hey Lena,\n\nich wollte mich kurz persönlich bei dir bedanken.")
                .contains("StreetLabel kümmert sich gerade mit viel Sorgfalt um dein Paket.")
                .contains("Kein Corposlop").contains("info@enunas.com").contains("David\nGründer, Enunas")
                .endsWith(URL + "\n").doesNotContain("%s").doesNotContain("–");
    }

    @Test
    void statesTheMissionInCorrectGermanAndClosesWithTheFoundersWords() {
        assertThat(FounderNoteService.text("Lena", List.of("StreetLabel"), URL))
                .contains("hatte ich eine Mission: kreative Marken zu stärken und Menschen dabei zu helfen, Mode zu finden,")
                .contains("\n\nDanke, dass du dabei bist. WE LIIIITTTT :)\n\n");
    }

    @Test
    void namesEveryBrandOfAMultiBrandOrder() {
        assertThat(FounderNoteService.text("Lena", List.of("A", "B", "C"), URL))
                .contains("A, B und C kümmern sich gerade mit viel Sorgfalt um dein Paket.");
    }

    @Test
    void fallsBackToPlainGreetingWithoutName() {
        assertThat(FounderNoteService.text(null, List.of("StreetLabel"), URL)).startsWith("Hey,\n\n");
        assertThat(FounderNoteService.text("  ", List.of("StreetLabel"), URL)).startsWith("Hey,\n\n");
    }
}
