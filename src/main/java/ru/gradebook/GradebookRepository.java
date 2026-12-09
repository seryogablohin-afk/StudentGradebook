package ru.gradebook;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;

/** Хранит запросы к группам, дисциплинам, занятиям и практическим работам. */
final class GradebookRepository {
    private final Database database;

    /** Выбирает журнал занятий или журнал практических работ. */
    enum Journal { ATTENDANCE, PRACTICE }

    /** Представляет состояние отметки, включая отсутствие записи. */
    enum Mark {
        POSITIVE(1), NEGATIVE(0), UNMARKED(null);

        private final Integer value;

        /** Сопоставляет отметку с хранимым значением SQLite. */
        Mark(Integer value) {
            this.value = value;
        }

        /** Преобразует ячейку с отметкой, полученную через внешний SQL JOIN. */
        static Mark read(ResultSet row, int column) throws SQLException {
            int value = row.getInt(column);
            if (row.wasNull()) {
                return UNMARKED;
            }
            return value == 1 ? POSITIVE : NEGATIVE;
        }
    }

    /** Содержит идентификатор и название дисциплины, занятия или работы. */
    record Item(long id, String name) {
        /** Возвращает название для списков выбора. */
        @Override
        public String toString() {
            return name;
        }
    }

    /** Строка студента с отметкой в выбранном журнале. */
    record StudentMark(String id, String name, Mark mark) {}

    /** Содержит записи журнала, выбранную запись и её отметки. */
    record JournalSnapshot(List<Item> entries, Item selectedEntry, List<StudentMark> marks) {}

    /** Отметка студента по одному занятию или работе. */
    record EntryMark(String name, Mark mark) {}

    /** Счётчики посещений и защит для вычисления долей. */
    record Counts(long present, long marked, long defended, long assigned) {
        /** Складывает однородные показатели двух наборов отметок. */
        Counts plus(Counts other) {
            return new Counts(present + other.present, marked + other.marked,
                defended + other.defended, assigned + other.assigned);
        }
    }

    /** Общие показатели одного студента по дисциплине. */
    record StudentSummary(String id, String name, Counts counts) {}

    /** Использует подключение приложения к SQLite. */
    GradebookRepository(Database database) {
        this.database = database;
    }

    /** Возвращает названия групп в порядке возрастания. */
    List<String> groups() throws SQLException {
        return database.query("SELECT name FROM groups ORDER BY name", row -> row.getString(1));
    }

    /** Возвращает дисциплины, добавленные для указанной группы. */
    List<Item> subjects(String group) throws SQLException {
        return items("SELECT id, name FROM subjects WHERE grp = ? ORDER BY name", group);
    }

    /** Добавляет дисциплину и возвращает её идентификатор. */
    long addSubject(String group, String name) throws SQLException {
        List<Long> ids = database.query("""
            INSERT INTO subjects(grp, name) VALUES (?, ?)
            ON CONFLICT(grp, name) DO NOTHING RETURNING id
            """, row -> row.getLong(1), group, requiredName(name));
        return insertedId(ids, "Такая дисциплина уже есть у группы.");
    }

    /** Возвращает занятия или практические работы выбранной дисциплины. */
    List<Item> entries(Journal journal, long subject) throws SQLException {
        String sql = journal == Journal.ATTENDANCE ? """
            SELECT id, strftime('%d.%m.%Y', day) || ' — ' || title
            FROM lessons WHERE subject = ? ORDER BY day, id
            """ : "SELECT id, title FROM works WHERE subject = ? ORDER BY id";
        return items(sql, subject);
    }

    /** Читает записи дисциплины и отметки по выбранной или первой доступной записи. */
    JournalSnapshot readJournal(Journal journal, long subject, Long preferredId) throws SQLException {
        List<Item> entries = entries(journal, subject);
        Item selected = entries.stream().filter(item -> preferredId != null && item.id() == preferredId)
            .findFirst().orElse(entries.isEmpty() ? null : entries.get(0));
        List<StudentMark> rows = selected == null ? List.of() : marks(journal, selected.id());
        return new JournalSnapshot(List.copyOf(entries), selected, List.copyOf(rows));
    }

