# AppRook package migration

## Upgrading from the WiLabs packages

Recompile consumers against the new imports. The Maven artifact is `com.approok:approok-core:0.1.0` in the current reactor. Install or deploy the matching artifacts for the entire application. The discovery factory accepts the previous fully qualified names of the built-in TCP and HTTP discovery classes as configuration values.

The cache journal reader maps WiLabs class descriptors to the corresponding AppRook classes. This includes queued messages recovered from the journal. The [legacy journal test](../src/test/java/com/approok/cache/LegacyCacheJournalTest.java) replays a journal written with the old Java packages, checks a serialized entry, document, enum array and queued message, then appends and reopens the journal. Application-defined cache values still require compatible application classes.

Schedule a coordinated cluster restart. The live message and cache metadata formats still use Java class names, so deploy the same build to every node. Before restarting, quiesce writes, stop the old nodes and back up the cache journals. Start the upgraded nodes and verify journal recovery, topology, and delivery of pending replication messages. For rollback, stop the new nodes and restore the saved journals with the old application. Preserve any writes made since the backup if rollback must retain them.
