package ru.gradebook;

import java.util.List;
import java.util.function.Function;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import ru.gradebook.GradebookRepository.Journal;
import ru.gradebook.GradebookRepository.Mark;

/** Настраивает таблицы журнала и строки с отметками. */
final class Tables {
    /** Запрещает создание экземпляров класса настройки таблиц. */
    private Tables() {}

    /** Создаёт таблицу с сообщением для пустого списка. */
    static <T> TableView<T> create(String emptyMessage) {
        TableView<T> table = new TableView<>();
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.setPlaceholder(new Label(emptyMessage));
        return table;
    }

    /** Добавляет столбец с заголовком и функцией чтения значения. */
    static <T, V> TableColumn<T, V> column(TableView<T> table, String title, double width, Function<T, V> value) {
        TableColumn<T, V> column = new TableColumn<>(title);
        column.setPrefWidth(width);
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(value.apply(cell.getValue())));
        table.getColumns().add(column);
        return column;
    }

    /** Добавляет столбец с номером зачётной книжки, сохраняя читаемую ширину. */
    static <T> void numbers(TableView<T> table, Function<T, String> id) {
        var numbers = column(table, "№ зачётки", 105, row -> StudentImporter.recordNumber(id.apply(row)));
        numbers.setMinWidth(100);
        numbers.setMaxWidth(120);
    }

    /** Добавляет столбец с названиями отметок. */
    static <T> void marks(TableView<T> table, Journal journal, Function<T, Mark> value) {
        var marks = column(table, "Отметка", 175, row -> markText(journal, value.apply(row)));
        marks.setMinWidth(135);
        marks.setMaxWidth(210);
    }

    /** Возвращает название отметки для выбранного журнала. */
    static String markText(Journal journal, Mark mark) {
        return switch (mark) {
            case POSITIVE -> journal == Journal.ATTENDANCE ? "Присутствовал" : "Защищено";
            case NEGATIVE -> journal == Journal.ATTENDANCE ? "Отсутствовал" : "Не защищено";
            case UNMARKED -> "Не отмечено";
        };
    }

    /** Перезагружает строки, сохраняя сортировку и выбранного студента по номеру зачётки. */
    static <T> void replaceRows(TableView<T> table, List<T> rows, String selectedId, Function<T, String> studentId) {
        table.getSelectionModel().clearSelection();
        table.getItems().setAll(rows);
        table.sort();
        if (selectedId != null) {
            table.getItems().stream().filter(row -> selectedId.equals(studentId.apply(row)))
                .findFirst().ifPresent(table.getSelectionModel()::select);
        }
    }
}
