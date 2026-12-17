package com.vodianoy.pgvc.vcs;

import com.vodianoy.pgvc.diff.ChangeItem;
import com.vodianoy.pgvc.diff.ChangeType;
import com.vodianoy.pgvc.diff.ObjectType;
import com.vodianoy.pgvc.diff.SchemaDiffResult;
import com.vodianoy.pgvc.model.schema.ColumnModel;
import com.vodianoy.pgvc.model.schema.ConstraintModel;
import com.vodianoy.pgvc.model.schema.DatabaseSnapshot;
import com.vodianoy.pgvc.model.schema.EnumTypeModel;
import com.vodianoy.pgvc.model.schema.ExtensionModel;
import com.vodianoy.pgvc.model.schema.FunctionModel;
import com.vodianoy.pgvc.model.schema.IndexModel;
import com.vodianoy.pgvc.model.schema.SequenceModel;
import com.vodianoy.pgvc.model.schema.TableModel;
import com.vodianoy.pgvc.model.schema.TriggerModel;
import com.vodianoy.pgvc.model.schema.ViewModel;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Builds the snapshot of a partial working-tree commit as HEAD + selected changes.
 *
 * <p>It starts from the live snapshot and puts back HEAD state for every unselected change using the snapshots and the
 * changes found by {@link com.vodianoy.pgvc.diff.SchemaDiffEngine} only. No SQL is executed: a partial commit only
 * records selected changes and must not take table locks, wait for lock_timeout or validate live data against the
 * changes the user leaves uncommitted.
 */
final class PartialCommitSnapshotBuilder {

    private PartialCommitSnapshotBuilder() {
    }

    static DatabaseSnapshot build(DatabaseSnapshot base, DatabaseSnapshot live, SchemaDiffResult full,
                                  Set<Integer> selected) {
        DatabaseSnapshot out = copySnapshot(live);
        List<ChangeItem> changes = full.getChanges();
        for (int i = 0; i < changes.size(); i++) {
            if (selected.contains(i)) {
                continue;
            }
            ChangeItem item = changes.get(i);
            if (isAccess(item)) {
                revertAccess(out, base, live, item);
                continue;
            }
            switch (item.getObjectType()) {
                case SCHEMA -> revertSchema(out, item);
                case TABLE, PARTITION -> revertTable(out, base, live, item);
                case COLUMN -> revertColumn(out, base, live, item);
                case CONSTRAINT -> revertConstraint(out, base, live, item);
                case INDEX -> revertIndex(out, base, live, item);
                case TRIGGER -> revertTrigger(out, base, live, item);
                case VIEW -> revertView(out, base, live, item);
                case SEQUENCE -> revertSequence(out, base, live, item);
                case FUNCTION, PROCEDURE -> revertFunction(out, base, live, item);
                case TYPE -> revertType(out, base, live, item);
                case EXTENSION -> revertExtension(out, base, item);
                case COMMENT -> revertComment(out, base, live, item);
                case DATA -> {
                    // Reference data is restored after all structural changes (see below).
                }
            }
        }
        for (int i = 0; i < changes.size(); i++) {
            ChangeItem item = changes.get(i);
            if (item.getObjectType() == ObjectType.DATA) {
                applyDataState(out, base, live, item, selected.contains(i));
            }
        }
        rekey(out);
        return out;
    }

    // ------------------------------------------------------------------ schemas and extensions

    private static void revertSchema(DatabaseSnapshot out, ChangeItem item) {
        switch (item.getChangeType()) {
            case ADDED -> out.getSchemas().remove(item.getObjectName());
            case DELETED -> {
                if (!out.getSchemas().contains(item.getObjectName())) {
                    out.getSchemas().add(item.getObjectName());
                }
            }
            default -> {
            }
        }
    }

    private static void revertExtension(DatabaseSnapshot out, DatabaseSnapshot base, ChangeItem item) {
        String name = item.getObjectName();
        switch (item.getChangeType()) {
            case ADDED -> out.getExtensions().remove(name);
            case DELETED -> {
                ExtensionModel extension = base.getExtensions().get(name);
                if (extension != null) {
                    out.getExtensions().put(name, extension.toBuilder().build());
                }
            }
            case MODIFIED -> {
                ExtensionModel extension = base.getExtensions().get(name);
                ExtensionModel staged = out.getExtensions().get(name);
                if (extension != null && staged != null) {
                    // Only the schema is compared for extensions; keep the live version (not a schema change).
                    staged.setSchemaName(extension.getSchemaName());
                }
            }
            default -> throw unsupported(item);
        }
    }

    // ------------------------------------------------------------------ tables

