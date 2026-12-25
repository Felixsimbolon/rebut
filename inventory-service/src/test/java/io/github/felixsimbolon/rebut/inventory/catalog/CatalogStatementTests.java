package io.github.felixsimbolon.rebut.inventory.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Statements put together from pieces, read without a database. */
class CatalogStatementTests {

    @Test
    void theCategoryUpdateKeepsReturningApartFromItsColumns() {
        assertThat(CatalogRepository.UPDATE_CATEGORY).containsPattern("\\sRETURNING c\\.id, ");
    }
}
