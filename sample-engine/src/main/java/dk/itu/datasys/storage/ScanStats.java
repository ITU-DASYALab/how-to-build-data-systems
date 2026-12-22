package dk.itu.datasys.storage;

/** How many partitions a select looked at, read, and pruned. */
public record ScanStats(int partitionsTotal, int partitionsRead, int partitionsPruned) { }
