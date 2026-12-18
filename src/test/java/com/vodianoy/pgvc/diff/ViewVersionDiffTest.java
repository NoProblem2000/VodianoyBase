package com.vodianoy.pgvc.diff;

import com.vodianoy.pgvc.model.schema.DatabaseSnapshot;
import com.vodianoy.pgvc.model.schema.ViewModel;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ViewVersionDiffTest {

    private final SchemaDiffEngine engine = new SchemaDiffEngine();

    private static DatabaseSnapshot snapshot(String source, int serverVersion, String definition, String signature) {
        ViewModel view = ViewModel.builder()
                .oid(10).schemaName("public").name("v").definition(definition).signature(signature).populated(true)
                .build();
        Map<String, ViewModel> views = new LinkedHashMap<>();
        views.put(view.getQualifiedName(), view);
        return DatabaseSnapshot.builder()
                .sourceDatabaseId(source).serverVersion(serverVersion).views(views).build();
    }

    @Test
    void pg14ToPg17QualifierOnlyDifferenceIsNotAChange() {
        DatabaseSnapshot pg14 = snapshot("sys:1@prod", 140000,
                "SELECT t.c FROM sales.t t", "sig-1");
        DatabaseSnapshot pg17 = snapshot("sys:2@dev", 170000,
                "SELECT c FROM sales.t t", "sig-2");

        assertFalse(engine.diffAcrossEnvironments(pg14, pg17).isHasChanges());
    }

    @Test
    void pgUpgradeWithDifferentRuleSignatureButSameDefinitionIsNotAChange() {
        // pg_upgrade keeps the database identity/OID but the stored rewrite rule text (and its hash) is rewritten.
        DatabaseSnapshot pg14 = snapshot("sys:1@dev", 140000,
                "SELECT t.c FROM sales.t t", "md5-of-pg14-ruledef");
        DatabaseSnapshot pg17 = snapshot("sys:1@dev", 170000,
                "SELECT c FROM sales.t t", "md5-of-pg17-ruledef");

        assertFalse(engine.diff(pg14, pg17).isHasChanges());
    }

    @Test
    void realViewChangesAcrossVersionsAreStillDetected() {
        DatabaseSnapshot pg14 = snapshot("sys:1@prod", 140000,
                "SELECT t.c FROM sales.t t", "sig-1");
        DatabaseSnapshot pg17 = snapshot("sys:2@dev", 170000,
                "SELECT t.d FROM sales.t t", "sig-2");
        assertTrue(engine.diffAcrossEnvironments(pg14, pg17).isHasChanges());
    }

    @Test
    void aDifferentColumnQualifierIsStillAChange() {
        DatabaseSnapshot pg14 = snapshot("sys:1@prod", 140000,
                "SELECT a.id FROM a JOIN b ON (a.id = b.id)", "sig-1");
        DatabaseSnapshot pg17 = snapshot("sys:2@dev", 170000,
                "SELECT b.id FROM a JOIN b ON (a.id = b.id)", "sig-2");
        assertTrue(engine.diffAcrossEnvironments(pg14, pg17).isHasChanges());
    }

    @Test
    void sameVersionStillComparesTheDefinitionsStrictly() {
        DatabaseSnapshot pg17a = snapshot("sys:1@dev", 170000,
                "SELECT t.c FROM sales.t t", null);
        DatabaseSnapshot pg17b = snapshot("sys:2@test", 170000,
                "SELECT c FROM sales.t t", null);
        assertTrue(engine.diffAcrossEnvironments(pg17a, pg17b).isHasChanges());
    }
}
