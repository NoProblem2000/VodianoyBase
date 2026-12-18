package com.vodianoy.pgvc.diff;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ViewDefinitionComparatorTest {

    @Test
    void ignoresColumnQualifiersDroppedByThePostgres16Deparser() {
        String pg14 = """
                SELECT t.id,
                    t.name,
                    t.amount
                   FROM sales.orders t
                  WHERE (t.amount > 0)
                  ORDER BY t.id;
                """;
        String pg17 = """
                SELECT id,
                    name,
                    amount
                   FROM sales.orders t
                  WHERE (amount > 0)
                  ORDER BY id;
                """;
        assertTrue(ViewDefinitionComparator.equivalent(pg14, pg17));
    }

    @Test
    void ignoresQualifiersInAggregatesCastsAndGrouping() {
        String pg14 = """
                SELECT t.kind,
                    sum(t.amount) AS total,
                    pg_catalog.lower(t.name) AS lower_name,
                    max(t.created_at::text) AS last_created
                   FROM sales.orders t
                  GROUP BY t.kind, t.name
                  HAVING (sum(t.amount) > 0)
                  ORDER BY t.kind;
                """;
        String pg17 = """
                SELECT kind,
                    sum(amount) AS total,
                    pg_catalog.lower(name) AS lower_name,
                    max(created_at::text) AS last_created
                   FROM sales.orders t
                  GROUP BY kind, name
                  HAVING (sum(amount) > 0)
                  ORDER BY kind;
                """;
        assertTrue(ViewDefinitionComparator.equivalent(pg14, pg17));
    }

    @Test
    void ignoresQualifiersInJoinConditionsAndParenthesizedFromTrees() {
        String pg14 = """
                SELECT c.id,
                    o.amount
                   FROM (sales.customers c
                     JOIN sales.orders o ON ((c.id = o.customer_id)))
                  WHERE ((c.active = true) AND (o.amount > 0));
                """;
        String pg17 = """
                SELECT c.id,
                    o.amount
                   FROM (sales.customers c
                     JOIN sales.orders o ON ((c.id = o.customer_id)))
                  WHERE ((active = true) AND (amount > 0));
                """;
        assertTrue(ViewDefinitionComparator.equivalent(pg14, pg17));
    }

    @Test
    void ignoresQualifiersInSubqueriesAndSpecialFromExpressions() {
        String pg14 = """
                SELECT t.id,
                    (SELECT max(o.amount) FROM sales.orders o WHERE o.customer_id = t.id) AS max_amount,
                    EXTRACT(year FROM t.created_at) AS created_year
                   FROM sales.customers t;
                """;
        String pg17 = """
                SELECT id,
                    (SELECT max(amount) FROM sales.orders o WHERE o.customer_id = t.id) AS max_amount,
                    EXTRACT(year FROM created_at) AS created_year
                   FROM sales.customers t;
                """;
        assertTrue(ViewDefinitionComparator.equivalent(pg14, pg17));
    }

    @Test
    void ignoresStarQualifierAndQuotedIdentifiers() {
        assertTrue(ViewDefinitionComparator.equivalent(
                "SELECT t.* FROM public.orders t",
                "SELECT * FROM public.orders t"));
        assertTrue(ViewDefinitionComparator.equivalent(
                "SELECT \"T\".\"Col\" FROM public.\"T\"",
                "SELECT \"Col\" FROM public.\"T\""));
    }

    @Test
    void whitespaceAndKeywordCaseAreNotSignificant() {
        assertTrue(ViewDefinitionComparator.equivalent(
                "SELECT t.a,   t.b\n  FROM public.t t",
                "select a,\n  b from public.t t"));
    }

    @Test
    void aDifferentQualifierIsARealChange() {
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT a.id FROM a JOIN b ON (a.id = b.id)",
                "SELECT b.id FROM a JOIN b ON (a.id = b.id)"));
    }

    @Test
    void relationQualifiersAndSchemasAreNotIgnored() {
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT t.a FROM sales.t t",
                "SELECT t.a FROM archive.t t"));
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT a FROM public.t",
                "SELECT a FROM t"));
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT t.a FROM sales.t t",
                "SELECT t.a FROM t"));
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT other.a FROM public.t t",
                "SELECT a FROM public.t t"));
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT pg_catalog.lower(t.name) FROM public.t t",
                "SELECT lower(name) FROM public.t t"));
    }

    @Test
    void realExpressionChangesAreNotHidden() {
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT t.a FROM public.t t",
                "SELECT t.b FROM public.t t"));
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT a + b FROM public.t",
                "SELECT (a + b) FROM public.t"));
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT a + b * c FROM public.t",
                "SELECT (a + b) * c FROM public.t"));
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT t.name FROM public.t t",
                "SELECT upper(t.name) FROM public.t t"));
    }

    @Test
    void stringLiteralsAreKeptVerbatim() {
        assertFalse(ViewDefinitionComparator.equivalent(
                "SELECT 't.a'::text AS x FROM public.t t",
                "SELECT 'a'::text AS x FROM public.t t"));
    }
}
