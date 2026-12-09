package ru.gradebook;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.sql.SQLException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import javafx.concurrent.Task;
import javafx.scene.control.Button;
import javafx.stage.Window;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.sqlite.SQLiteErrorCode;

/** Выполняет действия интерфейса и отправляет запросы SQLite в общую очередь. */
final class FxActions {
    private static final Logger LOG = LogManager.getLogger(FxActions.class);
    private final Window owner;
    private final ExecutorService databaseQueue;

    /** Получает единственную очередь приложения и окно для сообщений. */
    FxActions(Window owner, ExecutorService databaseQueue) {
        this.owner = owner;
        this.databaseQueue = databaseQueue;
    }

    /** Действие интерфейса, которому может потребоваться чтение файла. */
    @FunctionalInterface
    interface Action {
        /** Выполняет действие в потоке JavaFX. */
        void run() throws IOException;
    }

    /** Выполняет действие интерфейса с обработкой ошибок. */
    static void run(Window owner, String operation, Action action) {
        try {
            action.run();
        } catch (IOException | RuntimeException failure) {
            reportFailure(owner, operation, failure);
        }
    }

    /** Ставит запрос в очередь и передаёт результат обработчику JavaFX. */
    <T> Task<T> runDb(String operation, Callable<T> query, Consumer<T> render) {
        return runDb(operation, query, render, () -> {});
    }

    /** Вызывает завершение после отображения результата, ошибки или отмены чтения. */
    <T> Task<T> runDb(String operation, Callable<T> query, Consumer<T> render, Runnable finished) {
        Task<T> task = new Task<>() {
            /** Выполняет операцию с SQLite в рабочем потоке. */
            @Override
            protected T call() throws Exception {
                return query.call();
            }
        };
        task.setOnSucceeded(event -> {
            try {
                if (owner.isShowing()) {
                    run(owner, operation, () -> render.accept(task.getValue()));
                }
            } finally {
                finished.run();
            }
        });
        task.setOnFailed(event -> {
            try {
                reportFailure(owner, operation, task.getException());
            } finally {
                finished.run();
            }
        });
        task.setOnCancelled(event -> finished.run());
        databaseQueue.execute(task);
        return task;
    }

    /** Отбрасывает ненужное чтение. Уже начатый запрос завершится в своей очереди. */
    static void cancelRead(Task<?> task) {
        if (task != null) {
            task.cancel(false);
        }
    }

    /** Создаёт кнопку, защищённую обработчиком ошибок интерфейса. */
    Button button(String title, Action action) {
        Button button = new Button(title);
        button.setOnAction(event -> run(owner, title, action));
        return button;
    }

    /** Записывает причину сбоя и показывает сообщение, пока окно открыто. */
    private static void reportFailure(Window owner, String operation, Throwable failure) {
        String message;
        if (failure instanceof IllegalArgumentException) {
            LOG.warn("Некорректные данные при операции «{}»", operation);
            message = failure.getMessage();
        } else if (failure instanceof CharacterCodingException) {
            LOG.warn("Неподдерживаемая кодировка файла при операции «{}»", operation);
            message = "Сохраните файл списка студентов в кодировке UTF-8.";
        } else if (failure instanceof IOException) {
            LOG.error("Не удалось прочитать файл при операции «{}»", operation, failure);
            message = "Не удалось прочитать файл. Проверьте, что он доступен.";
        } else if (failure instanceof SQLException sql && isLocked(sql)) {
            LOG.warn("SQLite занят при операции «{}»", operation, failure);
            message = "База данных занята. Повторите операцию после снятия блокировки.";
        } else {
            LOG.error("Сбой при операции «{}»", operation, failure);
            message = "Не удалось выполнить операцию «" + operation + "». Подробности в журнале.";
        }
        if (owner.isShowing()) {
            Dialogs.error(owner, message);
        }
    }

    /** Распознаёт основные и расширенные коды занятости SQLite. */
    private static boolean isLocked(SQLException failure) {
        int code = failure.getErrorCode() & 0xFF;
        return code == SQLiteErrorCode.SQLITE_BUSY.code || code == SQLiteErrorCode.SQLITE_LOCKED.code;
    }
}
