package ru.gradebook;

import java.util.List;
import java.util.Objects;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import ru.gradebook.GradebookRepository.Item;
import ru.gradebook.GradebookRepository.Journal;

/** Связывает выбор группы и дисциплины с журналами и сводкой. */
final class GradebookView {
    private static final Logger LOG = LogManager.getLogger(GradebookView.class);
    private final Window owner;
    private final GradebookRepository repository;
    private final StudentImporter importer;
    private final FxActions actions;
    private final JournalView attendance;
    private final JournalView practice;
    private final SummaryView summary;
    private final BorderPane root = new BorderPane();
    private final ComboBox<String> groups = new ComboBox<>();
    private final ComboBox<Item> subjects = new ComboBox<>();
    private final BooleanProperty importing = new SimpleBooleanProperty();
    private final BooleanProperty addingSubject = new SimpleBooleanProperty();
    private Task<?> readingGroups;
    private Task<?> readingSubjects;
    private long selectionVersion;
    private long subjectsRequest;
    private boolean rendering;

    /** Создаёт панель выбора группы и дисциплины и подключает три вкладки. */
    GradebookView(Window owner, GradebookRepository repository, StudentImporter importer, SummaryService service,
            FxActions actions) {
        this.owner = owner;
        this.repository = repository;
        this.importer = importer;
        this.actions = actions;
        summary = new SummaryView(owner, repository, service, actions);
        attendance = new JournalView(owner, repository, actions, Journal.ATTENDANCE, this::refreshSummary);
        practice = new JournalView(owner, repository, actions, Journal.PRACTICE, this::refreshSummary);
        root.setPadding(new Insets(12));
        root.setTop(toolbar());
        var tabs = tabs();
        BorderPane.setMargin(tabs, new Insets(10, 0, 0, 0));
        root.setCenter(tabs);
        connectFilters();
        refreshContent();
        refreshGroups(null, selectionVersion);
    }

    /** Возвращает корневую панель главного окна. */
    BorderPane root() {
        return root;
    }

    /** Создаёт общую панель импорта, группы и дисциплины. */
    private HBox toolbar() {
        groups.setId("groups");
        groups.setPromptText("Выберите группу");
        groups.setPrefWidth(145);
        groups.disableProperty().bind(Bindings.isEmpty(groups.getItems()));
        subjects.setId("subjects");
        subjects.setPromptText("Выберите дисциплину");
        subjects.disableProperty().bind(Bindings.isEmpty(subjects.getItems()));
        VBox subjectField = field("Дисциплина", subjects);
        HBox.setHgrow(subjectField, Priority.ALWAYS);
        var add = actions.button("Добавить дисциплину", this::addSubject);
        add.setId("add-subject");
        add.disableProperty().bind(addingSubject.or(groups.valueProperty().isNull()));
        var importButton = actions.button("Импорт списка", this::importStudents);
        importButton.setId("import-students");
        importButton.disableProperty().bind(importing);
        HBox toolbar = new HBox(8, importButton, field("Группа", groups), subjectField, add);
        toolbar.setAlignment(Pos.BOTTOM_LEFT);
        return toolbar;
    }

    /** Добавляет подпись к выпадающему списку. */
    private VBox field(String title, ComboBox<?> combo) {
        Label label = new Label(title);
        label.setLabelFor(combo);
        combo.setMaxWidth(Double.MAX_VALUE);
        return new VBox(4, label, combo);
    }

    /** Создаёт вкладки посещаемости, практических работ и сводки. */
    private TabPane tabs() {
        TabPane tabs = new TabPane(new Tab("Посещаемость", attendance.root()),
            new Tab("Практические работы", practice.root()), new Tab("Сводка", summary.root()));
        tabs.setId("gradebook-tabs");
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        return tabs;
    }

    /** Загружает дисциплины и журналы в ответ на ручной выбор пользователя. */
    private void connectFilters() {
        groups.valueProperty().addListener((observable, oldGroup, newGroup) -> {
            if (!rendering) {
                refreshSubjects(null, true);
            }
        });
        subjects.valueProperty().addListener((observable, oldSubject, newSubject) -> {
            if (!rendering) {
                refreshContent();
            }
        });
    }

