package examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

class AppRookClassLoaderTest {

    public static final class Fixture {
        public static String greeting() {
            return "hello";
        }
    }

    @Test
    void bothNamesDefineTheSameLocalBytecodeWithSeparateIdentities() throws Exception {
        String name = Fixture.class.getName();
        Path root = Path.of(Fixture.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String file = root.resolve(name.replace('.', '/') + ".class").toString();
        var previous = new WiClassLoader();
        WiClassLoader current = new AppRookClassLoader();

        Class<?> oldType = previous.loadClass(file, name);
        Class<?> newType = current.loadClass(file, name);

        assertSame(previous, oldType.getClassLoader());
        assertSame(current, newType.getClassLoader());
        assertNotSame(oldType, newType);
        assertEquals("hello", oldType.getMethod("greeting").invoke(null));
        assertEquals("hello", newType.getMethod("greeting").invoke(null));
        assertThrows(LinkageError.class, () -> current.loadClass(file, name));
        assertSame(WiClassLoader.class,
                AppRookClassLoader.class.getMethod("loadClass", String.class, String.class).getDeclaringClass());
    }
}