    private static void revertTable(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                    ChangeItem item) {
        if (item.getPairKey() != null && item.getPairKey().startsWith("table-recreate")) {
            revertTableRecreation(out, base, live, item);
            return;
        }
        TableModel liveTable = live.getTables().get(item.getRootName());
        TableModel baseTable = baseTableFor(base, liveTable, item.getRootName());
        switch (item.getChangeType()) {
            case ADDED -> {
                if (liveTable != null) {
                    removeTable(out, liveTable);
                } else {
                    out.getTables().remove(item.getRootName());
                }
            }
            case DELETED -> {
                if (baseTable == null) {
                    throw new IllegalStateException("Cannot restore deleted table from HEAD: " + item.getObjectName());
                }
                out.getTables().put(baseTable.getQualifiedName(), copyTable(baseTable));
            }
            case RENAMED -> {
                TableModel staged = stagedTableFor(out, liveTable, baseTable, item.getRootName());
                if (staged != null && baseTable != null) {
                    staged.setSchemaName(baseTable.getSchemaName());
                    staged.setName(baseTable.getName());
                }
            }
            case MODIFIED -> {
                if (item.getObjectType() == ObjectType.PARTITION) {
                    TableModel staged = stagedTableFor(out, liveTable, baseTable, item.getRootName());
                    if (staged != null && baseTable != null) {
                        staged.setParentTable(baseTable.getParentTable());
                        staged.setPartitionBoundExpr(baseTable.getPartitionBoundExpr());
                    }
                } else {
                    throw unsupported(item);
                }
            }
        }
    }

    private static void revertTableRecreation(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                              ChangeItem item) {
        TableModel liveRoot = live.getTables().get(item.getRootName());
        TableModel baseRoot = baseTableFor(base, liveRoot, item.getRootName());
        if (liveRoot == null || baseRoot == null) {
            throw new IllegalStateException("Cannot restore recreated table from HEAD: " + item.getObjectName());
        }
        Set<String> liveKeys = subtreeKeys(live, liveRoot);
        Set<String> baseKeys = subtreeKeys(base, baseRoot);
        out.getTables().keySet().removeAll(liveKeys);
        for (String key : baseKeys) {
            TableModel table = base.getTables().get(key);
            if (table != null) {
                out.getTables().put(key, copyTable(table));
            }
        }
    }

