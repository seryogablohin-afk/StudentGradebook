package ru.gradebook;

import javafx.application.Application;

/** Точка входа для запуска из JAR и IntelliJ IDEA. */
public final class Launcher {
    /** Запрещает создание экземпляров класса запуска. */
    private Launcher() {}

    /** Запускает JavaFX; первый аргумент может задавать путь к базе данных. */
    public static void main(String[] args) {
        Application.launch(GradebookApp.class, args);
    }
}