    /** Получает список из формы и сохраняет его в очереди SQLite. */
    private void importStudents() {
        var input = Dialogs.students(owner, groups.getValue());
        if (input.isEmpty()) {
            return;
        }
        var list = input.get();
        long selection = selectionVersion;
        importing.set(true);
        actions.runDb("Импорт списка", () -> {
            StudentImporter.Result result = importer.importList(list.group(), list.text(), list.format());
            LOG.info("Импорт студентов: добавлено {}, повторов {}, ошибок {}",
                result.added(), result.duplicates(), result.errors().size());
            return result;
        }, result -> {
            if (result.added() > 0) {
                refreshGroups(list.group().strip(), selection);
            }
            Dialogs.importResult(owner, result);
        }, () -> importing.set(false));
    }

    /** Добавляет дисциплину к группе, выбранной при открытии формы. */
    private void addSubject() {
        String group = groups.getValue();
        long selection = selectionVersion;
        var name = Dialogs.subject(owner);
        if (name.isPresent()) {
            String title = name.get();
            addingSubject.set(true);
            actions.runDb("Добавление дисциплины", () -> {
                long id = repository.addSubject(group, title);
                LOG.info("Добавлена дисциплина, ID {}", id);
                return id;
            }, id -> {
                if (Objects.equals(group, groups.getValue())) {
                    refreshSubjects(selection == selectionVersion ? id : selectedSubjectId(), false);
                }
            }, () -> addingSubject.set(false));
        }
    }

    /** Загружает группы и применяет предложенный выбор, если пользователь его не изменил. */
    private void refreshGroups(String preferred, long selection) {
        FxActions.cancelRead(readingGroups);
        readingGroups = actions.runDb("Загрузка групп", repository::groups,
            names -> renderGroups(names, selection == selectionVersion ? preferred : null));
    }

    /** Обновляет список групп и загружает дисциплины актуальной группы. */
    private void renderGroups(List<String> names, String preferred) {
        String oldGroup = groups.getValue();
        String next = names.contains(preferred) ? preferred : oldGroup;
        rendering = true;
        try {
            groups.getItems().setAll(names);
            groups.setValue(names.contains(next) ? next : first(names));
        } finally {
            rendering = false;
        }
        boolean groupChanged = !Objects.equals(oldGroup, groups.getValue());
        refreshSubjects(groupChanged ? null : selectedSubjectId(), groupChanged);
    }

    /** Читает дисциплины на рабочем потоке и отбрасывает устаревшие ответы. */
    private void refreshSubjects(Long preferredId, boolean clear) {
        FxActions.cancelRead(readingSubjects);
        long request = ++subjectsRequest;
        String group = groups.getValue();
        if (clear || group == null) {
            renderSubjects(List.of(), null);
        }
        if (group != null) {
            long selection = selectionVersion;
            readingSubjects = actions.runDb("Загрузка дисциплин", () -> repository.subjects(group), items -> {
                if (request == subjectsRequest) {
                    renderSubjects(items, selection == selectionVersion ? preferredId : selectedSubjectId());
                }
            });
        }
    }

    /** Отображает список дисциплин и обновляет вкладки по выбранному элементу. */
    private void renderSubjects(List<Item> items, Long preferredId) {
        rendering = true;
        try {
            subjects.getItems().setAll(items);
            subjects.setValue(items.stream().filter(item -> preferredId != null && item.id() == preferredId)
                .findFirst().orElse(first(items)));
        } finally {
            rendering = false;
        }
        refreshContent();
    }

    /** Возвращает первый элемент или пустой выбор. */
    private static <T> T first(List<T> values) {
        return values.isEmpty() ? null : values.get(0);
    }

    /** Возвращает идентификатор выбранной дисциплины. */
    private Long selectedSubjectId() {
        Item subject = subjects.getValue();
        return subject == null ? null : subject.id();
    }

    /** Передаёт выбранную дисциплину обоим журналам и сводке. */
    private void refreshContent() {
        selectionVersion++;
        Item subject = subjects.getValue();
        boolean hasGroup = groups.getValue() != null;
        attendance.setContext(subject, hasGroup);
        practice.setContext(subject, hasGroup);
        summary.setSubject(subject);
    }

    /** Обновляет сводку после изменения открытой дисциплины. */
    private void refreshSummary(long editedSubject) {
        Item selected = subjects.getValue();
        if (selected != null && selected.id() == editedSubject) {
            summary.setSubject(selected);
        }
    }
}
