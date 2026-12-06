// SPDX-License-Identifier: Apache-2.0
package me.ahoy.kiosk.plugins.bookorbit;

/** One finished book, as the BookOrbit query returns it. */
final class Book {
    final long id;
    final String title;
    final String authors;
    /** The day the read finished, as YYYY-MM-DD, or null when BookOrbit has no finish date. */
    final String finishedAt;
    final boolean hasCover;
    final String coverVersion;

    Book(long id, String title, String authors, String finishedAt, boolean hasCover, String coverVersion) {
        this.id = id;
        this.title = title;
        this.authors = authors;
        this.finishedAt = finishedAt;
        this.hasCover = hasCover;
        this.coverVersion = coverVersion;
    }

    /** The cache key that changes when BookOrbit replaces the cover art. */
    String coverKey() {
        return id + "@" + coverVersion;
    }
}
