/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.calcite;

import org.apache.calcite.rel.type.RelDataTypeFactory;
import org.apache.calcite.sql.SqlCall;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlSpecialOperator;
import org.apache.calcite.sql.SqlWriter;
import org.apache.calcite.sql.type.OperandTypes;
import org.apache.calcite.sql.type.SqlReturnTypeInference;
import org.apache.calcite.sql.type.SqlTypeName;

import java.util.List;

/**
 * Operator that is written as the texts around its operands. Calcite does not
 * understand the expression, and so leaves it as it is.
 */
final class SqlTextOperator extends SqlSpecialOperator {
    private final List<String> texts;

    /**
     * Creates a SqlTextOperator.
     *
     * @param texts Texts before, between and after the operands
     * @param typeName Type of the expression
     */
    SqlTextOperator(List<String> texts, SqlTypeName typeName) {
        // Two operators are equal if their names are.
        super(
            String.join("?", texts), SqlKind.OTHER_FUNCTION, 100, true,
            returnType(typeName), null, OperandTypes.VARIADIC);
        this.texts = texts;
    }

    private static SqlReturnTypeInference returnType(SqlTypeName typeName) {
        return binding -> {
            final RelDataTypeFactory factory = binding.getTypeFactory();
            return factory.createTypeWithNullability(
                factory.createSqlType(typeName), true);
        };
    }

    @Override
    public void unparse(
        SqlWriter writer, SqlCall call, int leftPrec, int rightPrec)
    {
        final SqlWriter.Frame frame = writer.startList("(", ")");
        writer.print(texts.get(0));
        for (int i = 0; i < call.operandCount(); i++) {
            call.operand(i).unparse(writer, 0, 0);
            writer.print(texts.get(i + 1));
        }
        writer.endList(frame);
    }
}

// End SqlTextOperator.java
