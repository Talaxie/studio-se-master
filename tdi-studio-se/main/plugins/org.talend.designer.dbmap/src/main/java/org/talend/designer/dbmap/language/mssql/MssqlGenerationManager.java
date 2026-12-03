// ============================================================================
//
// Copyright (C) 2006-2021 Talaxie Inc. - www.deilink.fr
//
// This source code is available under agreement available at
// %InstallDIR%\features\org.talend.rcp.branding.%PRODUCTNAME%\%PRODUCTNAME%license.txt
//
// You should have received a copy of the agreement
// along with this program; if not, write to Talaxie SA
// 9 rue Pages 92150 Suresnes, France
//
// ============================================================================
package org.talend.designer.dbmap.language.mssql;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.talend.core.model.process.IConnection;
import org.talend.core.model.process.INode;
import org.talend.core.model.utils.ContextParameterUtils;
import org.talend.designer.dbmap.DbMapComponent;
import org.talend.designer.dbmap.language.GenericDbLanguage;
import org.talend.designer.dbmap.language.generation.DbGenerationManager;

public class MssqlGenerationManager extends DbGenerationManager {

    private static final String IDENTIFIER = "(\\[(?:[^\\]]|\\]\\])+\\]|[\\p{L}_#][\\p{L}\\p{N}_$#@]*)";

    private static final Pattern THREE_PART_NAME = Pattern.compile(
            IDENTIFIER + "\\s*\\.\\s*" + IDENTIFIER + "\\s*\\.\\s*" + IDENTIFIER);

    public MssqlGenerationManager() {
        super(new GenericDbLanguage());
    }

    @Override
    public String buildSqlSelect(DbMapComponent component, String outputTableName) {
        boolean checkUseUpdateStatement = checkUseUpdateStatement(component, outputTableName);
        if (checkUseUpdateStatement) {
            return buildSqlUpdate(component, outputTableName, DEFAULT_TAB_SPACE_STRING);
        } else {
            return super.buildSqlSelect(component, outputTableName, DEFAULT_TAB_SPACE_STRING);
        }
    }

    @Override
    protected String getExplicitQualifiedInputName(DbMapComponent component, IConnection connection, String tableName) {
        if (connection == null || tableName == null || ContextParameterUtils.isContainContextParam(tableName)) {
            return null;
        }
        Matcher name = THREE_PART_NAME.matcher(tableName.trim());
        INode source = connection.getSource();
        if (!name.matches() || source == null || isELTDBMap(source)) {
            return null;
        }
        String quote = getQuote(component);
        StringBuilder qualifiedName = new StringBuilder();
        for (int i = 1; i <= name.groupCount(); i++) {
            if (i > 1) {
                qualifiedName.append('.');
            }
            String part = name.group(i);
            qualifiedName.append(part.startsWith("[") ? part : getTableName(connection, part, quote));
        }
        return adaptQuoteForTableAndColumnName(component, qualifiedName.toString());
    }
}
