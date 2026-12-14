package com.example.contacts.api.dto;

import com.example.contacts.command.ImportReport;

import java.util.ArrayList;
import java.util.List;

/** Structured import outcome returned by the HTTP import endpoint (dry-run or committed). */
public record ImportResultResponse(boolean dryRun,
                                   int acceptedCount,
                                   int skippedCount,
                                   int duplicateCount,
                                   int withinFileDuplicates,
                                   int againstExistingDuplicates,
                                   List<ContactResponse> acceptedPreview,
                                   List<ImportReport.RowSkip> skippedRows,
                                   List<ImportReport.Duplicate> duplicates) {

    public static ImportResultResponse from(ImportReport report, boolean dryRun) {
        List<ImportReport.Duplicate> duplicates = new ArrayList<>();
        duplicates.addAll(report.getDuplicatesWithinFile());
        duplicates.addAll(report.getDuplicatesAgainstExisting());
        return new ImportResultResponse(
                dryRun,
                report.getAcceptedCount(),
                report.getSkippedCount(),
                report.getDuplicatesCount(),
                report.getDuplicatesWithinFile().size(),
                report.getDuplicatesAgainstExisting().size(),
                report.getAccepted().stream().map(ContactResponse::from).toList(),
                report.getSkippedRows(),
                duplicates);
    }
}
