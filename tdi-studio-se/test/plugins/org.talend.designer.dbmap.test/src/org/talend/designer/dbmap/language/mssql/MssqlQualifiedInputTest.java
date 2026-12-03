package org.talend.designer.dbmap.language.mssql;

import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;

import org.junit.Test;
import org.talend.core.model.context.JobContext;
import org.talend.core.model.context.JobContextManager;
import org.talend.core.model.metadata.MetadataColumn;
import org.talend.core.model.metadata.MetadataTable;
import org.talend.core.model.process.IConnection;
import org.talend.core.model.process.INode;
import org.talend.designer.core.model.components.ElementParameter;
import org.talend.designer.core.ui.editor.process.Process;
import org.talend.designer.dbmap.DbMapComponent;
import org.talend.designer.dbmap.external.data.ExternalDbMapData;
import org.talend.designer.dbmap.external.data.ExternalDbMapEntry;
import org.talend.designer.dbmap.external.data.ExternalDbMapTable;

public class MssqlQualifiedInputTest {

    @Test
    public void preservesCrossDatabaseNamesInSelectAndConditions() {
        String query = generateSelect("DB_A.dbo.T", "DB_B.dbo.T", "dbo", false, false);
        assertSqlContains(query, "SELECT DB_A.dbo.T.id, COALESCE(DB_A.dbo.T.flag, DB_B.dbo.T.flag, 'DB_A.dbo.T.flag')");
        assertSqlContains(query, "FROM DB_A.dbo.T LEFT OUTER JOIN DB_B.dbo.T ON( DB_B.dbo.T.id = DB_A.dbo.T.id )");
        assertSqlContains(query, "WHERE DB_A.dbo.T.flag = 1 AND DB_B.dbo.T.flag = 2");
    }

    @Test
    public void delimitsEachPartOfCrossDatabaseNames() {
        String query = generateSelect("DB_A.dbo.T", "DB_B.dbo.T", "dbo", true, false).replace("\\\"", "\"");
        assertSqlContains(query, "FROM \"DB_A\".\"dbo\".\"T\" LEFT OUTER JOIN \"DB_B\".\"dbo\".\"T\"");
        assertSqlContains(query, "ON( \"DB_B\".\"dbo\".\"T\".id = \"DB_A\".\"dbo\".\"T\".id )");
        assertSqlContains(query, "WHERE \"DB_A\".\"dbo\".\"T\".flag = 1 AND \"DB_B\".\"dbo\".\"T\".flag = 2");
    }

    @Test
    public void keepsAliasesForCrossDatabaseColumnReferences() {
        String query = generateSelect("DB_A.dbo.T", "DB_B.dbo.T", "dbo", false, true);
        assertSqlContains(query, "SELECT A.id, COALESCE(A.flag, B.flag, 'A.flag')");
        assertSqlContains(query, "FROM DB_A.dbo.T A LEFT OUTER JOIN DB_B.dbo.T B ON( B.id = A.id )");
        assertSqlContains(query, "WHERE A.flag = 1 AND B.flag = 2");
    }

    @Test
    public void keepsTwoPartAndUnqualifiedNames() {
        assertSqlContains(generateSelect("dbo.T", "dbo.U", "dbo", false, false), "FROM dbo.T LEFT OUTER JOIN dbo.U");
        String delimited = generateSelect("dbo.T", "dbo.U", "dbo", true, false).replace("\\\"", "\"");
        assertSqlContains(delimited, "FROM \"dbo\".\"T\" LEFT OUTER JOIN \"dbo\".\"U\"");
        assertSqlContains(generateSelect("T", "U", "", false, false), "FROM T LEFT OUTER JOIN U");
    }

