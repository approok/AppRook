package com.approok.provider.core.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.JDBCType;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;

import org.h2.tools.SimpleResultSet;
import org.junit.jupiter.api.Test;

import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.objects.Column;

class SqlServerDateTimeOffsetTest {
    @Test
    void queryKeepsColumnMetadataAndOriginalOffset() throws SQLException {
        OffsetDateTime value = OffsetDateTime.parse("2026-11-19T14:42:05.1234567+03:00");
        try (SimpleResultSet rows = new SimpleResultSet() {
            @Override public String getColumnClassName(int index) throws SQLException {
                return index == 1 ? "microsoft.sql.DateTimeOffset" : super.getColumnClassName(index);
            }
        }) {
            rows.addColumn("created_at", -155, "datetimeoffset", 34, 7);
            rows.addColumn("id", Types.INTEGER, 10, 0);
            rows.addRow(value, 1);
            rows.addRow(null, 2);

            QueryResult result = QueryResult.create(rows);
            Column date = result.getFields()[0];
            assertNotNull(date);
            assertEquals("created_at", date.getColumnLabel());
            assertEquals(-155, date.getDataType());
            assertEquals("datetimeoffset", date.getTypeName());
            assertEquals(JDBCType.TIMESTAMP_WITH_TIMEZONE, date.getJdbcType());
            assertEquals(JDBCType.INTEGER, result.getFields()[1].getJdbcType());
            List<JsonObject> values = result.toJsonArray();
            assertEquals(value, values.get(0).getValue("created_at"));
            assertNull(values.get(1).getValue("created_at"));
        }
    }

    @Test
    void catalogColumnKeepsDriverCodeAndUsesTheSameJdbcType() {
        JsonObject row = new JsonObject();
        for (String field : List.of("TABLE_CAT", "TABLE_SCHEM", "TABLE_NAME", "COLUMN_SIZE",
                "DECIMAL_DIGITS", "NUM_PREC_RADIX", "NULLABLE", "REMARKS", "COLUMN_DEF",
                "SQL_DATA_TYPE", "SQL_DATETIME_SUB", "CHAR_OCTET_LENGTH", "ORDINAL_POSITION",
                "IS_NULLABLE", "SCOPE_CATALOG", "SCOPE_SCHEMA", "SCOPE_TABLE", "SOURCE_DATA_TYPE",
                "IS_AUTOINCREMENT", "IS_GENERATEDCOLUMN")) {
            row.put(field, "");
        }
        row.put("COLUMN_NAME", "created_at").put("DATA_TYPE", -155).put("TYPE_NAME", "datetimeoffset");
        Column column = Column.fromRawJson(row);
        assertEquals(-155, column.getDataType());
        assertEquals(JDBCType.TIMESTAMP_WITH_TIMEZONE, column.getJdbcType());
    }
}