    /** Создаёт занятие с датой или практическую работу и возвращает идентификатор. */
    long addEntry(Journal journal, long subject, String title, LocalDate date) throws SQLException {
        String name = requiredName(title);
        List<Long> ids = journal == Journal.ATTENDANCE
            ? addLesson(subject, name, date)
            : database.query("""
                INSERT INTO works(subject, title) VALUES (?, ?)
                ON CONFLICT(subject, title) DO NOTHING RETURNING id
                """, row -> row.getLong(1), subject, name);
        return insertedId(ids, "Такая запись уже есть в журнале.");
    }

    /** Добавляет запись и читает журнал с новой выбранной записью в одной транзакции. */
    JournalSnapshot addEntryAndRead(Journal journal, long subject, String title, LocalDate date) throws SQLException {
        return database.transaction(() -> {
            long entry = addEntry(journal, subject, title, date);
            return readJournal(journal, subject, entry);
        });
    }

    /** Удаляет запись с отметками и возвращает обновлённый журнал в той же транзакции. */
    JournalSnapshot deleteEntry(Journal journal, long subject, Item entry) throws SQLException {
        return database.transaction(() -> {
            boolean lesson = journal == Journal.ATTENDANCE;
            database.update(lesson ? "DELETE FROM attendance WHERE lesson = ?" : "DELETE FROM defenses WHERE work = ?",
                entry.id());
            String sql = lesson ? """
                DELETE FROM lessons WHERE id = ? AND subject = ?
                    AND (strftime('%d.%m.%Y', day) || ' — ' || title) = ?
                """ : "DELETE FROM works WHERE id = ? AND subject = ? AND title = ?";
            int deleted = database.update(sql, entry.id(), subject, entry.name());
            if (deleted != 1) {
                throw new IllegalArgumentException("Запись в выбранной дисциплине не найдена.");
            }
            return readJournal(journal, subject, null);
        });
    }

    /** Добавляет занятие и предоставляет пользователю возможность исправить пустую дату. */
    private List<Long> addLesson(long subject, String title, LocalDate date) throws SQLException {
        if (date == null) {
            throw new IllegalArgumentException("Выберите дату занятия.");
        }
        return database.query("""
            INSERT INTO lessons(subject, day, title) VALUES (?, ?, ?)
            ON CONFLICT(subject, day, title) DO NOTHING RETURNING id
            """, row -> row.getLong(1), subject, date.toString(), title);
    }

    /** Загружает студентов группы, определяемой выбранным занятием или работой. */
    List<StudentMark> marks(Journal journal, long entry) throws SQLException {
        String sql = journal == Journal.ATTENDANCE ? """
            SELECT s.id, s.name, a.present
            FROM lessons l JOIN subjects d ON d.id = l.subject JOIN students s ON s.grp = d.grp
            LEFT JOIN attendance a ON a.lesson = l.id AND a.student = s.id
            WHERE l.id = ? ORDER BY s.name, s.id
            """ : """
            SELECT s.id, s.name, f.defended
            FROM works w JOIN subjects d ON d.id = w.subject JOIN students s ON s.grp = d.grp
            LEFT JOIN defenses f ON f.work = w.id AND f.student = s.id
            WHERE w.id = ? ORDER BY s.name, s.id
            """;
        return database.query(sql,
            row -> new StudentMark(row.getString(1), row.getString(2), Mark.read(row, 3)), entry);
    }

    /** Записывает отметку только для студента нужной группы или снимает существующую отметку. */
    void saveMark(Journal journal, long entry, String student, Mark mark) throws SQLException {
        if (mark == Mark.UNMARKED) {
            removeMark(journal, entry, student);
            return;
        }
        String sql = journal == Journal.ATTENDANCE ? """
            INSERT INTO attendance(lesson, student, present)
            SELECT l.id, s.id, ? FROM lessons l
            JOIN subjects d ON d.id = l.subject JOIN students s ON s.grp = d.grp
            WHERE l.id = ? AND s.id = ?
            ON CONFLICT(lesson, student) DO UPDATE SET present = excluded.present
            """ : """
            INSERT INTO defenses(work, student, defended)
            SELECT w.id, s.id, ? FROM works w
            JOIN subjects d ON d.id = w.subject JOIN students s ON s.grp = d.grp
            WHERE w.id = ? AND s.id = ?
            ON CONFLICT(work, student) DO UPDATE SET defended = excluded.defended
            """;
        if (database.update(sql, mark.value, entry, student) == 0) {
            throw new IllegalArgumentException("Студент и запись журнала должны принадлежать одной группе.");
        }
    }

