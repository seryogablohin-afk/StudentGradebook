package ru.gradebook;

import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import ru.gradebook.GradebookRepository.Counts;
import ru.gradebook.GradebookRepository.StudentSummary;

/** Считает результаты по группе на основе показателей её студентов. */
final class SummaryService {
    private static final Locale RUSSIAN = Locale.forLanguageTag("ru-RU");
    private final GradebookRepository repository;

    /** Возвращает строки студентов и итоговые показатели группы. */
    record Report(List<StudentSummary> students, Counts total) {}

    /** Использует репозиторий для чтения данных по дисциплине. */
    SummaryService(GradebookRepository repository) {
        this.repository = repository;
    }

    /** Формирует сводку и складывает счётчики студентов для расчёта общего процента. */
    Report report(long subject) throws SQLException {
        List<StudentSummary> rows = repository.summary(subject);
        Counts total = rows.stream().map(StudentSummary::counts)
            .reduce(new Counts(0, 0, 0, 0), Counts::plus);
        return new Report(List.copyOf(rows), total);
    }

    /** Рассчитывает процент с десятичной запятой и отмечает отсутствие данных. */
    static String percent(long achieved, long total) {
        return total == 0 ? "—" : String.format(RUSSIAN, "%.1f%%", 100.0 * achieved / total);
    }
}
