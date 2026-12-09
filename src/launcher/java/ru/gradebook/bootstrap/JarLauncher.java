package ru.gradebook.bootstrap;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Запускает самостоятельный JAR с вложенными библиотеками JavaFX, SQLite и Log4j. */
public final class JarLauncher {
    private static final String LIBRARY_PREFIX = "runtime/";
    private static final Pattern JAVA_VERSION = Pattern.compile("^\"?(?:1\\.)?(\\d+)");

    /** Запрещает создание экземпляров загрузчика. */
    private JarLauncher() {}

    /** Запускает журнал и возвращает в консоль код завершения приложения. */
    public static void main(String[] args) {
        int status;
        try {
            status = launch(args);
        } catch (IOException | URISyntaxException | RuntimeException failure) {
            System.err.println("Не удалось запустить журнал. " + failure.getMessage());
            status = 1;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            status = 130;
        }
        if (status != 0) {
            System.exit(status);
        }
    }

    /** Извлекает библиотеки, запускает JVM приложения и освобождает временные файлы. */
    private static int launch(String[] args) throws IOException, URISyntaxException, InterruptedException {
        Path java = findJava();
        Path archive = Paths.get(JarLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path libraries = Files.createTempDirectory("student-gradebook-");
        libraries.toFile().deleteOnExit();
        try {
            extractLibraries(archive, libraries);
            Process application = new ProcessBuilder(command(java, archive, libraries, args)).inheritIO().start();
            Thread stopApplication = new Thread(application::destroy);
            Runtime.getRuntime().addShutdownHook(stopApplication);
            try {
                return application.waitFor();
            } finally {
                if (application.isAlive()) {
                    application.destroy();
                }
                Runtime.getRuntime().removeShutdownHook(stopApplication);
            }
        } finally {
            removeLibraries(libraries);
        }
    }

    /** Использует текущую JVM либо ищет JDK 17 в JAVA_HOME и каталоге IntelliJ IDEA. */
    private static Path findJava() throws IOException {
        if (feature(System.getProperty("java.specification.version")) >= 17) {
            return executable(Paths.get(System.getProperty("java.home")));
        }
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && homeFeature(Paths.get(javaHome)) >= 17) {
            return executable(Paths.get(javaHome));
        }
        Path ideaJdks = Paths.get(System.getProperty("user.home"), ".jdks");
        if (Files.isDirectory(ideaJdks)) {
            try (Stream<Path> homes = Files.list(ideaJdks)) {
                Optional<Path> java = homes.filter(home -> homeFeature(home) == 17)
                    .sorted().map(JarLauncher::executable).findFirst();
                if (java.isPresent()) {
                    return java.get();
                }
            }
        }
        throw new IOException("Требуется JDK 17 или новее. Укажите его каталог в JAVA_HOME.");
    }

    /** Проверяет версию Java по файлу release дистрибутива JDK. */
    private static int homeFeature(Path home) {
        if (!Files.isRegularFile(executable(home))) {
            return 0;
        }
        Properties release = new Properties();
        try (InputStream input = Files.newInputStream(home.resolve("release"))) {
            release.load(input);
            return feature(release.getProperty("JAVA_VERSION", ""));
        } catch (IOException failure) {
            return 0;
        }
    }

    /** Возвращает основную версию из строк 1.8, 17 и 17.0.2. */
    private static int feature(String version) {
        Matcher match = JAVA_VERSION.matcher(version);
        return match.find() ? Integer.parseInt(match.group(1)) : 0;
    }

    /** Возвращает путь к java для выбранной установки. */
    private static Path executable(Path home) {
        String binary = File.separatorChar == '\\' ? "java.exe" : "java";
        return home.resolve("bin").resolve(binary);
    }

    /** Копирует вложенные JAR из раздела runtime в уникальный временный каталог. */
    private static void extractLibraries(Path archive, Path libraries) throws IOException {
        try (JarFile jar = new JarFile(archive.toFile())) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (entry.getName().startsWith(LIBRARY_PREFIX)) {
                    copyLibrary(jar, entry, libraries);
                }
            }
        }
    }

    /** Извлекает только JAR, находящийся непосредственно в каталоге runtime. */
    private static void copyLibrary(JarFile jar, JarEntry entry, Path libraries) throws IOException {
        String filename = entry.getName().substring(LIBRARY_PREFIX.length());
        if (filename.endsWith(".jar") && filename.indexOf('/') < 0 && filename.indexOf('\\') < 0) {
            Path file = libraries.resolve(filename);
            file.toFile().deleteOnExit();
            try (InputStream input = jar.getInputStream(entry)) {
                Files.copy(input, file);
            }
        }
    }

    /** Формирует параметры JVM приложения и передаёт пользовательские аргументы. */
    private static List<String> command(Path java, Path archive, Path libraries, String[] args) throws IOException {
        List<String> modules = new ArrayList<>();
        List<String> classpath = new ArrayList<>();
        classpath.add(archive.toString());
        try (Stream<Path> files = Files.list(libraries)) {
            files.sorted().forEach(file -> {
                List<String> destination = file.getFileName().toString().startsWith("javafx-") ? modules : classpath;
                destination.add(file.toString());
            });
        }
        if (modules.isEmpty()) {
            throw new IOException("В архиве отсутствуют библиотеки JavaFX.");
        }
        List<String> command = new ArrayList<>(Arrays.asList(java.toString(),
            "--module-path", String.join(File.pathSeparator, modules), "--add-modules", "javafx.controls",
            "-cp", String.join(File.pathSeparator, classpath), "ru.gradebook.Launcher"));
        command.addAll(Arrays.asList(args));
        return command;
    }

    /** Удаляет извлечённые файлы после остановки дочерней JVM. */
    private static void removeLibraries(Path libraries) {
        try (Stream<Path> files = Files.list(libraries)) {
            files.forEach(path -> path.toFile().delete());
        } catch (IOException ignored) {
            // JVM повторит удаление файлов, зарегистрированных в deleteOnExit.
        }
        libraries.toFile().delete();
    }
}
