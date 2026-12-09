package ru.gradebook;

import java.io.File;
import java.time.LocalDate;
import java.util.Optional;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import ru.gradebook.StudentImporter.Format;

/** Формирует диалоги для ввода данных и сообщений пользователю. */
final class Dialogs {
    private static final ButtonType SAVE = new ButtonType("Сохранить", ButtonBar.ButtonData.OK_DONE);
    private static final ButtonType CANCEL = new ButtonType("Отмена", ButtonBar.ButtonData.CANCEL_CLOSE);
    private static final ButtonType CLOSE = new ButtonType("Закрыть", ButtonBar.ButtonData.CANCEL_CLOSE);
    private static final ButtonType DELETE = new ButtonType("Удалить", ButtonBar.ButtonData.OK_DONE);

    /** Запрещает создание экземпляров класса диалогов. */
    private Dialogs() {}

    /** Содержит название записи и дату, если пользователь добавляет занятие. */
    record EntryDraft(String title, LocalDate date) {}

    /** Содержит группу и список студентов из полей формы импорта. */
    record StudentList(String group, String text, Format format) {}

    /** Запрашивает группу и список студентов из файла, таблицы или ручного ввода. */
    static Optional<StudentList> students(Window owner, String selectedGroup) {
        Dialog<StudentList> dialog = new Dialog<>();
        configure(dialog, owner, "Импорт списка студентов");
        TextField group = new TextField(selectedGroup == null ? "" : selectedGroup);
        group.setId("import-group");
        Label groupLabel = new Label("Группа");
        groupLabel.setLabelFor(group);
        TextArea names = new TextArea();
        names.setId("import-names");
        names.setPrefRowCount(8);
        Label listLabel = new Label("Список студентов");
        listLabel.setLabelFor(names);
        ObjectProperty<Format> format = new SimpleObjectProperty<>(Format.TEXT);
        Label hint = new Label();
        hint.textProperty().bind(Bindings.when(format.isEqualTo(Format.CSV))
            .then("CSV с запятой или точкой с запятой. Для строк без группы укажите её в форме.")
            .otherwise("Введите ФИО по одному в строке или вставьте из таблицы номер зачётки и ФИО."));
        hint.setWrapText(true);
        VBox form = new VBox(7, groupLabel, group, listLabel, filePicker(dialog, names, format), names, hint);
        form.setPrefWidth(445);
        dialog.getDialogPane().setContent(form);
        ButtonType add = new ButtonType("Добавить", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().setAll(add, CANCEL);
        dialog.getDialogPane().lookupButton(add).disableProperty().bind(Bindings.createBooleanBinding(
            () -> names.getText().isBlank() || (format.get() == Format.TEXT && group.getText().isBlank()),
            group.textProperty(), names.textProperty(), format));
        dialog.setResultConverter(button -> button == add
            ? new StudentList(group.getText(), names.getText(), format.get()) : null);
        return dialog.showAndWait();
    }

    /** Загружает выбранный файл в поле предварительного просмотра. */
    private static HBox filePicker(Dialog<?> dialog, TextArea names, ObjectProperty<Format> format) {
        Button choose = new Button("Выбрать файл…");
        choose.setId("choose-students-file");
        Label filename = new Label("TXT или CSV");
        filename.setMaxWidth(300);
        choose.setOnAction(event -> {
            Window window = dialog.getDialogPane().getScene().getWindow();
            FxActions.run(window, "Выбор файла", () -> {
                FileChooser chooser = new FileChooser();
                chooser.setTitle("Выберите список студентов");
                chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("TXT и CSV", "*.txt", "*.csv"));
                File selected = chooser.showOpenDialog(window);
                if (selected != null) {
                    var contents = StudentImporter.readFile(selected.toPath());
                    names.setText(contents.text());
                    format.set(contents.format());
                    filename.setText(selected.getName());
                }
            });
        });
        names.textProperty().addListener((observable, oldText, newText) -> {
            if (newText.isEmpty()) {
                format.set(Format.TEXT);
                filename.setText("TXT или CSV");
            }
        });
        HBox row = new HBox(8, choose, filename);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    /** Запрашивает название дисциплины. */
    static Optional<String> subject(Window owner) {
        return entry(owner, "Новая дисциплина", "Название дисциплины", false).map(EntryDraft::title);
    }

    /** Открывает форму новой записи и блокирует сохранение при незаполненных полях. */
    static Optional<EntryDraft> entry(Window owner, String title, String fieldName, boolean withDate) {
        Dialog<EntryDraft> dialog = new Dialog<>();
        configure(dialog, owner, title);
        TextField name = new TextField();
        Label label = new Label(fieldName);
        label.setLabelFor(name);
        VBox form = new VBox(8, label, name);
        form.setPadding(new Insets(4));
        form.setPrefWidth(390);
        DatePicker date = new DatePicker(withDate ? LocalDate.now() : null);
        if (withDate) {
            addDateField(form, date);
        }
        dialog.getDialogPane().setContent(form);
        dialog.getDialogPane().getButtonTypes().setAll(SAVE, CANCEL);
        dialog.getDialogPane().lookupButton(SAVE).disableProperty().bind(
            Bindings.createBooleanBinding(() -> name.getText().isBlank() || (withDate && date.getValue() == null),
                name.textProperty(), date.valueProperty()));
        dialog.setResultConverter(button -> button == SAVE ? new EntryDraft(name.getText().strip(), date.getValue()) : null);
        dialog.setOnShown(event -> name.requestFocus());
        return dialog.showAndWait();
    }

    /** Добавляет календарь выбора даты занятия. */
    private static void addDateField(VBox form, DatePicker date) {
        Label label = new Label("Дата занятия");
        label.setLabelFor(date);
        VBox.setMargin(label, new Insets(8, 0, 0, 0));
        date.setEditable(false);
        date.setMaxWidth(Double.MAX_VALUE);
        form.getChildren().addAll(label, date);
    }

    /** Запрашивает подтверждение перед удалением записи и её отметок. */
    static boolean confirmDeletion(Window owner, String entryName) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
            "Удалить запись «" + entryName + "» вместе с её отметками?", DELETE, CANCEL);
        configure(alert, owner, "Удаление записи");
        ((Button) alert.getDialogPane().lookupButton(DELETE)).setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(CANCEL)).setDefaultButton(true);
        return alert.showAndWait().filter(button -> button == DELETE).isPresent();
    }

    /** Показывает ошибку в диалоге, в том числе при сбое до появления главного окна. */
    static void error(Window owner, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR, message, CLOSE);
        configure(alert, owner, "Ошибка");
        alert.showAndWait();
    }

    /** Показывает результаты импорта и отдельные ошибки строк. */
    static void importResult(Window owner, StudentImporter.Result result) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION, "", CLOSE);
        configure(alert, owner, "Импорт студентов");
        Label counts = new Label("Добавлено: %d    Повторы: %d    Ошибки: %d"
            .formatted(result.added(), result.duplicates(), result.errors().size()));
        VBox content = new VBox(10, counts);
        content.setPrefWidth(460);
        if (!result.errors().isEmpty()) {
            TextArea errors = new TextArea(String.join("\n", result.errors()));
            errors.setEditable(false);
            errors.setWrapText(true);
            errors.setPrefRowCount(6);
            content.getChildren().add(errors);
        }
        alert.getDialogPane().setContent(content);
        alert.showAndWait();
    }

    /** Связывает диалог с окном приложения. */
    static void configure(Dialog<?> dialog, Window owner, String title) {
        dialog.setTitle(title);
        dialog.setHeaderText(null);
        if (owner.isShowing()) {
            dialog.initOwner(owner);
        }
    }
}
