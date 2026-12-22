package dk.itu.datasys.storage;

/**
 * What one DELETE did, and the version it left the table at. A partition counts as rewritten when it
 * actually lost a row; every other partition of the snapshot is carried over unchanged, including one
 * that survived pruning but held no matching row after all. A delete that rewrites nothing commits
 * nothing, so the version is then the one it read.
 */
public record DeleteStats(int version, int rowsDeleted, int partitionsRewritten, int partitionsCarried) { }
