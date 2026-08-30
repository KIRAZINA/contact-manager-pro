package com.example.contacts.command;

import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ImportReportTest {

    @Test
    void summaryShouldFormatAllFourCounts() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("+380671234567")),
                List.of(new Email("ivan@test.com")), null);

        ImportReport report = new ImportReport(
                List.of(c),
                List.of(new ImportReport.RowSkip(3, "bad email")),
                List.of(new ImportReport.Duplicate("email:ivan@test.com", "(earlier row)")),
                List.of(new ImportReport.Duplicate("email:petro@test.com", "abc-123")));

        String summary = report.summary();
        assertTrue(summary.contains("accepted=1"));
        assertTrue(summary.contains("skipped=1"));
        assertTrue(summary.contains("duplicates=2"));
        assertTrue(summary.contains("within-file=1"));
        assertTrue(summary.contains("against-existing=1"));
    }

    @Test
    void gettersShouldReturnCountsAndDefensiveCopies() {
        Contact c = Contact.createNew("Ivan", "Petrenko",
                List.of(new PhoneNumber("+380671234567")),
                List.of(new Email("ivan@test.com")), null);

        ImportReport report = new ImportReport(
                List.of(c), List.of(),
                List.of(new ImportReport.Duplicate("k", "x")),
                List.of());

        assertEquals(1, report.getAcceptedCount());
        assertEquals(0, report.getSkippedCount());
        assertEquals(1, report.getDuplicatesCount());
        assertEquals(2, report.getTotalRowsSeen());
        assertEquals(1, report.getAccepted().size());
        // List.copyOf on the inside, so the returned lists are immutable views.
        assertThrows(UnsupportedOperationException.class,
                () -> report.getAccepted().clear());
    }
}
