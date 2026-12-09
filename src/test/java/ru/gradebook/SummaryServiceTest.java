package ru.gradebook;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.gradebook.GradebookRepository.Counts;
import ru.gradebook.GradebookRepository.StudentSummary;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static ru.gradebook.GradebookRepository.Journal.ATTENDANCE;
import static ru.gradebook.GradebookRepository.Journal.PRACTICE;
import static ru.gradebook.GradebookRepository.Mark.NEGATIVE;
import static ru.gradebook.GradebookRepository.Mark.POSITIVE;
import static ru.gradebook.GradebookRepository.Mark.UNMARKED;

class SummaryServiceTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 8);
    @TempDir Path temp;

    @Test
    void calculatesWeightedResultsForOneDisciplineAndGroup() throws Exception {
        try (Database db = new Database(temp.resolve("test.db"))) {
            var repository = roster(db);
            long subject = repository.addSubject("ИБ-11", "Java");
            long otherSubject = repository.addSubject("ИБ-11", "SQL");
            long otherGroup = repository.addSubject("ИБ-12", "Java");
            var service = new SummaryService(repository);

            long first = repository.addEntry(ATTENDANCE, subject, "Урок 1", DATE);
            long second = repository.addEntry(ATTENDANCE, subject, "Урок 2", DATE);
            long work = repository.addEntry(PRACTICE, subject, "Практика", null);
            repository.saveMark(ATTENDANCE, first, "001", POSITIVE);
            repository.saveMark(ATTENDANCE, first, "002", POSITIVE);
            repository.saveMark(ATTENDANCE, second, "001", NEGATIVE);
            repository.saveMark(PRACTICE, work, "001", POSITIVE);
            repository.saveMark(PRACTICE, work, "002", NEGATIVE);
            long unrelated = repository.addEntry(ATTENDANCE, otherSubject, "SQL-занятие", DATE);
            repository.saveMark(ATTENDANCE, unrelated, "001", NEGATIVE);
            long external = repository.addEntry(ATTENDANCE, otherGroup, "Java-занятие", DATE);
            repository.saveMark(ATTENDANCE, external, "003", POSITIVE);

            var report = service.report(subject);
            assertEquals(List.of("001", "002"), report.students().stream().map(StudentSummary::id).toList());
            assertEquals(new Counts(2, 3, 1, 2), report.total());
            assertEquals(new Counts(1, 2, 1, 1), report.students().get(0).counts());
            assertEquals("66,7%", SummaryService.percent(report.total().present(), report.total().marked()));
            assertEquals("50,0%", SummaryService.percent(report.total().defended(), report.total().assigned()));
            assertEquals("—", SummaryService.percent(0, 0));
            assertEquals("0,0%", SummaryService.percent(0, 1));
            assertEquals(UNMARKED, repository.marks(ATTENDANCE, second).get(1).mark());
        }
    }

    @Test
    void updatesAndClearsMarksAcrossRestarts() throws Exception {
        Path file = temp.resolve("persist.db");
        long subject;
        long lesson;
        long work;
        try (Database db = new Database(file)) {
            var repository = roster(db);
            subject = repository.addSubject("ИБ-11", "Java");
            lesson = repository.addEntry(ATTENDANCE, subject, "Коллекции", DATE);
            work = repository.addEntry(PRACTICE, subject, "Практика", null);
            repository.saveMark(ATTENDANCE, lesson, "001", POSITIVE);
            repository.saveMark(ATTENDANCE, lesson, "001", NEGATIVE);
            repository.saveMark(PRACTICE, work, "001", POSITIVE);
        }
        try (Database db = new Database(file)) {
            var repository = new GradebookRepository(db);
            assertEquals(NEGATIVE, repository.details(ATTENDANCE, subject, "001").get(0).mark());
            assertEquals(POSITIVE, repository.details(PRACTICE, subject, "001").get(0).mark());
            repository.saveMark(ATTENDANCE, lesson, "001", UNMARKED);
            repository.saveMark(PRACTICE, work, "001", UNMARKED);
            assertEquals(new Counts(0, 0, 0, 2), new SummaryService(repository).report(subject).total());
            assertEquals(UNMARKED, repository.details(ATTENDANCE, subject, "001").get(0).mark());
        }
    }

    @Test
    void rejectsDuplicatesAndCrossGroupMarks() throws Exception {
        try (Database db = new Database(temp.resolve("test.db"))) {
            var repository = roster(db);
            long subject = repository.addSubject("ИБ-11", "Java");
            assertThrows(IllegalArgumentException.class, () -> repository.addSubject("ИБ-11", " Java "));
            assertThrows(IllegalArgumentException.class, () -> repository.addEntry(ATTENDANCE, subject, "Тема", null));
            long lesson = repository.addEntry(ATTENDANCE, subject, "Тема", DATE);
            long work = repository.addEntry(PRACTICE, subject, "Работа", null);
            assertThrows(IllegalArgumentException.class, () -> repository.addEntry(ATTENDANCE, subject, "Тема", DATE));
            assertThrows(IllegalArgumentException.class, () -> repository.addEntry(PRACTICE, subject, "Работа", null));
            assertThrows(IllegalArgumentException.class, () -> repository.saveMark(ATTENDANCE, lesson, "003", POSITIVE));
            assertThrows(IllegalArgumentException.class, () -> repository.saveMark(PRACTICE, work, "003", POSITIVE));
            assertEquals(2, repository.marks(ATTENDANCE, lesson).size());
            assertEquals(2, repository.marks(PRACTICE, work).size());
        }
    }

    @Test
    void deletesBothKindsOfEntriesWithTheirMarksAndUpdatesTotals() throws Exception {
        Path file = temp.resolve("delete.db");
        long subject;
        try (Database db = new Database(file)) {
            var repository = roster(db);
            subject = repository.addSubject("ИБ-11", "Java");
            var lesson = repository.addEntryAndRead(ATTENDANCE, subject, "Лишнее занятие", DATE).selectedEntry();
            long retained = repository.addEntry(ATTENDANCE, subject, "Другое занятие", DATE);
            var work = repository.addEntryAndRead(PRACTICE, subject, "Лишняя работа", null).selectedEntry();
            repository.saveMark(ATTENDANCE, lesson.id(), "001", POSITIVE);
            repository.saveMark(ATTENDANCE, retained, "001", NEGATIVE);
            repository.saveMark(PRACTICE, work.id(), "001", POSITIVE);

            repository.deleteEntry(ATTENDANCE, subject, lesson);
            assertEquals(List.of(retained), repository.entries(ATTENDANCE, subject).stream()
                .map(GradebookRepository.Item::id).toList());
            assertEquals(POSITIVE, repository.marks(PRACTICE, work.id()).get(0).mark());
            assertEquals(new Counts(0, 1, 1, 2), new SummaryService(repository).report(subject).total());
            repository.deleteEntry(PRACTICE, subject, work);
        }
        try (Database db = new Database(file)) {
            var repository = new GradebookRepository(db);
            assertEquals(0, repository.entries(PRACTICE, subject).size());
            assertEquals(new Counts(0, 1, 0, 0), new SummaryService(repository).report(subject).total());
        }
    }

    @Test
    void rejectsDeletionFromWrongSubjectAndRestoresItsMarks() throws Exception {
        try (Database db = new Database(temp.resolve("wrong-subject.db"))) {
            var repository = roster(db);
            long subject = repository.addSubject("ИБ-11", "Java");
            long otherSubject = repository.addSubject("ИБ-11", "SQL");
            var work = repository.addEntryAndRead(PRACTICE, subject, "Работа", null).selectedEntry();
            repository.saveMark(PRACTICE, work.id(), "001", POSITIVE);
            assertThrows(IllegalArgumentException.class, () -> repository.deleteEntry(PRACTICE, otherSubject, work));
            assertEquals(1, repository.entries(PRACTICE, subject).size());
            assertEquals(POSITIVE, repository.marks(PRACTICE, work.id()).get(0).mark());
        }
    }

    @Test
    void staleDeleteAndEditDoNotChangeAReplacementWithTheSameId() throws Exception {
        try (Database db = new Database(temp.resolve("replacement.db"))) {
            var repository = roster(db);
            long subject = repository.addSubject("ИБ-11", "Java");
            var old = repository.addEntryAndRead(ATTENDANCE, subject, "Старое занятие", DATE).selectedEntry();
            repository.deleteEntry(ATTENDANCE, subject, old);
            var replacement = repository.addEntryAndRead(ATTENDANCE, subject, "Новое занятие", DATE).selectedEntry();
            assertEquals(old.id(), replacement.id());
            repository.saveMark(ATTENDANCE, replacement.id(), "001", POSITIVE);

            assertThrows(IllegalArgumentException.class, () -> repository.deleteEntry(ATTENDANCE, subject, old));
            assertThrows(IllegalArgumentException.class,
                () -> repository.saveMarkAndRead(ATTENDANCE, subject, old, "001", NEGATIVE));
            assertEquals(List.of(replacement), repository.entries(ATTENDANCE, subject));
            assertEquals(POSITIVE, repository.marks(ATTENDANCE, replacement.id()).get(0).mark());
        }
    }

    private GradebookRepository roster(Database db) throws Exception {
        db.update("INSERT INTO groups VALUES ('ИБ-11'), ('ИБ-12')");
        db.update("""
            INSERT INTO students VALUES ('001', 'А', 'ИБ-11'), ('002', 'Б', 'ИБ-11'), ('003', 'В', 'ИБ-12')
            """);
        return new GradebookRepository(db);
    }
}
