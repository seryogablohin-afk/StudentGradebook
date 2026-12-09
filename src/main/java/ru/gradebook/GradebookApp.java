package ru.gradebook;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Управляет окном и единственным рабочим потоком SQLite. */
public final class GradebookApp extends Application {
    private static final Logger LOG = LogManager.getLogger(GradebookApp.class);
    private final ExecutorService databaseQueue = Executors.newSingleThreadExecutor();
    private Database database;
    private boolean ready;

    /** Конструктор приложения для загрузчика JavaFX. */
    public GradebookApp() {}

    /** Показывает окно и открывает базу в рабочем потоке. */
    @Override
    public void start(Stage stage) {
        var args = getParameters().getRaw();
        String filename = args.isEmpty() ? "gradebook.db" : args.get(0);
        stage.setScene(new Scene(new StackPane(new Label("Открытие базы данных…")), 920, 580));
        stage.setTitle("Учёт успеваемости студентов");
        stage.setMinWidth(800);
        stage.setMinHeight(440);
        stage.show();

        var actions = new FxActions(stage, databaseQueue);
        actions.runDb("Открытие базы данных", () -> openDatabase(filename),
            opened -> showGradebook(stage, opened, actions), () -> {
                if (!ready && stage.isShowing()) {
                    stage.close();
                }
            });
    }

    /** Открывает подключение в той же очереди, где будут выполняться запросы. */
    private Database openDatabase(String filename) throws SQLException {
        database = new Database(Path.of(filename));
        return database;
    }

    /** Подключает представления к общей очереди и показывает журнал. */
    private void showGradebook(Stage stage, Database opened, FxActions actions) {
        var repository = new GradebookRepository(opened);
        var view = new GradebookView(stage, repository, new StudentImporter(opened), new SummaryService(repository), actions);
        stage.getScene().setRoot(view.root());
        ready = true;
        LOG.info("Приложение запущено");
    }

    /** Ставит закрытие подключения после всех принятых запросов. */
    @Override
    public void stop() {
        databaseQueue.execute(this::closeDatabase);
        databaseQueue.shutdown();
    }

    /** Закрывает подключение в рабочем потоке SQLite. */
    private void closeDatabase() {
        if (database == null) {
            return;
        }
        try {
            database.close();
            LOG.info("Приложение закрыто");
        } catch (SQLException failure) {
            LOG.error("Не удалось закрыть базу данных", failure);
        }
    }
}
