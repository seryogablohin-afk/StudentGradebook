package ru.gradebook;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.LongConsumer;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.stage.Window;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import ru.gradebook.GradebookRepository.Item;
import ru.gradebook.GradebookRepository.Journal;
import ru.gradebook.GradebookRepository.JournalSnapshot;
import ru.gradebook.GradebookRepository.Mark;
import ru.gradebook.GradebookRepository.StudentMark;

/** Показывает записи журнала и отправляет изменения отметок в очередь SQLite. */
final class JournalView {
    private static final Logger LOG = LogManager.getLogger(JournalView.class);
    private static final JournalSnapshot EMPTY = new JournalSnapshot(List.of(), null, List.of());
    private final Window owner;
    private final GradebookRepository repository;
    private final FxActions actions;
    private final Journal journal;
    private final LongConsumer onUpdate;
    private final BorderPane root = new BorderPane();
    private final ComboBox<Item> entries = new ComboBox<>();
    private final TableView<StudentMark> table = Tables.create("");
    private final Label emptyMessage = new Label();
    private final ObjectProperty<Item> subject = new SimpleObjectProperty<>();
    private final BooleanProperty writing = new SimpleBooleanProperty();
    private Task<?> reading;
    private long revision;
    private boolean rendering;

    /** Запоминает дисциплину и версию выбора пользователя перед изменением данных. */
    private record Context(Item subject, long revision) {}

    /** Создаёт журнал и связывает его кнопки с фоновой очередью. */
    JournalView(Window owner, GradebookRepository repository, FxActions actions, Journal journal, LongConsumer onUpdate) {
        this.owner = owner;
        this.repository = repository;
        this.actions = actions;
        this.journal = journal;
        this.onUpdate = onUpdate;
        root.setPadding(new Insets(8));
        root.setTop(toolbar());
        root.setCenter(createTable());
        entries.valueProperty().addListener((observable, oldEntry, newEntry) -> {
            if (!rendering) {
                refreshMarks(newEntry);
            }
        });
    }

    /** Возвращает панель журнала для вкладки. */
    BorderPane root() {
        return root;
    }

    /** Создаёт панель выбора записи и управления журналом. */
    private HBox toolbar() {
        Label label = new Label(isAttendance() ? "Занятие" : "Практическая работа");
        label.setLabelFor(entries);
        entries.setId(prefix() + "-entries");
        entries.setPromptText(isAttendance() ? "Выберите занятие" : "Выберите работу");
        entries.setMaxWidth(Double.MAX_VALUE);
        entries.setMinWidth(0);
        entries.disableProperty().bind(Bindings.isEmpty(entries.getItems()));
        HBox.setHgrow(entries, Priority.ALWAYS);

        Button add = actions.button(isAttendance() ? "Добавить занятие" : "Добавить работу", this::addEntry);
        add.setId(prefix() + "-add");
        add.disableProperty().bind(writing.or(subject.isNull()));
        Button delete = actions.button("Удалить", this::deleteEntry);
        delete.setId(prefix() + "-delete");
        delete.setAccessibleText(isAttendance() ? "Удалить занятие" : "Удалить практическую работу");
        delete.disableProperty().bind(writing.or(entries.valueProperty().isNull()));
        Button edit = actions.button("Изменить отметку", this::editMark);
        edit.setId(prefix() + "-edit");
        edit.disableProperty().bind(writing.or(entries.valueProperty().isNull()).or(
            table.getSelectionModel().selectedItemProperty().isNull()));

        HBox toolbar = new HBox(8, label, entries, add, delete, edit);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.setPadding(new Insets(2, 0, 8, 0));
        return toolbar;
    }

    /** Настраивает столбцы списка студентов и отметок. */
    private TableView<StudentMark> createTable() {
        table.setId(prefix() + "-students");
        table.setPlaceholder(emptyMessage);
        Tables.numbers(table, StudentMark::id);
        Tables.column(table, "ФИО студента", 390, StudentMark::name);
        Tables.marks(table, journal, StudentMark::mark);
        return table;
    }

    /** Обновляет журнал по выбранной дисциплине. */
    void setContext(Item selectedSubject, boolean hasGroup) {
        boolean sameSubject = Objects.equals(subject.get(), selectedSubject);
        Long preferredId = sameSubject ? selectedEntryId() : null;
        String studentId = sameSubject ? selectedStudentId() : null;
        subject.set(selectedSubject);
        emptyMessage.setText(!hasGroup ? "Импортируйте список студентов."
            : selectedSubject == null ? "Выберите или добавьте дисциплину."
            : isAttendance() ? "Добавьте занятие." : "Добавьте практическую работу.");
        refreshEntries(preferredId, studentId);
    }

    /** Загружает записи и отметки в рабочем потоке и применяет актуальный результат. */
    private void refreshEntries(Long preferredId, String selectedId) {
        FxActions.cancelRead(reading);
        long request = ++revision;
        Item current = subject.get();
        render(EMPTY, null);
        if (current != null) {
            reading = actions.runDb("Загрузка журнала", () -> repository.readJournal(journal, current.id(), preferredId),
                snapshot -> {
                    if (request == revision) {
                        render(snapshot, selectedId);
                    }
                });
        }
    }

