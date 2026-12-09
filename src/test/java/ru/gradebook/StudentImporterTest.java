package ru.gradebook;

import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudentImporterTest {
    @TempDir Path temp;
    private Path database;

    @BeforeEach
    void setPath() {
        database = temp.resolve("test.db");
    }

    @Test
    void importsNamesAndPreservesProvidedNumbers() throws Exception {
        try (Database db = new Database(database)) {
            var result = new StudentImporter(db).importList(" ИБ-2514 ",
                "001\tИванов Иван Иванович\r\nПетрова   Анна Олеговна\r\n");
            assertEquals(2, result.added());
            assertTrue(result.errors().isEmpty());
            assertEquals(List.of("ИБ-2514"), new GradebookRepository(db).groups());
        }
        try (Database db = new Database(database)) {
            var students = db.query("SELECT id, name FROM students ORDER BY name",
                row -> List.of(StudentImporter.recordNumber(row.getString(1)), row.getString(2)));
            assertEquals(List.of(List.of("001", "Иванов Иван Иванович"), List.of("—", "Петрова Анна Олеговна")), students);
        }
    }

    @Test
    void skipsDuplicatesAndAllowsSameNameInAnotherGroup() throws Exception {
        try (Database db = new Database(database)) {
            var importer = new StudentImporter(db);
            assertEquals(2, importer.importList("ИБ-11", "001\tСтудент Первый\nСтудент Второй").added());
            var repeated = importer.importList("ИБ-11", "Студент Второй\nСтудент Первый\n001\tДругое ФИО");
            assertEquals(0, repeated.added());
            assertEquals(3, repeated.duplicates());
            assertEquals(1, importer.importList("ИБ-12", "Студент Второй").added());
            assertEquals(1, importer.importList("ИБ-13", "001\tПовтор номера").duplicates());
            assertEquals(List.of("ИБ-11", "ИБ-12"), new GradebookRepository(db).groups());
        }
    }

    @Test
    void reportsLineErrorsAndStillImportsValidRows() throws Exception {
        try (Database db = new Database(database)) {
            var result = new StudentImporter(db).importList("ИБ-11",
                "001\t\n002\tлишняя\tколонка\nХорошая Строка\n");
            assertEquals(1, result.added());
            assertEquals(2, result.errors().size());
            assertTrue(result.errors().get(0).startsWith("Строка 1 "));
            assertTrue(result.errors().get(1).startsWith("Строка 2 "));
        }
    }

    @Test
    void rejectsBlankGroupAndBlankList() throws Exception {
        try (Database db = new Database(database)) {
            var importer = new StudentImporter(db);
            assertThrows(IllegalArgumentException.class, () -> importer.importList("", "Студент Первый"));
            assertThrows(IllegalArgumentException.class, () -> importer.importList("ИБ-11", "\r\n "));
            assertTrue(new GradebookRepository(db).groups().isEmpty());
        }
    }

    @Test
    void loadsUtf8TxtWithBomAndKeepsTheGroupFromTheForm() throws Exception {
        Path file = temp.resolve("students.TXT");
        Files.writeString(file, "\uFEFF007\tИванов Иван\r\nПетрова Анна\r\n");
        var contents = StudentImporter.readFile(file);
        assertEquals(StudentImporter.Format.TEXT, contents.format());
        try (Database db = new Database(database)) {
            var result = new StudentImporter(db).importList("Тестовая", contents.text(), contents.format());
            assertEquals(2, result.added());
            assertTrue(result.errors().isEmpty());
            assertEquals(List.of("007"), db.query("SELECT id FROM students WHERE name = ? AND grp = ?",
                row -> row.getString(1), "Иванов Иван", "Тестовая"));
        }
    }

    @Test
    void importsSemicolonCsvWithHeadersGroupsQuotesAndRowErrors() throws Exception {
        Path file = temp.resolve("students.csv");
        Files.writeString(file, "\uFEFFstudent_id;full_name;group\r\n"
            + "001;\"Иванов; Иван\";Первая\r\n"
            + "002;;Вторая\r\n"
            + "003;\"Петрова \"\"Анна\"\"\";Вторая\r\n");
        var contents = StudentImporter.readFile(file);
        assertEquals(StudentImporter.Format.CSV, contents.format());
        try (Database db = new Database(database)) {
            var importer = new StudentImporter(db);
            var result = importer.importList("", contents.text(), contents.format());
            assertEquals(2, result.added());
            assertEquals(1, result.errors().size());
            assertTrue(result.errors().get(0).startsWith("Строка 3 "));
            assertEquals(List.of("Вторая", "Первая"), new GradebookRepository(db).groups());
            assertEquals(List.of("Иванов; Иван", "Петрова \"Анна\""),
                db.query("SELECT name FROM students ORDER BY id", row -> row.getString(1)));
            assertEquals(2, importer.importList("", contents.text(), contents.format()).duplicates());
        }
    }

    @Test
    void importsCommaCsvWithoutHeaderAndReportsMissingGroup() throws Exception {
        Path file = temp.resolve("students.csv");
        Files.writeString(file, "008,\"Иванов, Иван\"\n");
        var contents = StudentImporter.readFile(file);
        try (Database db = new Database(database)) {
            var importer = new StudentImporter(db);
            assertEquals(0, importer.importList("", contents.text(), contents.format()).added());
            assertTrue(new GradebookRepository(db).groups().isEmpty());
            assertEquals(1, importer.importList("Тестовая", contents.text(), contents.format()).added());
            assertEquals(List.of("Иванов, Иван"), db.query("SELECT name FROM students", row -> row.getString(1)));
        }
    }

    @Test
    void rejectsRowsWithADifferentCsvShapeInsteadOfImportingThemAsNames() throws Exception {
        try (Database db = new Database(database)) {
            var importer = new StudentImporter(db);
            String text = """
                student_id;full_name;group
                001;Иванов Иван;Первая
                002,Петрова Анна,Вторая
                003;Соколова Дарья;
                """;
            var result = importer.importList("Из формы", text, StudentImporter.Format.CSV);
            assertEquals(2, result.added());
            assertEquals(1, result.errors().size());
            assertTrue(result.errors().get(0).startsWith("Строка 3 "));
            assertEquals(List.of("Из формы", "Первая"), new GradebookRepository(db).groups());
        }
    }

    @Test
    void rejectsUnsupportedEmptyAndUnreadableFiles() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> StudentImporter.readFile(temp.resolve("list.xlsx")));
        Path file = temp.resolve("students.txt");
        Files.writeString(file, "\uFEFF \n");
        assertThrows(IllegalArgumentException.class, () -> StudentImporter.readFile(file));
        Files.write(file, new byte[] {(byte) 0xC0});
        assertThrows(CharacterCodingException.class, () -> StudentImporter.readFile(file));
    }

    @Test
    void rollsBackWhenDatabaseRejectsARow() throws Exception {
        try (Database db = new Database(database)) {
            db.update("""
                CREATE TRIGGER reject_test_student BEFORE INSERT ON students
                WHEN NEW.id = '002' BEGIN SELECT RAISE(ABORT, 'test rejection'); END
                """);
            var importer = new StudentImporter(db);
            String text = "001\tИванов Иван\n002\tПетров Пётр";
            assertThrows(SQLException.class, () -> importer.importList("ИБ-11", text));
            assertTrue(new GradebookRepository(db).groups().isEmpty());
            db.update("DROP TRIGGER reject_test_student");
            assertEquals(2, importer.importList("ИБ-11", text).added());
        }
    }

    @Test
    void keepsPreviouslyStoredNumbersAndMarks() throws Exception {
        try (Database db = new Database(database)) {
            db.update("INSERT INTO groups VALUES ('ИБ-11')");
            db.update("INSERT INTO students VALUES ('001', 'Иванов Иван', 'ИБ-11')");
            var repository = new GradebookRepository(db);
            long subject = repository.addSubject("ИБ-11", "Java");
            var journal = GradebookRepository.Journal.ATTENDANCE;
            long lesson = repository.addEntry(journal, subject, "Коллекции", LocalDate.of(2026, 12, 8));
            repository.saveMark(journal, lesson, "001", GradebookRepository.Mark.POSITIVE);

            var result = new StudentImporter(db).importList("ИБ-11", "Иванов Иван\nПетров Пётр");
            assertEquals(1, result.added());
            assertEquals(1, result.duplicates());
            var previous = repository.marks(journal, lesson).get(0);
            assertEquals("001", previous.id());
            assertEquals(GradebookRepository.Mark.POSITIVE, previous.mark());
        }
    }
}
