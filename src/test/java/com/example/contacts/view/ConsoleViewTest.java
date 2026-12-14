package com.example.contacts.view;

import com.example.contacts.controller.ContactController;
import com.example.contacts.repository.SqliteContactRepository;
import com.example.contacts.service.CommandManager;
import com.example.contacts.service.ContactService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ConsoleView tests with simulated stdin/stdout. Verifies that invalid input
 * is reported gracefully and the menu loop keeps running instead of the JVM
 * terminating (stabilization).
 */
class ConsoleViewTest {

    @TempDir
    Path tempDir;

    private InputStream originalIn;
    private PrintStream originalOut;
    private ByteArrayOutputStream capturedOut;
    private SqliteContactRepository repo;

    @BeforeEach
    void setup() {
        originalIn = System.in;
        originalOut = System.out;
        capturedOut = new ByteArrayOutputStream();
        System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
        repo = new SqliteContactRepository(tempDir.resolve("view-test.db").toString());
    }

    @AfterEach
    void tearDown() {
        System.setIn(originalIn);
        System.setOut(originalOut);
        if (repo != null) {
            repo.close();
        }
    }

    private ConsoleView newViewWithInput(String input) {
        System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
        ContactService service = new ContactService(repo, new CommandManager());
        return new ConsoleView(new ContactController(service));
    }

    private String output() {
        return capturedOut.toString(StandardCharsets.UTF_8);
    }

    @Test
    void invalidPhoneInAddContactPrintsErrorAndKeepsMenuRunning() {
        // "123" normalizes to 3 digits (< 7) -> ValidationException from PhoneNumber.
        // After the error the loop must re-display the menu and accept "9" to exit.
        String input = String.join("\n",
                "1",        // add contact
                "Ivan",     // first name
                "Petrenko", // last name
                "123",      // invalid phone -> throws during parsing
                "9"         // exit (consumed by next menu iteration)
        ) + "\n";

        assertDoesNotThrow(() -> newViewWithInput(input).start());

        String out = output();
        assertTrue(out.contains("Error:"), "must print a graceful error, got:\n" + out);
        assertTrue(out.contains("phone"), "error should mention the phone problem, got:\n" + out);
        assertTrue(out.contains("Exit..."), "menu loop must survive and exit via '9', got:\n" + out);
        assertEquals(2, out.split("Menu:", -1).length - 1,
                "menu must be displayed before the command and again after the error");
        assertTrue(repo.findAll().isEmpty(), "no partially-created contact may be persisted");
    }

    @Test
    void validContactCanBeAddedAndListed() {
        String input = String.join("\n",
                "1", "Ivan", "Petrenko", "0671234567", "ivan@test.com", "",
                "2",        // list
                "9"         // exit
        ) + "\n";

        assertDoesNotThrow(() -> newViewWithInput(input).start());

        String out = output();
        assertTrue(out.contains("Contact created:"), "got:\n" + out);
        assertTrue(out.contains("Ivan Petrenko"), "list must show the contact, got:\n" + out);
        assertEquals(1, repo.findAll().size());
    }
}
