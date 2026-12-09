package ru.gradebook;

import java.util.List;
import java.util.Objects;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import ru.gradebook.GradebookRepository.Counts;
import ru.gradebook.GradebookRepository.EntryMark;
import ru.gradebook.GradebookRepository.Item;
import ru.gradebook.GradebookRepository.Journal;
import ru.gradebook.GradebookRepository.StudentSummary;

/** Показывает успеваемость группы и историю отметок отдельного студента. */
final class SummaryView {
    private static final Counts EMPTY_COUNTS = new Counts(0, 0, 0, 0);
    private final Window owner;
    private final GradebookRepository repository;
    private final SummaryService service;
    private final FxActions actions;
    private final BorderPane root = new BorderPane();
    private final TableView<StudentSummary> table = Tables.create("Выберите группу и дисциплину.");
    private final Label attendance = new Label();
    private final Label practice = new Label();
    private final BooleanProperty openingCard = new SimpleBooleanProperty();
    private Item subject;
    private Task<?> readingReport;
    private Task<?> readingCard;
    private long reportRequest;

    /** Содержит строки обоих журналов для карточки студента. */
    private record StudentCard(List<EntryMark> lessons, List<EntryMark> works) {}

    /** Создаёт строку итогов группы и таблицу студентов. */
    SummaryView(Window owner, GradebookRepository repository, SummaryService service, FxActions actions) {
        this.owner = owner;
        this.repository = repository;
        this.service = service;
        this.actions = actions;
        root.setPadding(new Insets(8));
        root.setTop(toolbar(actions));
        root.setCenter(createTable());
        updateTotals(EMPTY_COUNTS);
    }

    /** Возвращает панель вкладки сводки. */
    BorderPane root() {
        return root;
    }

    /** Загружает сводку в очереди SQLite и применяет только актуальный результат. */
    void setSubject(Item selectedSubject) {
        FxActions.cancelRead(readingReport);
        long request = ++reportRequest;
        if (!Objects.equals(subject, selectedSubject)) {
            FxActions.cancelRead(readingCard);
            table.getItems().clear();
            updateTotals(EMPTY_COUNTS);
        }
        subject = selectedSubject;
        if (selectedSubject != null) {
            readingReport = actions.runDb("Загрузка сводки", () -> service.report(selectedSubject.id()), report -> {
                if (request == reportRequest) {
                    renderReport(report);
                }
            });
        }
    }

    /** Отображает строки сводки и сохраняет выбранного студента. */
    private void renderReport(SummaryService.Report report) {
        StudentSummary selected = table.getSelectionModel().getSelectedItem();
        Tables.replaceRows(table, report.students(), selected == null ? null : selected.id(), StudentSummary::id);
        updateTotals(report.total());
    }

    /** Показывает итоги по группе и кнопку просмотра отметок выбранного студента. */
    private HBox toolbar(FxActions actions) {
        attendance.setId("attendance-rate");
        practice.setId("practice-rate");
        Button details = actions.button("Карточка студента", this::showStudent);
        details.setId("student-details");
        details.disableProperty().bind(openingCard.or(table.getSelectionModel().selectedItemProperty().isNull()));
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox toolbar = new HBox(18, attendance, practice, spacer, details);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.setPadding(new Insets(2, 0, 8, 0));
        return toolbar;
    }

    /** Показывает доли и исходное количество отметок и работ по группе. */
    private void updateTotals(Counts counts) {
        attendance.setText("Посещаемость группы  " + ratio(counts.present(), counts.marked()));
        practice.setText("Защита работ  " + ratio(counts.defended(), counts.assigned()));
    }

    /** Настраивает таблицу с показателями каждого студента. */
    private TableView<StudentSummary> createTable() {
        table.setId("summary-students");
        Tables.numbers(table, StudentSummary::id);
        Tables.column(table, "ФИО студента", 325, StudentSummary::name);
        Tables.column(table, "Посещаемость", 155,
            row -> ratio(row.counts().present(), row.counts().marked())).setSortable(false);
        Tables.column(table, "Защита работ", 155,
            row -> ratio(row.counts().defended(), row.counts().assigned())).setSortable(false);
        return table;
    }

    /** Форматирует процент и количество либо показывает прочерк при отсутствии данных. */
    private static String ratio(long completed, long total) {
        return total == 0 ? "—" : "%s (%d / %d)".formatted(SummaryService.percent(completed, total), completed, total);
    }

    /** Загружает отметки выбранного студента в рабочем потоке. */
    private void showStudent() {
        Item current = subject;
        StudentSummary student = table.getSelectionModel().getSelectedItem();
        openingCard.set(true);
        readingCard = actions.runDb("Загрузка карточки студента",
            () -> new StudentCard(repository.details(Journal.ATTENDANCE, current.id(), student.id()),
                repository.details(Journal.PRACTICE, current.id(), student.id())), card -> {
                    StudentSummary selected = table.getSelectionModel().getSelectedItem();
                    if (current.equals(subject) && selected != null && student.id().equals(selected.id())) {
                        renderStudent(current, student, card);
                    }
                }, () -> openingCard.set(false));
    }

    /** Открывает карточку из полученных отметок. */
    private void renderStudent(Item current, StudentSummary student, StudentCard card) {
        TabPane details = new TabPane(
            new Tab("Посещаемость", detailTable(Journal.ATTENDANCE, card.lessons())),
            new Tab("Практические работы", detailTable(Journal.PRACTICE, card.works())));
        details.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        details.setPrefSize(560, 300);
        Dialog<Void> dialog = new Dialog<>();
        Dialogs.configure(dialog, owner, "Карточка студента");
        dialog.getDialogPane().setContent(new VBox(8, new Label(student.name()), new Label(current.name()), details));
        dialog.getDialogPane().getButtonTypes().add(new ButtonType("Закрыть", ButtonBar.ButtonData.CANCEL_CLOSE));
        dialog.showAndWait();
    }

    /** Формирует список занятий или работ с их фактическими отметками. */
    private TableView<EntryMark> detailTable(Journal journal, List<EntryMark> rows) {
        TableView<EntryMark> details = Tables.create("Записей пока нет.");
        Tables.column(details, journal == Journal.ATTENDANCE ? "Занятие" : "Практическая работа", 360, EntryMark::name);
        Tables.marks(details, journal, EntryMark::mark);
        details.getItems().setAll(rows);
        return details;
    }
}