    /** Сохраняет отметку и возвращает обновлённый журнал в той же транзакции. */
    JournalSnapshot saveMarkAndRead(Journal journal, long subject, Item entry, String student, Mark mark)
            throws SQLException {
        return database.transaction(() -> {
            saveMark(journal, entry.id(), student, mark);
            JournalSnapshot snapshot = readJournal(journal, subject, entry.id());
            if (!entry.equals(snapshot.selectedEntry())) {
                throw new IllegalArgumentException("Запись в выбранной дисциплине не найдена.");
            }
            return snapshot;
        });
    }

    /** Удаляет запись об отметке, сохраняя занятие и студента. */
    private void removeMark(Journal journal, long entry, String student) throws SQLException {
        String sql = journal == Journal.ATTENDANCE
            ? "DELETE FROM attendance WHERE lesson = ? AND student = ?"
            : "DELETE FROM defenses WHERE work = ? AND student = ?";
        database.update(sql, entry, student);
    }

    /** Возвращает историю отметок студента по выбранному журналу дисциплины. */
    List<EntryMark> details(Journal journal, long subject, String student) throws SQLException {
        String sql = journal == Journal.ATTENDANCE ? """
            SELECT strftime('%d.%m.%Y', l.day) || ' — ' || l.title, a.present
            FROM lessons l LEFT JOIN attendance a ON a.lesson = l.id AND a.student = ?
            WHERE l.subject = ? ORDER BY l.day, l.id
            """ : """
            SELECT w.title, f.defended FROM works w
            LEFT JOIN defenses f ON f.work = w.id AND f.student = ?
            WHERE w.subject = ? ORDER BY w.id
            """;
        return database.query(sql, row -> new EntryMark(row.getString(1), Mark.read(row, 2)), student, subject);
    }

    /** Считает посещения, выставленные отметки, защиты и назначенные работы по студентам. */
    List<StudentSummary> summary(long subject) throws SQLException {
        return database.query("""
            SELECT s.id, s.name,
                (SELECT COUNT(*) FROM attendance a JOIN lessons l ON l.id = a.lesson
                 WHERE l.subject = d.id AND a.student = s.id AND a.present = 1),
                (SELECT COUNT(*) FROM attendance a JOIN lessons l ON l.id = a.lesson
                 WHERE l.subject = d.id AND a.student = s.id),
                (SELECT COUNT(*) FROM defenses f JOIN works w ON w.id = f.work
                 WHERE w.subject = d.id AND f.student = s.id AND f.defended = 1),
                (SELECT COUNT(*) FROM works w WHERE w.subject = d.id)
            FROM subjects d JOIN students s ON s.grp = d.grp
            WHERE d.id = ? ORDER BY s.name, s.id
            """, GradebookRepository::readSummary, subject);
    }

    /** Читает счётчики и имя студента из строки сводки. */
    private static StudentSummary readSummary(ResultSet row) throws SQLException {
        Counts counts = new Counts(row.getLong(3), row.getLong(4), row.getLong(5), row.getLong(6));
        return new StudentSummary(row.getString(1), row.getString(2), counts);
    }

    /** Читает идентификаторы и названия для элементов списка выбора. */
    private List<Item> items(String sql, Object parameter) throws SQLException {
        return database.query(sql, row -> new Item(row.getLong(1), row.getString(2)), parameter);
    }

    /** Возвращает идентификатор или сообщает о повторной записи. */
    private static long insertedId(List<Long> ids, String duplicateMessage) {
        if (ids.isEmpty()) {
            throw new IllegalArgumentException(duplicateMessage);
        }
        return ids.get(0);
    }

    /** Убирает пробелы по краям названия и проверяет, что оно заполнено. */
    private static String requiredName(String name) {
        String value = name == null ? "" : name.strip();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Введите название.");
        }
        return value;
    }
}
