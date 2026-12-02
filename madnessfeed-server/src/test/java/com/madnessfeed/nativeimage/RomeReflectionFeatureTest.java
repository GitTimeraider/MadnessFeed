package com.madnessfeed.nativeimage;

import com.rometools.modules.mediarss.MediaEntryModule;
import com.rometools.opml.feed.opml.Opml;
import com.rometools.rome.feed.CopyFrom;
import com.rometools.rome.feed.synd.SyndCategoryImpl;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

class RomeReflectionFeatureTest {

    @Test
    void findsRomeClassesOnTheClassPath() {
        List<Path> classPath =
                Stream.of(CopyFrom.class, MediaEntryModule.class, Opml.class, String.class)
                        .map(RomeReflectionFeatureTest::location)
                        .filter(p -> p != null)
                        .toList();

        Collection<String> classNames = RomeReflectionFeature.findClassNames(classPath);

        Assertions.assertTrue(classNames.contains(CopyFrom.class.getName()));
        Assertions.assertTrue(classNames.contains(SyndCategoryImpl.class.getName()));
        Assertions.assertTrue(classNames.contains(MediaEntryModule.class.getName()));
        Assertions.assertTrue(classNames.contains(Opml.class.getName()));
        Assertions.assertTrue(classNames.stream().allMatch(c -> c.startsWith("com.rometools.")));
        Assertions.assertTrue(classNames.size() > 300, "found " + classNames.size());
    }

    private static Path location(Class<?> clazz) {
        if (clazz.getProtectionDomain().getCodeSource() == null) {
            return null;
        }
        try {
            return Path.of(clazz.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
