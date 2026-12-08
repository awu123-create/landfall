package com.landfall.common.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class SqlPatternsTest {

    @Test
    void containsIlike_returnsNullForNullOrBlankKeyword() {
        assertNull(SqlPatterns.containsIlike(null));
        assertNull(SqlPatterns.containsIlike(""));
        assertNull(SqlPatterns.containsIlike("   \t "));
    }

    @Test
    void containsIlike_stripsWhitespaceAndEscapesIlikeWildcards() {
        assertEquals("%abc%", SqlPatterns.containsIlike("  abc "));
        assertEquals("%a\\%b%", SqlPatterns.containsIlike("a%b"));
        assertEquals("%a\\_b%", SqlPatterns.containsIlike("a_b"));
        assertEquals("%a\\\\b%", SqlPatterns.containsIlike("a\\b"));
    }
}
