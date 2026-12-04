package com.approok.core.documentation;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Live documentation providers scoped to the listeners of one application context. */
public final class ChannelSources {

    /** Creates an empty registry of channel documentation sources. */
    public ChannelSources() {
    }
    /**
     * The binding distinguishes listeners or queue workers with the same logical address.
     *
     * @param protocol the network protocol or traffic category
     * @param binding the listener binding details
     * @param operation the operation name
     * @param address the address to inspect
     * @param document the documentation attached to the route or handler
     */
    public record Entry(String protocol, String binding, String operation, String address, ChannelDocument document) {}

    private final Set<Supplier<Stream<Entry>>> providers = new CopyOnWriteArraySet<>();

    /**
     * Registers a live source and returns its listener-close action.
     *
     * @param provider the source that supplies entries to the registry
     * @return a callback that removes this supplier from the registry
     */
    public Runnable register(Supplier<Stream<Entry>> provider) {
        providers.add(provider);
        return () -> providers.remove(provider);
    }

    /**
     * Returns current documents, including changes made after a listener started.
     *
     * @return the entries currently supplied by the registered sources
     */
    public List<Entry> snapshot() { return providers.stream().flatMap(Supplier::get).toList(); }
}
