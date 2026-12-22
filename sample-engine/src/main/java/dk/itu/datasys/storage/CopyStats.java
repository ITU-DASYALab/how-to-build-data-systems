package dk.itu.datasys.storage;

/** What one COPY added to a table, and the version it committed. */
public record CopyStats(int version, int rowsCopied, int partitionsAdded) { }
