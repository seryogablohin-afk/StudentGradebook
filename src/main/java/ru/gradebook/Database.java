package ru.gradebook;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Открывает базу SQLite и управляет ресурсами JDBC. */
final class Database implements AutoCloseable {
    private static final List<String> SCHEMA = List.of(
        "CREATE TABLE IF NOT EXISTS groups (name TEXT PRIMARY KEY NOT NULL)",
        """
        CREATE TABLE IF NOT EXISTS students (
            id TEXT PRIMARY KEY NOT NULL,
            name TEXT NOT NULL,
            grp TEXT NOT NULL REFERENCES groups(name)
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS subjects (
            id INTEGER PRIMARY KEY,
            grp TEXT NOT NULL REFERENCES groups(name),
            name TEXT NOT NULL,
            UNIQUE (grp, name)
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS lessons (
            id INTEGER PRIMARY KEY,
            subject INTEGER NOT NULL REFERENCES subjects(id),
            day TEXT NOT NULL,
            title TEXT NOT NULL,
            UNIQUE (subject, day, title)
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS works (
            id INTEGER PRIMARY KEY,
            subject INTEGER NOT NULL REFERENCES subjects(id),
            title TEXT NOT NULL,
            UNIQUE (subject, title)
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS attendance (
            lesson INTEGER NOT NULL REFERENCES lessons(id),
            student TEXT NOT NULL REFERENCES students(id),
            present INTEGER NOT NULL CHECK (present IN (0, 1)),
            PRIMARY KEY (lesson, student)
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS defenses (
            work INTEGER NOT NULL REFERENCES works(id),
            student TEXT NOT NULL REFERENCES students(id),
            defended INTEGER NOT NULL CHECK (defended IN (0, 1)),
            PRIMARY KEY (work, student)
        )
        """,
        "CREATE INDEX IF NOT EXISTS students_by_group ON students(grp, name, id)"
    );

    private final Connection connection;

    /** Открывает файл базы и при необходимости создаёт таблицы журнала. */
    Database(Path file) throws SQLException {
        connection = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
        try {
            update("PRAGMA foreign_keys = ON");
            query("PRAGMA busy_timeout = 3000", row -> row.getInt(1));
            transaction(() -> {
                for (String sql : SCHEMA) {
                    update(sql);
                }
                return null;
            });
        } catch (SQLException | RuntimeException failure) {
            closeAfterFailure(failure);
            throw failure;
        }
    }

    /** Выполняет SQL-команду с параметрами и возвращает число изменённых записей. */
    int update(String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = prepare(sql, parameters)) {
            return statement.executeUpdate();
        }
    }

    /** Читает строки результата и преобразует их в объекты перед закрытием запроса. */
    <T> List<T> query(String sql, RowMapper<T> mapper, Object... parameters) throws SQLException {
        try (PreparedStatement statement = prepare(sql, parameters);
             ResultSet result = statement.executeQuery()) {
            List<T> rows = new ArrayList<>();
            while (result.next()) {
                rows.add(mapper.map(result));
            }
            return rows;
        }
    }

    /** Подготавливает запрос и привязывает параметры по порядку. */
    private PreparedStatement prepare(String sql, Object[] parameters) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            for (int index = 0; index < parameters.length; index++) {
                statement.setObject(index + 1, parameters[index]);
            }
            return statement;
        } catch (SQLException failure) {
            try {
                statement.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    /** Фиксирует все изменения операции вместе или откатывает их при ошибке. */
    <T> T transaction(SqlWork<T> work) throws SQLException {
        connection.setAutoCommit(false);
        T result;
        try {
            result = work.run();
            connection.commit();
        } catch (SQLException | RuntimeException failure) {
            rollback(failure);
            throw failure;
        }
        connection.setAutoCommit(true);
        return result;
    }

    /** Откатывает изменения и закрывает подключение, если восстановить его не удалось. */
    private void rollback(Exception failure) {
        try {
            connection.rollback();
            connection.setAutoCommit(true);
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
            closeAfterFailure(failure);
        }
    }

    /** Закрывает подключение, сохраняя исходную причину сбоя. */
    private void closeAfterFailure(Exception failure) {
        try {
            close();
        } catch (SQLException closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }

    /** Освобождает подключение к SQLite. */
    @Override
    public void close() throws SQLException {
        connection.close();
    }

    /** Преобразует текущую строку результата запроса в объект. */
    @FunctionalInterface
    interface RowMapper<T> {
        /** Читает текущую строку. */
        T map(ResultSet row) throws SQLException;
    }

    /** Операция, выполняемая в пределах транзакции. */
    @FunctionalInterface
    interface SqlWork<T> {
        /** Выполняет запросы и возвращает результат операции. */
        T run() throws SQLException;
    }
}
