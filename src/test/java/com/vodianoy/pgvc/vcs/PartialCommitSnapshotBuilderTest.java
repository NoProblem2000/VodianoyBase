package com.vodianoy.pgvc.vcs;

import com.vodianoy.pgvc.diff.ChangeItem;
import com.vodianoy.pgvc.diff.ChangeType;
import com.vodianoy.pgvc.diff.ObjectType;
import com.vodianoy.pgvc.diff.SchemaDiffResult;
import com.vodianoy.pgvc.model.schema.ConstraintModel;
import com.vodianoy.pgvc.model.schema.ConstraintType;
import com.vodianoy.pgvc.model.schema.DatabaseSnapshot;
import com.vodianoy.pgvc.model.schema.TableModel;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PartialCommitSnapshotBuilderTest {

    /**
     * A linked environment may have a HEAD snapshot from another database. OIDs are then not comparable and may
     * collide with unrelated live objects - the builder must match base objects by name only.
     */
    @Test
    void foreignOidCollisionDoesNotPickTheWrongHeadTable() {
        ConstraintModel headConstraint = ConstraintModel.builder()
                .oid(300).name("fk").type(ConstraintType.FOREIGN_KEY)
                .definition("FOREIGN KEY (parent_id) REFERENCES sales.parent(id) ON DELETE RESTRICT")
                .validated(true).build();
        ConstraintModel liveConstraint = ConstraintModel.builder()
                .oid(500).name("fk").type(ConstraintType.FOREIGN_KEY)
                .definition("FOREIGN KEY (parent_id) REFERENCES sales.parent(id) ON DELETE CASCADE")
                .validated(true).build();

        TableModel wrongHeadTable = TableModel.builder()
                .oid(100).schemaName("other").name("wrong").build();
        TableModel headTable = TableModel.builder()
                .oid(200).schemaName("sales").name("target")
                .constraints(new LinkedHashMap<>(Map.of("fk", headConstraint)))
                .build();
        Map<String, TableModel> headTables = new LinkedHashMap<>();
        headTables.put("other.wrong", wrongHeadTable);
        headTables.put("sales.target", headTable);
        DatabaseSnapshot head = DatabaseSnapshot.builder()
                .sourceDatabaseId("sys:db1@dev")
                .tables(headTables)
                .build();

        // The live table's OID (100) equals the OID of an unrelated HEAD table, not of HEAD's sales.target (200).
        TableModel liveTable = TableModel.builder()
                .oid(100).schemaName("sales").name("target")
                .constraints(new LinkedHashMap<>(Map.of("fk", liveConstraint)))
                .build();
        DatabaseSnapshot live = DatabaseSnapshot.builder()
                .sourceDatabaseId("sys:db2@replica")
                .tables(new LinkedHashMap<>(Map.of("sales.target", liveTable)))
                .build();

        ChangeItem change = ChangeItem.builder()
                .id(0).changeType(ChangeType.MODIFIED).objectType(ObjectType.CONSTRAINT)
                .objectName("sales.target.fk").rootType(ObjectType.TABLE).rootName("sales.target")
                .details(headConstraint.getDefinition() + " -> " + liveConstraint.getDefinition())
                .pairKey("constraint:L500")
                .build();
        SchemaDiffResult diff = SchemaDiffResult.builder()
                .hasChanges(true).changes(List.of(change)).build();

        DatabaseSnapshot result = PartialCommitSnapshotBuilder.build(head, live, diff, Set.of());

        assertThat(result.getTables().get("sales.target").getConstraints().get("fk").getDefinition())
                .isEqualTo(headConstraint.getDefinition());
    }
}
