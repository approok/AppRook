package com.approok.cache;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import org.apache.commons.lang3.SerializationException;

/**
 * Reads trusted local cache journal records, including descriptors written
 * before the AppRook package migration.
 */
final class CacheJournalInput extends ObjectInputStream {
    private CacheJournalInput(byte[] bytes) throws IOException {
        super(new ByteArrayInputStream(bytes));
    }

    @SuppressWarnings("unchecked")
    static <T> T deserialize(byte[] bytes) {
        try (var input = new CacheJournalInput(bytes)) {
            return (T) input.readObject();
        } catch (IOException | ClassNotFoundException exception) {
            throw new SerializationException(exception);
        }
    }

    @Override
    protected Class<?> resolveClass(ObjectStreamClass descriptor) throws IOException, ClassNotFoundException {
        try {
            return super.resolveClass(descriptor);
        } catch (ClassNotFoundException missing) {
            String name = descriptor.getName();
            int componentStart = name.lastIndexOf('[') + 1;
            boolean array = componentStart > 0;
            if (array && name.charAt(componentStart) != 'L') {
                throw missing;
            }
            if (array) {
                componentStart++;
            }
            String component = name.substring(componentStart);
            String target = relocatedComponent(component);
            if (target.equals(component)) {
                // Use the thread context loader for application-defined cache values.
                return Class.forName(name, false, Thread.currentThread().getContextClassLoader());
            }
            return Class.forName(name.substring(0, componentStart) + target, false,
                    CacheJournalInput.class.getClassLoader());
        }
    }

    private static String relocatedComponent(String component) {
        if (component.startsWith("com.wilabs.core.sll.")) {
            return "com.approok.core.tls." + component.substring("com.wilabs.core.sll.".length());
        }
        if (component.startsWith("com.wilabs.corerefrection.")) {
            return "com.approok.core.reflect." + component.substring("com.wilabs.corerefrection.".length());
        }
        if (component.startsWith("com.wilabs.core.") || component.startsWith("com.wilabs.cache.")) {
            return "com.approok." + component.substring("com.wilabs.".length());
        }
        return component;
    }
}