    private static Set<String> subtreeKeys(DatabaseSnapshot snapshot, TableModel root) {
        Set<String> keys = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(root.getQualifiedName());
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (!keys.add(current)) {
                continue;
            }
            for (TableModel table : snapshot.getTables().values()) {
                if (current.equals(table.getParentTable())) {
                    queue.addLast(table.getQualifiedName());
                }
            }
        }
        return keys;
    }

    private static void removeTable(DatabaseSnapshot out, TableModel liveTable) {
        out.getTables().entrySet().removeIf(e -> sameOid(e.getValue().getOid(), liveTable.getOid()));
        out.getTables().remove(liveTable.getQualifiedName());
    }

    // ------------------------------------------------------------------ columns

    private static void revertColumn(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                     ChangeItem item) {
        TableModel liveTable = live.getTables().get(item.getRootName());
        TableModel baseTable = baseTableFor(base, liveTable, item.getRootName());
        TableModel staged = stagedTableFor(out, liveTable, baseTable, item.getRootName());
        if (staged == null) {
            return;
        }
        String name = underRoot(item);
        ColumnModel liveColumn = liveTable == null ? null : liveTable.getColumns().get(name);
        ColumnModel baseColumn = baseTable == null ? null : baseTable.getColumns().get(name);
        if (baseColumn == null && baseTable != null && liveColumn != null) {
            baseColumn = columnByAttnum(baseTable, liveColumn.getAttnum());
        }
        ColumnModel stagedColumn = liveColumn == null ? null : columnByAttnum(staged, liveColumn.getAttnum());
        if (stagedColumn == null) {
            stagedColumn = staged.getColumns().get(name);
        }
        switch (item.getChangeType()) {
            case ADDED -> {
                if (stagedColumn != null) {
                    staged.getColumns().remove(stagedColumn.getName());
                } else {
                    staged.getColumns().remove(name);
                }
                normalizeColumns(staged);
            }
            case DELETED -> {
                if (baseColumn == null) {
                    throw new IllegalStateException("Cannot restore deleted column from HEAD: " + item.getObjectName());
                }
                if (stagedColumn != null) {
                    staged.getColumns().remove(stagedColumn.getName());
                }
                staged.getColumns().remove(baseColumn.getName());
                staged.getColumns().put(baseColumn.getName(), baseColumn.toBuilder().build());
                normalizeColumns(staged);
            }
            case RENAMED -> {
                if (stagedColumn == null || baseColumn == null) {
                    throw new IllegalStateException("Cannot restore renamed column from HEAD: " + item.getObjectName());
                }
                staged.getColumns().remove(stagedColumn.getName());
                staged.getColumns().put(baseColumn.getName(), stagedColumn.toBuilder().name(baseColumn.getName()).build());
                normalizeColumns(staged);
            }
            case MODIFIED -> {
                if (stagedColumn == null || baseColumn == null) {
                    throw new IllegalStateException("Cannot restore column metadata from HEAD: " + item.getObjectName());
                }
                ColumnModel restored = stagedColumn.toBuilder()
                        .dataType(baseColumn.getDataType())
                        .collation(baseColumn.getCollation())
                        .nullable(baseColumn.isNullable())
                        .defaultValue(baseColumn.getDefaultValue())
                        .identityGeneration(baseColumn.getIdentityGeneration())
                        .generatedExpression(baseColumn.getGeneratedExpression())
                        .build();
                staged.getColumns().put(stagedColumn.getName(), restored);
            }
        }
    }

    private static void normalizeColumns(TableModel table) {
        List<ColumnModel> columns = new ArrayList<>(table.getColumns().values());
        columns.sort(Comparator.comparingInt(ColumnModel::getAttnum));
        Map<String, ColumnModel> sorted = new LinkedHashMap<>();
        for (ColumnModel column : columns) {
            sorted.put(column.getName(), column);
        }
        table.setColumns(sorted);
    }

    // ------------------------------------------------------------------ constraints, indexes, triggers

    private static void revertConstraint(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                         ChangeItem item) {
        TableModel liveTable = live.getTables().get(item.getRootName());
        TableModel baseTable = baseTableFor(base, liveTable, item.getRootName());
        TableModel staged = stagedTableFor(out, liveTable, baseTable, item.getRootName());
        if (staged == null) {
            return;
        }
        String name = underRoot(item);
        ConstraintModel liveConstraint = liveTable == null ? null : liveTable.getConstraints().get(name);
        if (item.getChangeType() == ChangeType.ADDED) {
            ConstraintModel current = staged.getConstraints().get(name);
            if (current == null && liveConstraint != null) {
                current = constraintByOid(staged, liveConstraint.getOid());
            }
            String remove = current != null ? current.getName() : name;
            staged.getConstraints().remove(remove);
            return;
        }
        ConstraintModel baseConstraint = baseTable == null ? null : baseTable.getConstraints().get(name);
        if (baseConstraint == null && baseTable != null && liveConstraint != null) {
            baseConstraint = constraintByOid(baseTable, liveConstraint.getOid());
        }
        if (baseConstraint == null) {
            throw new IllegalStateException("Cannot restore constraint from HEAD: " + item.getObjectName());
        }
        ConstraintModel headConstraint = baseConstraint;
        ConstraintModel liveItem = liveConstraint;
        staged.getConstraints().entrySet().removeIf(e -> e.getKey().equals(name)
                || e.getKey().equals(headConstraint.getName())
                || (liveItem != null && sameOid(e.getValue().getOid(), liveItem.getOid()))
                || sameOid(e.getValue().getOid(), headConstraint.getOid()));
        staged.getConstraints().put(headConstraint.getName(), headConstraint.toBuilder().build());
    }

    private static void revertIndex(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                    ChangeItem item) {
        String name = afterLastDot(item.getObjectName());
        if (item.getRootType() == ObjectType.VIEW) {
            ViewModel liveView = live.getViews().get(item.getRootName());
            ViewModel baseView = baseViewFor(base, liveView, item.getRootName());
            ViewModel staged = stagedViewFor(out, liveView, baseView, item.getRootName());
            if (staged == null) {
                return;
            }
            IndexModel liveIndex = liveView == null ? null : liveView.getIndexes().get(name);
            if (item.getChangeType() == ChangeType.ADDED) {
                removeIndex(staged.getIndexes(), name, liveIndex);
                return;
            }
            IndexModel baseIndex = baseView == null ? null : baseView.getIndexes().get(name);
            if (baseIndex == null && baseView != null && liveIndex != null) {
                baseIndex = indexByOid(baseView.getIndexes(), liveIndex.getOid());
            }
            if (baseIndex == null) {
                throw new IllegalStateException("Cannot restore index from HEAD: " + item.getObjectName());
            }
            removeIndex(staged.getIndexes(), name, liveIndex);
            putIndex(staged.getIndexes(), baseIndex);
            return;
        }
        TableModel liveTable = live.getTables().get(item.getRootName());
        TableModel baseTable = baseTableFor(base, liveTable, item.getRootName());
        TableModel staged = stagedTableFor(out, liveTable, baseTable, item.getRootName());
        if (staged == null) {
            return;
        }
        IndexModel liveIndex = liveTable == null ? null : liveTable.getIndexes().get(name);
        if (item.getChangeType() == ChangeType.ADDED) {
            removeIndex(staged.getIndexes(), name, liveIndex);
            return;
        }
        IndexModel baseIndex = baseTable == null ? null : baseTable.getIndexes().get(name);
        if (baseIndex == null && baseTable != null && liveIndex != null) {
            baseIndex = indexByOid(baseTable.getIndexes(), liveIndex.getOid());
        }
        if (baseIndex == null) {
            throw new IllegalStateException("Cannot restore index from HEAD: " + item.getObjectName());
        }
        removeIndex(staged.getIndexes(), name, liveIndex);
        putIndex(staged.getIndexes(), baseIndex);
    }

    private static void revertTrigger(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                      ChangeItem item) {
        TableModel liveTable = live.getTables().get(item.getRootName());
        TableModel baseTable = baseTableFor(base, liveTable, item.getRootName());
        TableModel staged = stagedTableFor(out, liveTable, baseTable, item.getRootName());
        if (staged == null) {
            return;
        }
        String name = underRoot(item);
        TriggerModel liveTrigger = liveTable == null ? null : liveTable.getTriggers().get(name);
        if (item.getChangeType() == ChangeType.ADDED) {
            TriggerModel current = staged.getTriggers().get(name);
            if (current == null && liveTrigger != null) {
                current = triggerByOid(staged, liveTrigger.getOid());
            }
            String remove = current != null ? current.getName() : name;
            staged.getTriggers().remove(remove);
            return;
        }
        TriggerModel baseTrigger = baseTable == null ? null : baseTable.getTriggers().get(name);
        if (baseTrigger == null && baseTable != null && liveTrigger != null) {
            baseTrigger = triggerByOid(baseTable, liveTrigger.getOid());
        }
        if (baseTrigger == null) {
            throw new IllegalStateException("Cannot restore trigger from HEAD: " + item.getObjectName());
        }
        TriggerModel headTrigger = baseTrigger;
        TriggerModel liveItem = liveTrigger;
        staged.getTriggers().entrySet().removeIf(e -> e.getKey().equals(name)
                || e.getKey().equals(headTrigger.getName())
                || (liveItem != null && sameOid(e.getValue().getOid(), liveItem.getOid()))
                || sameOid(e.getValue().getOid(), headTrigger.getOid()));
        staged.getTriggers().put(headTrigger.getName(), headTrigger.toBuilder().build());
    }

    private static void removeIndex(Map<String, IndexModel> indexes, String name, IndexModel liveIndex) {
        indexes.entrySet().removeIf(e -> e.getKey().equals(name)
                || (liveIndex != null && sameOid(e.getValue().getOid(), liveIndex.getOid())));
    }

    private static void putIndex(Map<String, IndexModel> indexes, IndexModel baseIndex) {
        indexes.entrySet().removeIf(e -> e.getKey().equals(baseIndex.getName())
                || sameOid(e.getValue().getOid(), baseIndex.getOid()));
        indexes.put(baseIndex.getName(), baseIndex.toBuilder().build());
    }

    // ------------------------------------------------------------------ views, sequences, functions, enum types

    private static void revertView(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                   ChangeItem item) {
        String root = item.getRootName();
        ViewModel liveView = live.getViews().get(root);
        ViewModel baseView = baseViewFor(base, liveView, root);
        switch (item.getChangeType()) {
            case ADDED -> {
                ViewModel staged = stagedViewFor(out, liveView, baseView, root);
                removeView(out, staged, root, liveView);
            }
            case DELETED -> {
                if (baseView == null) {
                    throw new IllegalStateException("Cannot restore deleted view from HEAD: " + item.getObjectName());
                }
                ViewModel staged = stagedViewFor(out, liveView, baseView, root);
                removeView(out, staged, root, liveView);
                out.getViews().put(baseView.getQualifiedName(), copyView(baseView));
            }
            case RENAMED -> {
                ViewModel staged = stagedViewFor(out, liveView, baseView, root);
                if (staged != null && baseView != null) {
                    staged.setSchemaName(baseView.getSchemaName());
                    staged.setName(baseView.getName());
                }
            }
            case MODIFIED -> {
                if (baseView == null) {
                    throw new IllegalStateException("Cannot restore modified view from HEAD: " + item.getObjectName());
                }
                // A changed/recreated view's item owns its comment, owner, grants and materialized-view indexes.
                ViewModel staged = stagedViewFor(out, liveView, baseView, root);
                removeView(out, staged, root, liveView);
                out.getViews().put(baseView.getQualifiedName(), copyView(baseView));
            }
        }
    }

    private static void removeView(DatabaseSnapshot out, ViewModel staged, String root, ViewModel liveView) {
        if (staged != null) {
            out.getViews().entrySet().removeIf(e -> sameOid(e.getValue().getOid(), staged.getOid()));
        }
        if (liveView != null) {
            out.getViews().entrySet().removeIf(e -> sameOid(e.getValue().getOid(), liveView.getOid()));
        }
        out.getViews().remove(root);
    }

    private static void revertSequence(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                       ChangeItem item) {
        String root = item.getRootName();
        SequenceModel liveSequence = live.getSequences().get(root);
        SequenceModel baseSequence = baseSequenceFor(base, liveSequence, root);
        switch (item.getChangeType()) {
            case ADDED -> removeSequence(out, stagedSequenceFor(out, liveSequence, baseSequence, root), root, liveSequence);
            case DELETED -> {
                if (baseSequence == null) {
                    throw new IllegalStateException("Cannot restore deleted sequence from HEAD: " + item.getObjectName());
                }
                SequenceModel staged = stagedSequenceFor(out, liveSequence, baseSequence, root);
                removeSequence(out, staged, root, liveSequence);
                out.getSequences().put(baseSequence.getQualifiedName(), copySequence(baseSequence));
            }
            case RENAMED -> {
                SequenceModel staged = stagedSequenceFor(out, liveSequence, baseSequence, root);
                if (staged != null && baseSequence != null) {
                    staged.setSchemaName(baseSequence.getSchemaName());
                    staged.setName(baseSequence.getName());
                }
            }
            case MODIFIED -> {
                SequenceModel staged = stagedSequenceFor(out, liveSequence, baseSequence, root);
                if (staged == null || baseSequence == null) {
                    throw new IllegalStateException("Cannot restore sequence options from HEAD: " + item.getObjectName());
                }
                staged.setOid(baseSequence.getOid());
                staged.setDataType(baseSequence.getDataType());
                staged.setStartValue(baseSequence.getStartValue());
                staged.setIncrementBy(baseSequence.getIncrementBy());
                staged.setMinValue(baseSequence.getMinValue());
                staged.setMaxValue(baseSequence.getMaxValue());
                staged.setCacheSize(baseSequence.getCacheSize());
                staged.setCycle(baseSequence.isCycle());
                staged.setOwnedByTable(baseSequence.getOwnedByTable());
                staged.setOwnedByColumn(baseSequence.getOwnedByColumn());
            }
        }
    }

    private static void removeSequence(DatabaseSnapshot out, SequenceModel staged, String root,
                                       SequenceModel liveSequence) {
        if (staged != null) {
            out.getSequences().entrySet().removeIf(e -> sameOid(e.getValue().getOid(), staged.getOid()));
        }
        if (liveSequence != null) {
            out.getSequences().entrySet().removeIf(e -> sameOid(e.getValue().getOid(), liveSequence.getOid()));
        }
        out.getSequences().remove(root);
    }

    private static void revertFunction(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                       ChangeItem item) {
        String root = item.getRootName();
        FunctionModel liveFunction = live.getFunctions().get(root);
        FunctionModel baseFunction = baseFunctionFor(base, liveFunction, root);
        switch (item.getChangeType()) {
            case ADDED -> removeFunction(out, stagedFunctionFor(out, liveFunction, baseFunction, root), root, liveFunction);
            case DELETED -> {
                if (baseFunction == null) {
                    throw new IllegalStateException("Cannot restore deleted function from HEAD: " + item.getObjectName());
                }
                FunctionModel staged = stagedFunctionFor(out, liveFunction, baseFunction, root);
                removeFunction(out, staged, root, liveFunction);
                out.getFunctions().put(baseFunction.getKey(), copyFunction(baseFunction));
            }
            case RENAMED -> {
                FunctionModel staged = stagedFunctionFor(out, liveFunction, baseFunction, root);
                if (staged != null && baseFunction != null) {
                    staged.setSchemaName(baseFunction.getSchemaName());
                    staged.setName(baseFunction.getName());
                }
            }
            case MODIFIED -> {
                FunctionModel staged = stagedFunctionFor(out, liveFunction, baseFunction, root);
                if (staged == null || baseFunction == null || liveFunction == null) {
                    throw new IllegalStateException("Cannot restore function definition from HEAD: " + item.getObjectName());
                }
                boolean recreated = !Objects.equals(liveFunction.getKind(), baseFunction.getKind())
                        || !Objects.equals(liveFunction.getResultType(), baseFunction.getResultType());
                staged.setOid(baseFunction.getOid());
                staged.setIdentityArguments(baseFunction.getIdentityArguments());
                staged.setKind(baseFunction.getKind());
                staged.setResultType(baseFunction.getResultType());
                staged.setLanguage(baseFunction.getLanguage());
                staged.setDefinition(baseFunction.getDefinition());
                if (recreated) {
                    // A recreated function's item also restores its comment, owner and grants.
                    staged.setComment(baseFunction.getComment());
                    staged.setOwner(baseFunction.getOwner());
                    staged.setAcl(baseFunction.getAcl());
                }
            }
        }
    }

    private static void removeFunction(DatabaseSnapshot out, FunctionModel staged, String root,
                                       FunctionModel liveFunction) {
        if (staged != null) {
            out.getFunctions().entrySet().removeIf(e -> sameOid(e.getValue().getOid(), staged.getOid()));
        }
        if (liveFunction != null) {
            out.getFunctions().entrySet().removeIf(e -> sameOid(e.getValue().getOid(), liveFunction.getOid()));
        }
        out.getFunctions().remove(root);
    }

    private static void revertType(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                   ChangeItem item) {
        String root = item.getRootName();
        EnumTypeModel liveType = live.getEnumTypes().get(root);
        EnumTypeModel baseType = baseTypeFor(base, liveType, root);
        switch (item.getChangeType()) {
            case ADDED -> removeType(out, stagedTypeFor(out, liveType, baseType, root), root, liveType);
            case DELETED -> {
                if (baseType == null) {
                    throw new IllegalStateException("Cannot restore deleted type from HEAD: " + item.getObjectName());
                }
                EnumTypeModel staged = stagedTypeFor(out, liveType, baseType, root);
                removeType(out, staged, root, liveType);
                out.getEnumTypes().put(baseType.getQualifiedName(), copyType(baseType));
            }
            case RENAMED -> {
                EnumTypeModel staged = stagedTypeFor(out, liveType, baseType, root);
                if (staged != null && baseType != null) {
                    staged.setSchemaName(baseType.getSchemaName());
                    staged.setName(baseType.getName());
                }
            }
            case MODIFIED -> {
                EnumTypeModel staged = stagedTypeFor(out, liveType, baseType, root);
                if (staged == null || baseType == null) {
                    throw new IllegalStateException("Cannot restore enum values from HEAD: " + item.getObjectName());
                }
                staged.setOid(baseType.getOid());
                staged.setValues(new ArrayList<>(baseType.getValues()));
            }
        }
    }

    private static void removeType(DatabaseSnapshot out, EnumTypeModel staged, String root,
                                   EnumTypeModel liveType) {
        if (staged != null) {
            out.getEnumTypes().entrySet().removeIf(e -> sameOid(e.getValue().getOid(), staged.getOid()));
        }
        if (liveType != null) {
            out.getEnumTypes().entrySet().removeIf(e -> sameOid(e.getValue().getOid(), liveType.getOid()));
        }
        out.getEnumTypes().remove(root);
    }

    // ------------------------------------------------------------------ comments and access

    private static boolean isAccess(ChangeItem item) {
        return item.getPairKey() != null && item.getPairKey().startsWith("access");
    }

    private static void revertAccess(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                     ChangeItem item) {
        String root = item.getRootName();
        switch (item.getObjectType()) {
            case TABLE, PARTITION -> {
                TableModel liveTable = live.getTables().get(root);
                TableModel baseTable = baseTableFor(base, liveTable, root);
                TableModel staged = stagedTableFor(out, liveTable, baseTable, root);
                if (staged != null && baseTable != null) {
                    staged.setOwner(baseTable.getOwner());
                    staged.setAcl(baseTable.getAcl());
                    staged.setTablespace(baseTable.getTablespace());
                }
            }
            case VIEW -> {
                ViewModel liveView = live.getViews().get(root);
                ViewModel baseView = baseViewFor(base, liveView, root);
                ViewModel staged = stagedViewFor(out, liveView, baseView, root);
                if (staged != null && baseView != null) {
                    staged.setOwner(baseView.getOwner());
                    staged.setAcl(baseView.getAcl());
                }
            }
            case SEQUENCE -> {
                SequenceModel liveSequence = live.getSequences().get(root);
                SequenceModel baseSequence = baseSequenceFor(base, liveSequence, root);
                SequenceModel staged = stagedSequenceFor(out, liveSequence, baseSequence, root);
                if (staged != null && baseSequence != null) {
                    staged.setOwner(baseSequence.getOwner());
                    staged.setAcl(baseSequence.getAcl());
                }
            }
            case FUNCTION, PROCEDURE -> {
                FunctionModel liveFunction = live.getFunctions().get(root);
                FunctionModel baseFunction = baseFunctionFor(base, liveFunction, root);
                FunctionModel staged = stagedFunctionFor(out, liveFunction, baseFunction, root);
                if (staged != null && baseFunction != null) {
                    staged.setOwner(baseFunction.getOwner());
                    staged.setAcl(baseFunction.getAcl());
                }
            }
            case TYPE -> {
                EnumTypeModel liveType = live.getEnumTypes().get(root);
                EnumTypeModel baseType = baseTypeFor(base, liveType, root);
                EnumTypeModel staged = stagedTypeFor(out, liveType, baseType, root);
                if (staged != null && baseType != null) {
                    staged.setOwner(baseType.getOwner());
                }
            }
            default -> throw unsupported(item);
        }
    }

    private static void revertComment(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                      ChangeItem item) {
        String root = item.getRootName();
        switch (item.getRootType()) {
            case TABLE, PARTITION -> {
                TableModel liveTable = live.getTables().get(root);
                TableModel baseTable = baseTableFor(base, liveTable, root);
                TableModel staged = stagedTableFor(out, liveTable, baseTable, root);
                if (staged == null || baseTable == null) {
                    return;
                }
                if (item.getObjectName().equals(root)) {
                    staged.setComment(baseTable.getComment());
                    return;
                }
                String name = underRoot(item);
                ColumnModel liveColumn = liveTable == null ? null : liveTable.getColumns().get(name);
                ColumnModel baseColumn = baseTable.getColumns().get(name);
                if (baseColumn == null && liveColumn != null) {
                    baseColumn = columnByAttnum(baseTable, liveColumn.getAttnum());
                }
                ColumnModel stagedColumn = liveColumn == null ? null : columnByAttnum(staged, liveColumn.getAttnum());
                if (stagedColumn == null) {
                    stagedColumn = staged.getColumns().get(name);
                }
                if (baseColumn != null && stagedColumn != null) {
                    staged.getColumns().put(stagedColumn.getName(),
                            stagedColumn.toBuilder().comment(baseColumn.getComment()).build());
                }
            }
            case VIEW -> {
                ViewModel liveView = live.getViews().get(root);
                ViewModel baseView = baseViewFor(base, liveView, root);
                ViewModel staged = stagedViewFor(out, liveView, baseView, root);
                if (staged != null && baseView != null) {
                    staged.setComment(baseView.getComment());
                }
            }
            case FUNCTION, PROCEDURE -> {
                FunctionModel liveFunction = live.getFunctions().get(root);
                FunctionModel baseFunction = baseFunctionFor(base, liveFunction, root);
                FunctionModel staged = stagedFunctionFor(out, liveFunction, baseFunction, root);
                if (staged != null && baseFunction != null) {
                    staged.setComment(baseFunction.getComment());
                }
            }
            case TYPE -> {
                EnumTypeModel liveType = live.getEnumTypes().get(root);
                EnumTypeModel baseType = baseTypeFor(base, liveType, root);
                EnumTypeModel staged = stagedTypeFor(out, liveType, baseType, root);
                if (staged != null && baseType != null) {
                    staged.setComment(baseType.getComment());
                }
            }
            default -> throw unsupported(item);
        }
    }

    // ------------------------------------------------------------------ reference data

    private static void applyDataState(DatabaseSnapshot out, DatabaseSnapshot base, DatabaseSnapshot live,
                                       ChangeItem item, boolean selected) {
        TableModel liveTable = live.getTables().get(item.getRootName());
        TableModel baseTable = baseTableFor(base, liveTable, item.getRootName());
        TableModel staged = stagedTableFor(out, liveTable, baseTable, item.getRootName());
        if (staged == null) {
            return;
        }
        TableModel source = selected ? liveTable : baseTable;
        staged.setReferenceData(source == null ? null : source.getReferenceData());
    }

    // ------------------------------------------------------------------ lookups

    private static boolean sameOid(long a, long b) {
        return a != 0 && a == b;
    }

    private static TableModel baseTableFor(DatabaseSnapshot base, TableModel liveTable, String rootName) {
        if (liveTable != null) {
            TableModel byOid = tableByOid(base, liveTable.getOid());
            if (byOid != null) {
                return byOid;
            }
        }
        return base.getTables().get(rootName);
    }

    private static TableModel stagedTableFor(DatabaseSnapshot out, TableModel liveTable, TableModel baseTable,
                                             String rootName) {
        if (liveTable != null) {
            TableModel byOid = tableByOid(out, liveTable.getOid());
            if (byOid != null) {
                return byOid;
            }
        }
        if (baseTable != null) {
            TableModel byOid = tableByOid(out, baseTable.getOid());
            if (byOid != null) {
                return byOid;
            }
        }
        TableModel byName = out.getTables().get(rootName);
        if (byName != null) {
            return byName;
        }
        return baseTable == null ? null : out.getTables().get(baseTable.getQualifiedName());
    }

    private static TableModel tableByOid(DatabaseSnapshot snapshot, long oid) {
        for (TableModel table : snapshot.getTables().values()) {
            if (sameOid(table.getOid(), oid)) {
                return table;
            }
        }
        return null;
    }

    private static ColumnModel columnByAttnum(TableModel table, int attnum) {
        for (ColumnModel column : table.getColumns().values()) {
            if (column.getAttnum() == attnum) {
                return column;
            }
        }
        return null;
    }

    private static ConstraintModel constraintByOid(TableModel table, long oid) {
        for (ConstraintModel constraint : table.getConstraints().values()) {
            if (sameOid(constraint.getOid(), oid)) {
                return constraint;
            }
        }
        return null;
    }

    private static TriggerModel triggerByOid(TableModel table, long oid) {
        for (TriggerModel trigger : table.getTriggers().values()) {
            if (sameOid(trigger.getOid(), oid)) {
                return trigger;
            }
        }
        return null;
    }

    private static IndexModel indexByOid(Map<String, IndexModel> indexes, long oid) {
        for (IndexModel index : indexes.values()) {
            if (sameOid(index.getOid(), oid)) {
                return index;
            }
        }
        return null;
    }

    private static ViewModel baseViewFor(DatabaseSnapshot base, ViewModel liveView, String rootName) {
        if (liveView != null) {
            for (ViewModel view : base.getViews().values()) {
                if (sameOid(view.getOid(), liveView.getOid())) {
                    return view;
                }
            }
        }
        return base.getViews().get(rootName);
    }

    private static ViewModel stagedViewFor(DatabaseSnapshot out, ViewModel liveView, ViewModel baseView,
                                           String rootName) {
        if (liveView != null) {
            for (ViewModel view : out.getViews().values()) {
                if (sameOid(view.getOid(), liveView.getOid())) {
                    return view;
                }
            }
        }
        if (baseView != null) {
            for (ViewModel view : out.getViews().values()) {
                if (sameOid(view.getOid(), baseView.getOid())) {
                    return view;
                }
            }
        }
        ViewModel byName = out.getViews().get(rootName);
        if (byName != null) {
            return byName;
        }
        return baseView == null ? null : out.getViews().get(baseView.getQualifiedName());
    }

    private static SequenceModel baseSequenceFor(DatabaseSnapshot base, SequenceModel liveSequence, String rootName) {
        if (liveSequence != null) {
            for (SequenceModel sequence : base.getSequences().values()) {
                if (sameOid(sequence.getOid(), liveSequence.getOid())) {
                    return sequence;
                }
            }
        }
        return base.getSequences().get(rootName);
    }

    private static SequenceModel stagedSequenceFor(DatabaseSnapshot out, SequenceModel liveSequence,
                                                   SequenceModel baseSequence, String rootName) {
        if (liveSequence != null) {
            for (SequenceModel sequence : out.getSequences().values()) {
                if (sameOid(sequence.getOid(), liveSequence.getOid())) {
                    return sequence;
                }
            }
        }
        if (baseSequence != null) {
            for (SequenceModel sequence : out.getSequences().values()) {
                if (sameOid(sequence.getOid(), baseSequence.getOid())) {
                    return sequence;
                }
            }
        }
        SequenceModel byName = out.getSequences().get(rootName);
        if (byName != null) {
            return byName;
        }
        return baseSequence == null ? null : out.getSequences().get(baseSequence.getQualifiedName());
    }

    private static FunctionModel baseFunctionFor(DatabaseSnapshot base, FunctionModel liveFunction, String root) {
        if (liveFunction != null) {
            for (FunctionModel function : base.getFunctions().values()) {
                if (sameOid(function.getOid(), liveFunction.getOid())) {
                    return function;
                }
            }
        }
        return base.getFunctions().get(root);
    }

    private static FunctionModel stagedFunctionFor(DatabaseSnapshot out, FunctionModel liveFunction,
                                                   FunctionModel baseFunction, String root) {
        if (liveFunction != null) {
            for (FunctionModel function : out.getFunctions().values()) {
                if (sameOid(function.getOid(), liveFunction.getOid())) {
                    return function;
                }
            }
        }
        if (baseFunction != null) {
            for (FunctionModel function : out.getFunctions().values()) {
                if (sameOid(function.getOid(), baseFunction.getOid())) {
                    return function;
                }
            }
        }
        FunctionModel byName = out.getFunctions().get(root);
        if (byName != null) {
            return byName;
        }
        return baseFunction == null ? null : out.getFunctions().get(baseFunction.getKey());
    }

    private static EnumTypeModel baseTypeFor(DatabaseSnapshot base, EnumTypeModel liveType, String root) {
        if (liveType != null) {
            for (EnumTypeModel type : base.getEnumTypes().values()) {
                if (sameOid(type.getOid(), liveType.getOid())) {
                    return type;
                }
            }
        }
        return base.getEnumTypes().get(root);
    }

    private static EnumTypeModel stagedTypeFor(DatabaseSnapshot out, EnumTypeModel liveType, EnumTypeModel baseType,
                                               String root) {
        if (liveType != null) {
            for (EnumTypeModel type : out.getEnumTypes().values()) {
                if (sameOid(type.getOid(), liveType.getOid())) {
                    return type;
                }
            }
        }
        if (baseType != null) {
            for (EnumTypeModel type : out.getEnumTypes().values()) {
                if (sameOid(type.getOid(), baseType.getOid())) {
                    return type;
                }
            }
        }
        EnumTypeModel byName = out.getEnumTypes().get(root);
        if (byName != null) {
            return byName;
        }
        return baseType == null ? null : out.getEnumTypes().get(baseType.getQualifiedName());
    }

    private static String underRoot(ChangeItem item) {
        String prefix = item.getRootName() + ".";
        if (item.getObjectName().startsWith(prefix)) {
            return item.getObjectName().substring(prefix.length());
        }
        return afterLastDot(item.getObjectName());
    }

    private static String afterLastDot(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }

    private static IllegalStateException unsupported(ChangeItem item) {
        return new IllegalStateException("Unsupported unselected change in a partial commit: "
                + item.getChangeType() + " " + item.getObjectType() + " " + item.getObjectName());
    }

    // ------------------------------------------------------------------ copying and map keys

    private static DatabaseSnapshot copySnapshot(DatabaseSnapshot snapshot) {
        DatabaseSnapshot out = snapshot.toBuilder()
                .schemas(new ArrayList<>(snapshot.getSchemas()))
                .tables(new LinkedHashMap<>())
                .views(new LinkedHashMap<>())
                .sequences(new LinkedHashMap<>())
                .functions(new LinkedHashMap<>())
                .enumTypes(new LinkedHashMap<>())
                .extensions(new LinkedHashMap<>())
                .build();
        for (TableModel table : snapshot.getTables().values()) {
            out.getTables().put(table.getQualifiedName(), copyTable(table));
        }
        for (ViewModel view : snapshot.getViews().values()) {
            out.getViews().put(view.getQualifiedName(), copyView(view));
        }
        for (SequenceModel sequence : snapshot.getSequences().values()) {
            out.getSequences().put(sequence.getQualifiedName(), copySequence(sequence));
        }
        for (FunctionModel function : snapshot.getFunctions().values()) {
            out.getFunctions().put(function.getKey(), copyFunction(function));
        }
        for (EnumTypeModel type : snapshot.getEnumTypes().values()) {
            out.getEnumTypes().put(type.getQualifiedName(), copyType(type));
        }
        for (ExtensionModel extension : snapshot.getExtensions().values()) {
            out.getExtensions().put(extension.getName(), extension.toBuilder().build());
        }
        return out;
    }

    private static TableModel copyTable(TableModel table) {
        return table.toBuilder()
                .columns(new LinkedHashMap<>(table.getColumns()))
                .constraints(new LinkedHashMap<>(table.getConstraints()))
                .indexes(new LinkedHashMap<>(table.getIndexes()))
                .triggers(new LinkedHashMap<>(table.getTriggers()))
                .build();
    }

    private static ViewModel copyView(ViewModel view) {
        return view.toBuilder()
                .dependencies(new ArrayList<>(view.getDependencies()))
                .indexes(new LinkedHashMap<>(view.getIndexes()))
                .build();
    }

    private static SequenceModel copySequence(SequenceModel sequence) {
        return sequence.toBuilder().build();
    }

    private static FunctionModel copyFunction(FunctionModel function) {
        return function.toBuilder().build();
    }

    private static EnumTypeModel copyType(EnumTypeModel type) {
        return type.toBuilder().values(new ArrayList<>(type.getValues())).build();
    }

    private static void rekey(DatabaseSnapshot snapshot) {
        snapshot.setTables(rekeyMap(snapshot.getTables(), TableModel::getQualifiedName));
        snapshot.setViews(rekeyMap(snapshot.getViews(), ViewModel::getQualifiedName));
        snapshot.setSequences(rekeyMap(snapshot.getSequences(), SequenceModel::getQualifiedName));
        snapshot.setFunctions(rekeyMap(snapshot.getFunctions(), FunctionModel::getKey));
        snapshot.setEnumTypes(rekeyMap(snapshot.getEnumTypes(), EnumTypeModel::getQualifiedName));
        snapshot.setExtensions(rekeyMap(snapshot.getExtensions(), ExtensionModel::getName));
        snapshot.setSchemas(new ArrayList<>(new TreeSet<>(snapshot.getSchemas())));
    }

    private static <T> Map<String, T> rekeyMap(Map<String, T> map, Function<T, String> key) {
        Map<String, T> result = new LinkedHashMap<>();
        for (T value : map.values()) {
            result.put(key.apply(value), value);
        }
        return result;
    }
}