    /** Загружает отметки выбранной записи без обращения к SQLite в потоке окна. */
    private void refreshMarks(Item entry) {
        FxActions.cancelRead(reading);
        long request = ++revision;
        table.getItems().clear();
        if (entry != null) {
            reading = actions.runDb("Загрузка отметок", () -> repository.marks(journal, entry.id()), rows -> {
                if (request == revision) {
                    Tables.replaceRows(table, rows, null, StudentMark::id);
                }
            });
        }
    }

    /** Отображает полученные данные журнала в потоке JavaFX. */
    private void render(JournalSnapshot snapshot, String selectedId) {
        rendering = true;
        try {
            entries.getItems().setAll(snapshot.entries());
            entries.setValue(snapshot.selectedEntry());
        } finally {
            rendering = false;
        }
        Tables.replaceRows(table, snapshot.marks(), selectedId, StudentMark::id);
    }

    /** Получает тему и дату, затем добавляет запись и открывает её после чтения журнала. */
    private void addEntry() {
        Context context = new Context(subject.get(), revision);
        boolean lesson = isAttendance();
        var draft = Dialogs.entry(owner, lesson ? "Новое занятие" : "Новая практическая работа",
            lesson ? "Тема занятия" : "Название работы", lesson);
        if (draft.isPresent()) {
            long subjectId = context.subject().id();
            var input = draft.get();
            change("Добавление записи", context, null, () -> {
                JournalSnapshot snapshot = repository.addEntryAndRead(journal, subjectId, input.title(), input.date());
                LOG.info("Добавлена запись журнала {}, ID {}", journal, snapshot.selectedEntry().id());
                return snapshot;
            });
        }
    }

    /** Подтверждает удаление записи выбранной дисциплины и её отметок. */
    private void deleteEntry() {
        Context context = new Context(subject.get(), revision);
        Item entry = entries.getValue();
        if (Dialogs.confirmDeletion(owner, entry.name())) {
            change("Удаление записи", context, null, () -> {
                JournalSnapshot snapshot = repository.deleteEntry(journal, context.subject().id(), entry);
                LOG.info("Удалена запись журнала {}, ID {}", journal, entry.id());
                return snapshot;
            });
        }
    }

    /** Запоминает студента и запись, затем сохраняет выбранную в диалоге отметку. */
    private void editMark() {
        Context context = new Context(subject.get(), revision);
        Item entry = entries.getValue();
        StudentMark student = table.getSelectionModel().getSelectedItem();
        List<Mark> marks = List.of(Mark.POSITIVE, Mark.NEGATIVE, Mark.UNMARKED);
        List<String> options = marks.stream().map(mark -> Tables.markText(journal, mark)).toList();
        String current = Tables.markText(journal, student.mark());
        ChoiceDialog<String> dialog = new ChoiceDialog<>(current, options);
        Dialogs.configure(dialog, owner, "Изменение отметки");
        dialog.setHeaderText(student.name());
        dialog.setContentText("Отметка");
        var answer = dialog.showAndWait().filter(value -> !value.equals(current));
        if (answer.isPresent()) {
            Mark mark = marks.get(options.indexOf(answer.get()));
            change("Сохранение отметки", context, student.id(), () -> {
                JournalSnapshot snapshot = repository.saveMarkAndRead(journal, context.subject().id(), entry,
                    student.id(), mark);
                LOG.info("Обновлена отметка журнала {}, ID записи {}", journal, entry.id());
                return snapshot;
            });
        }
    }

    /** Выполняет изменение и обновляет журнал, если его дисциплина ещё открыта. */
    private void change(String operation, Context context, String selectedId, Callable<JournalSnapshot> query) {
        writing.set(true);
        actions.runDb(operation, query, snapshot -> {
            if (context.subject().equals(subject.get())) {
                if (context.revision() == revision) {
                    FxActions.cancelRead(reading);
                    revision++;
                    render(snapshot, selectedId);
                } else {
                    refreshEntries(selectedEntryId(), selectedStudentId());
                }
                onUpdate.accept(context.subject().id());
            }
        }, () -> writing.set(false));
    }

    /** Возвращает идентификатор выбранного занятия или работы. */
    private Long selectedEntryId() {
        Item entry = entries.getValue();
        return entry == null ? null : entry.id();
    }

    /** Возвращает номер записи выбранного в таблице студента. */
    private String selectedStudentId() {
        StudentMark row = table.getSelectionModel().getSelectedItem();
        return row == null ? null : row.id();
    }

    /** Проверяет, относится ли вкладка к посещаемости. */
    private boolean isAttendance() {
        return journal == Journal.ATTENDANCE;
    }

    /** Задаёт идентификаторы для компонентов двух журналов. */
    private String prefix() {
        return isAttendance() ? "attendance" : "practice";
    }
}
