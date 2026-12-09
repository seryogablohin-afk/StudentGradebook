package ru.gradebook;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Сохраняет список студентов из текста или CSV в одной транзакции SQLite. */
final class StudentImporter {
    private static final String GENERATED_ID_PREFIX = "local:";
    private static final Pattern SEMICOLON = csvPattern(';');
    private static final Pattern COMMA = csvPattern(',');
    private final Database database;

    /** Использует подключение приложения к SQLite. */
    StudentImporter(Database database) {
        this.database = database;
    }

    /** Определяет правила чтения списка студентов. */
    enum Format { TEXT, CSV }

    /** Содержит прочитанный текст и формат выбранного файла. */
    record FileContents(String text, Format format) {}

    /** Содержит число добавленных записей, повторов и ошибки строк. */
    record Result(int added, int duplicates, List<String> errors) {}

    /** Хранит разделитель и число колонок CSV, определённые по первой читаемой строке. */
    private record CsvLayout(Pattern delimiter, int columns) {}

    /** Содержит ФИО, группу и введённый номер зачётной книжки, если он указан. */
    private record StudentInput(String number, String name, String group) {}

    /** Читает TXT или CSV для предварительного просмотра в окне импорта. */
    static FileContents readFile(Path file) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        Format format;
        if (name.endsWith(".csv")) {
            format = Format.CSV;
        } else if (name.endsWith(".txt")) {
            format = Format.TEXT;
        } else {
            throw new IllegalArgumentException("Выберите файл TXT или CSV.");
        }
        String text = withoutBom(Files.readString(file, StandardCharsets.UTF_8));
        if (text.isBlank()) {
            throw new IllegalArgumentException("Файл со списком студентов пуст.");
        }
        return new FileContents(text, format);
    }

    /** Импортирует ФИО или вставленные колонки с номерами зачёток в выбранную группу. */
    Result importList(String group, String text) throws SQLException {
        return importList(group, text, Format.TEXT);
    }

    /** Импортирует текст, используя указанную группу для строк без группы. */
    Result importList(String group, String text, Format format) throws SQLException {
        String groupName = group.strip();
        String input = withoutBom(text);
        if (input.isBlank() || (format == Format.TEXT && groupName.isBlank())) {
            throw new IllegalArgumentException("Укажите группу и введите список студентов.");
        }
        List<String> lines = input.lines().toList();
        CsvLayout csv = format == Format.CSV ? csvLayout(lines) : null;
        return database.transaction(() -> saveRows(groupName, lines, csv));
    }

    /** Сохраняет строки и возвращает сообщения об ошибках с номерами строк. */
    private Result saveRows(String group, List<String> lines, CsvLayout csv) throws SQLException {
        List<String> errors = new ArrayList<>();
        int added = 0;
        int duplicates = 0;
        boolean first = true;
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            if (line.isBlank()) {
                continue;
            }
            List<String> fields = csv == null ? List.of(line.split("\t", -1)) : csvFields(csv.delimiter(), line);
            boolean header = first && csv != null && fields.size() == csv.columns() && isHeader(fields);
            first = false;
            if (header) {
                continue;
            }
            if (csv != null && fields.size() != csv.columns()) {
                errors.add("Строка " + (index + 1) + " не совпадает с форматом колонок CSV.");
                continue;
            }
            StudentInput row;
            try {
                row = parse(group, fields, csv != null);
            } catch (IllegalArgumentException invalid) {
                errors.add("Строка " + (index + 1) + " " + invalid.getMessage());
                continue;
            }
            if (insertStudent(row)) {
                added++;
            } else {
                duplicates++;
            }
        }
        return new Result(added, duplicates, List.copyOf(errors));
    }

    /** Проверяет поля и подставляет группу из формы, если она отсутствует в строке. */
    private static StudentInput parse(String defaultGroup, List<String> fields, boolean csv) {
        if (fields.isEmpty() || fields.size() > (csv ? 3 : 2)) {
            throw new IllegalArgumentException(csv ? "должна содержать ФИО либо колонки номера, ФИО и группы."
                : "должна содержать ФИО или две колонки: номер зачётки и ФИО.");
        }
        String number = fields.size() > 1 ? fields.get(0).strip() : "";
        String name = fields.get(fields.size() == 1 ? 0 : 1).replaceAll("(?U)\\s+", " ").strip();
        String group = fields.size() == 3 && !fields.get(2).isBlank() ? fields.get(2).strip() : defaultGroup;
        if (name.isBlank() || number.startsWith(GENERATED_ID_PREFIX)) {
            throw new IllegalArgumentException("должна содержать ФИО и корректный номер зачётки, если он указан.");
        }
        if (group.isBlank()) {
            throw new IllegalArgumentException("требует указать группу в списке или в форме импорта.");
        }
        return new StudentInput(number, name, group);
    }

    /** Добавляет студента и при необходимости группу. Повторный номер или ФИО без номера пропускается. */
    private boolean insertStudent(StudentInput student) throws SQLException {
        boolean noNumber = student.number().isEmpty();
        String id = noNumber ? GENERATED_ID_PREFIX + UUID.randomUUID() : student.number();
        database.update("""
            INSERT INTO groups(name)
            SELECT ? WHERE NOT EXISTS (SELECT 1 FROM students WHERE id = ?)
            ON CONFLICT(name) DO NOTHING
            """, student.group(), id);
        return database.update("""
            INSERT INTO students(id, name, grp)
            SELECT ?, ?, ?
            WHERE ? = 0 OR NOT EXISTS (SELECT 1 FROM students WHERE grp = ? AND name = ?)
            ON CONFLICT(id) DO NOTHING
            """, id, student.name(), student.group(), noNumber ? 1 : 0, student.group(), student.name()) == 1;
    }

    /** Создаёт шаблон для одной, двух или трёх колонок CSV, включая кавычки. */
    private static Pattern csvPattern(char separator) {
        String field = "(?:[ \t]*+\"((?:[^\"]|\"\")*+)\"[ \t]*+|([^\"" + separator + "]*+))";
        return Pattern.compile(field + "(?:" + separator + field + "(?:" + separator + field + ")?)?");
    }

    /** Определяет разделитель и число колонок первой читаемой строки CSV. */
    private static CsvLayout csvLayout(List<String> lines) {
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            List<String> semicolon = csvFields(SEMICOLON, line);
            List<String> comma = csvFields(COMMA, line);
            if (isHeader(semicolon) || semicolon.size() > 1 && semicolon.size() >= comma.size()) {
                return new CsvLayout(SEMICOLON, semicolon.size());
            }
            if (!comma.isEmpty()) {
                return new CsvLayout(COMMA, comma.size());
            }
        }
        return new CsvLayout(COMMA, 1);
    }

    /** Разбирает поля одной строки CSV и разворачивает двойные кавычки. */
    private static List<String> csvFields(Pattern pattern, String line) {
        Matcher match = pattern.matcher(line);
        if (!match.matches()) {
            return List.of();
        }
        List<String> fields = new ArrayList<>(3);
        for (int index = 1; index <= match.groupCount(); index += 2) {
            String quoted = match.group(index);
            String plain = match.group(index + 1);
            if (quoted != null) {
                fields.add(quoted.replace("\"\"", "\""));
            } else if (plain != null) {
                fields.add(plain);
            }
        }
        return fields;
    }

    /** Распознаёт заголовки колонок на английском и русском. */
    private static boolean isHeader(List<String> fields) {
        List<String> columns = fields.stream().map(value -> value.strip().toLowerCase(Locale.ROOT)).toList();
        Set<String> names = Set.of("full_name", "фио");
        return switch (columns.size()) {
            case 1 -> names.contains(columns.get(0));
            case 2, 3 -> Set.of("student_id", "номер зачётки", "номер зачетки").contains(columns.get(0))
                && names.contains(columns.get(1))
                && (columns.size() == 2 || Set.of("group", "группа").contains(columns.get(2)));
            default -> false;
        };
    }

    /** Убирает начальный маркер BOM, который встречается в файлах UTF-8 из Excel. */
    private static String withoutBom(String text) {
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    /** Возвращает номер зачётной книжки или прочерк для записи с внутренним идентификатором. */
    static String recordNumber(String id) {
        return id.startsWith(GENERATED_ID_PREFIX) ? "—" : id;
    }
}
