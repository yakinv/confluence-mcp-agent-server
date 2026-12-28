package org.example.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class TemplateRootIdTest {
    @ParameterizedTest
    @ValueSource(strings = {"900", "00900", "  000900\t"})
    void normalizesBeforeComparingOrBuildingUrls(String value) {
        assertEquals("900", TemplateRootId.require(value));
    }

    @Test
    void preservesSignificantDigitsBeyondLongRange() {
        assertEquals("123456789012345678901", TemplateRootId.require("00123456789012345678901"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "\t"})
    void missingSettingNamesTheCorrectEnvironmentVariable(String value) {
        assertNull(TemplateRootId.normalizeOrNull(value));
        String setting = "CONFLUENCE_TEST_TEMPLATES_ROOT_ID";
        var error = assertThrows(IllegalStateException.class, () -> TemplateRootId.require(value, setting));
        assertTrue(error.getMessage().contains(setting));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "000", "-1", "+1", "12 34", "0.1", "abc", "１２３"})
    void rejectsNonPositiveOrNonDecimalIds(String value) {
        assertNull(TemplateRootId.normalizeOrNull(value));
        assertThrows(IllegalArgumentException.class, () -> TemplateRootId.require(value));
    }
}