    private String generateSelect(String leftName, String rightName, String schema, boolean delimited, boolean aliases) {
        DbMapComponent dbMapComponent = new DbMapComponent();
        dbMapComponent.setExternalData(new ExternalDbMapData());
        dbMapComponent.setElementParameters(Collections.emptyList());
        Process selectProcess = mock(Process.class);
        JobContextManager contexts = new JobContextManager();
        JobContext defaultContext = new JobContext("Default");
        defaultContext.setContextParameterList(Collections.emptyList());
        contexts.setDefaultContext(defaultContext);
        when(selectProcess.getContextManager()).thenReturn(contexts);
        dbMapComponent.setProcess(selectProcess);

        String leftRef = aliases ? "A" : leftName;
        String rightRef = aliases ? "B" : rightName;
        ExternalDbMapTable left = inputTable(leftName, aliases ? leftRef : null, "NO_JOIN");
        ExternalDbMapTable right = inputTable(rightName, aliases ? rightRef : null, "LEFT_OUTER_JOIN");
        ExternalDbMapEntry filter = left.getMetadataTableEntries().get(1);
        filter.setOperator("=");
        filter.setExpression("1");
        ExternalDbMapEntry join = right.getMetadataTableEntries().get(0);
        join.setJoin(true);
        join.setOperator("=");
        join.setExpression(leftRef + ".id");

        ExternalDbMapTable output = new ExternalDbMapTable();
        output.setName("table2");
        output.setMetadataTableEntries(List.of(new ExternalDbMapEntry("id", leftRef + ".id"),
                new ExternalDbMapEntry("flag", "COALESCE(" + leftRef + ".flag, " + rightRef + ".flag, '" + leftRef
                        + ".flag')")));
        output.setCustomWhereConditionsEntries(List.of(new ExternalDbMapEntry("filter",
                rightRef + ".flag = 2")));

        dbMapComponent.getExternalData().setInputTables(List.of(left, right));
        dbMapComponent.getExternalData().setOutputTables(List.of(output));
        dbMapComponent.setIncomingConnections(List.of(selectConnection(schema, leftName),
                selectConnection(schema, rightName)));
        dbMapComponent.setOutgoingConnections(Collections.emptyList());

        MssqlGenerationManager manager = new MssqlGenerationManager();
        manager.setAddQuotesInTableNames(delimited);
        return manager.buildSqlSelect(dbMapComponent, "table2");
    }

    private IConnection selectConnection(String schema, String qualifiedName) {
        String table = qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1);
        IConnection connection = mock(IConnection.class);
        INode source = mock(INode.class);
        ElementParameter schemaParameter = new ElementParameter(source);
        schemaParameter.setValue(schema);
        ElementParameter tableParameter = new ElementParameter(source);
        tableParameter.setValue(table);
        when(source.getElementParameter("ELT_SCHEMA_NAME")).thenReturn(schemaParameter);
        when(source.getElementParameter("ELT_TABLE_NAME")).thenReturn(tableParameter);

        MetadataTable metadata = new MetadataTable();
        metadata.setTableName(table);
        // The metadata label can differ from the physical table name.
        metadata.setLabel("input_" + table);
        metadata.setListColumns(List.of(column("id"), column("flag")));
        when(connection.getMetadataTable()).thenReturn(metadata);
        when(connection.getName()).thenReturn(qualifiedName);
        when(connection.getSource()).thenReturn(source);
        return connection;
    }

    private ExternalDbMapTable inputTable(String name, String alias, String joinType) {
        ExternalDbMapTable table = new ExternalDbMapTable();
        table.setName(name);
        table.setTableName(name);
        table.setAlias(alias);
        table.setJoinType(joinType);
        table.setMetadataTableEntries(List.of(new ExternalDbMapEntry("id", null), new ExternalDbMapEntry("flag", null)));
        return table;
    }

    private void assertSqlContains(String sql, String fragment) {
        assertTrue(sql, sql.replaceAll("\\s+", " ").contains(fragment));
    }

    private MetadataColumn column(String name) {
        MetadataColumn column = new MetadataColumn();
        column.setLabel(name);
        column.setOriginalDbColumnName(name);
        return column;
    }
}
