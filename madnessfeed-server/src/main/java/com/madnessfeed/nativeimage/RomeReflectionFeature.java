package com.madnessfeed.nativeimage;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeReflection;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Registers every ROME class for reflection in the native image, with all its public methods and
 * constructors.
 *
 * <p>ROME relies heavily on reflection: {@code ToStringBean}, {@code EqualsBean} and {@code
 * CloneableBean} call every getter and setter returned by {@link Class#getMethods()}, including the
 * ones inherited from interfaces (e.g. {@code CopyFrom.getInterface()}), and parsers, modules and
 * converters are instantiated from {@code rome.properties}. Listing these classes by hand is never
 * complete: since GraalVM 25, calling a method that was not registered throws a {@code
 * MissingReflectionRegistrationError} at runtime, and every feed using a different part of ROME
 * failed to refresh.
 *
 * <p>Enabled with {@code --features} in {@code
 * META-INF/native-image/madnessfeed/native-image.properties}. Only runs while building the native
 * image.
 */
public class RomeReflectionFeature implements Feature {

    static final String PACKAGE_PREFIX = "com/rometools/";

    @Override
    public String getDescription() {
        return "Registers ROME classes for reflection";
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        int registered = 0;
        for (String className : findClassNames(access.getApplicationClassPath())) {
            Class<?> clazz = access.findClassByName(className);
            if (clazz != null && register(clazz)) {
                registered++;
            }
        }
        System.out.println(
                "[madnessfeed] registered " + registered + " ROME classes for reflection");
    }

    private static boolean register(Class<?> clazz) {
        try {
            Method[] methods = clazz.getMethods();
            Constructor<?>[] constructors = clazz.getConstructors();

            RuntimeReflection.register(clazz);
            RuntimeReflection.registerAllMethods(clazz);
            RuntimeReflection.registerAllConstructors(clazz);
            RuntimeReflection.register(methods);
            RuntimeReflection.register(constructors);
            return true;
        } catch (LinkageError e) {
            // a class referencing an optional dependency that is not on the classpath
            return false;
        }
    }

    /** Names of the ROME classes found in the jars and directories of the classpath */
    static Collection<String> findClassNames(List<Path> classPath) {
        Collection<String> classNames = new TreeSet<>();
        for (Path path : classPath) {
            List<String> entries =
                    Files.isDirectory(path) ? directoryEntries(path) : jarEntries(path);
            for (String entry : entries) {
                if (entry.startsWith(PACKAGE_PREFIX)
                        && entry.endsWith(".class")
                        && !entry.endsWith("module-info.class")) {
                    classNames.add(
                            entry.substring(0, entry.length() - ".class".length())
                                    .replace('/', '.'));
                }
            }
        }
        return classNames;
    }

    private static List<String> jarEntries(Path jar) {
        if (!Files.isRegularFile(jar) || !jar.toString().endsWith(".jar")) {
            return List.of();
        }

        try (JarFile jarFile = new JarFile(jar.toFile())) {
            return jarFile.stream().map(JarEntry::getName).toList();
        } catch (IOException e) {
            throw new UncheckedIOException("unable to read " + jar, e);
        }
    }

    private static List<String> directoryEntries(Path directory) {
        List<String> entries = new ArrayList<>();
        try (var stream = Files.walk(directory)) {
            stream.filter(Files::isRegularFile)
                    .forEach(f ->
                            entries.add(directory.relativize(f).toString().replace('\\', '/')));
        } catch (IOException e) {
            throw new UncheckedIOException("unable to read " + directory, e);
        }
        return entries;
    }
}
