//! Traductor MySQL / MariaDB (y SQLite) → hechos, con `sqlparser`.

use crate::facts::{compare, Const, Fact, StatementKind, WriteKind};
use sqlparser::ast::{
    BinaryOperator, Expr, FromTable, ObjectName, ObjectNamePart, Query, Set, SetExpr, SetOperator,
    Statement, TableFactor, TableObject, TableWithJoins, UnaryOperator, Value, Visit, Visitor,
};
#[cfg(feature = "mysql")]
use sqlparser::dialect::MySqlDialect;
#[cfg(feature = "sqlite")]
use sqlparser::dialect::SQLiteDialect;
use sqlparser::parser::Parser;
use sqlparser::tokenizer::{Token, Tokenizer};
use std::ops::ControlFlow;

#[cfg(feature = "mysql")]
pub(crate) fn facts(sql: &str) -> Result<Vec<Fact>, ()> {
    // MySQL ejecuta el contenido de los comentarios `/*! ... */` (y MariaDB `/*M! ... */`).
    // El analizador los trata como comentarios, así que no se pueden revisar: se rechazan.
    if sql.contains("/*!") || sql.contains("/*M!") {
        return Err(());
    }
    let dialect = MySqlDialect {};
    let rewritten = pipes_as_or(&dialect, sql)?;
    collect(&Parser::parse_sql(&dialect, &rewritten).map_err(|_| ())?)
}

/// En MySQL `||` es OR lógico (salvo PIPES_AS_CONCAT), pero el analizador lo lee como
/// concatenación con otra precedencia: se cambia cada token `||` por ` OR `.
///
/// El cambio se hace **sobre el texto original**, en la posición que da el tokenizador. Volver a
/// escribir la consulta desde los tokens pierde los escapes de los literales (`'O''Brien'` y
/// `'O\'Brien'` salían como `'O'Brien'`): una consulta legítima daba `SQL_INVALIDO` y el valor
/// `x' OR '1'='1` de una sentencia preparada (MySQL lo entrega escapado) daba `TAUTOLOGIA_OR`.
#[cfg(feature = "mysql")]
fn pipes_as_or(dialect: &MySqlDialect, sql: &str) -> Result<String, ()> {
    let tokens = Tokenizer::new(dialect, sql).tokenize_with_location().map_err(|_| ())?;
    // Inicio (en bytes) de cada línea; el tokenizador cuenta líneas y columnas (en caracteres)
    // desde 1 y solo trata `\n` como salto de línea.
    let line_starts: Vec<usize> =
        std::iter::once(0).chain(sql.match_indices('\n').map(|(i, _)| i + 1)).collect();
    let mut out = String::with_capacity(sql.len() + 8);
    let mut copied = 0;
    for token in tokens.iter().filter(|t| t.token == Token::StringConcat) {
        let (line, column) = (token.span.start.line as usize, token.span.start.column as usize);
        let start = line
            .checked_sub(1)
            .and_then(|l| line_starts.get(l))
            .and_then(|&ls| sql[ls..].char_indices().nth(column.checked_sub(1)?).map(|(i, _)| ls + i))
            .ok_or(())?;
        // Si la posición no apunta a `||`, no se adivina: la consulta queda como SQL_INVALIDO.
        if start < copied || sql.get(start..start + 2) != Some("||") {
            return Err(());
        }
        out.push_str(&sql[copied..start]);
        out.push_str(" OR ");
        copied = start + 2;
    }
    out.push_str(&sql[copied..]);
    Ok(out)
}

/// SQLite: `||` sí es concatenación y no hay comentarios ejecutables. `PRAGMA`, `ATTACH`
/// y `VACUUM INTO` quedan fuera de las sentencias permitidas.
#[cfg(feature = "sqlite")]
pub(crate) fn facts_sqlite(sql: &str) -> Result<Vec<Fact>, ()> {
    collect(&Parser::parse_sql(&SQLiteDialect {}, sql).map_err(|_| ())?)
}

fn collect(statements: &[Statement]) -> Result<Vec<Fact>, ()> {
    let mut collector = Collector { facts: Vec::new() };
    for statement in statements {
        collector.facts.push(Fact::Statement(statement_kind(statement)));
        let _ = statement.visit(&mut collector);
    }
    Ok(collector.facts)
}

fn statement_kind(statement: &Statement) -> StatementKind {
    match statement {
        Statement::Query(_) => StatementKind::Select,
        Statement::Insert(_) => StatementKind::Insert,
        Statement::Update { .. } => StatementKind::Update,
        Statement::Delete(_) => StatementKind::Delete,
        Statement::StartTransaction { .. }
        | Statement::Commit { .. }
        | Statement::Rollback { .. }
        | Statement::Savepoint { .. }
        | Statement::ReleaseSavepoint { .. } => StatementKind::Transaction,
        Statement::Set(_) => StatementKind::Set,
        Statement::ShowVariable { .. }
        | Statement::ShowVariables { .. }
        | Statement::ShowStatus { .. }
        | Statement::ShowTables { .. }
        | Statement::ShowColumns { .. }
        | Statement::ShowDatabases { .. }
        | Statement::ShowCollation { .. } => StatementKind::Show,
        Statement::Explain { .. } | Statement::ExplainTable { .. } => StatementKind::Explain,
        Statement::Deallocate { .. } => StatementKind::Deallocate,
        other => StatementKind::Other(
            other.to_string().split_whitespace().next().unwrap_or("").to_uppercase(),
        ),
    }
}

struct Collector {
    facts: Vec<Fact>,
}

impl Visitor for Collector {
    type Break = ();

    fn pre_visit_statement(&mut self, statement: &Statement) -> ControlFlow<()> {
        match statement {
            Statement::Insert(insert) => {
                let (schema, table) = match &insert.table {
                    TableObject::TableName(name) => split_name(name),
                    _ => Default::default(),
                };
                self.facts.push(Fact::Write { kind: WriteKind::Insert, has_filter: true, schema, table });
            }
            Statement::Update { table, selection, .. } => {
                let (schema, table) = table_of(table);
                self.facts.push(Fact::Write {
                    kind: WriteKind::Update,
                    has_filter: selection.is_some(),
                    schema,
                    table,
                });
            }
            Statement::Delete(delete) => {
                let from = match &delete.from {
                    FromTable::WithFromKeyword(t) | FromTable::WithoutKeyword(t) => t.first(),
                };
                let (schema, table) = delete
                    .tables
                    .first()
                    .map(split_name)
                    .or_else(|| from.map(table_of))
                    .unwrap_or_default();
                self.facts.push(Fact::Write {
                    kind: WriteKind::Delete,
                    has_filter: delete.selection.is_some(),
                    schema,
                    table,
                });
            }
            Statement::Set(set) => self.visit_set(set),
            _ => {}
        }
        ControlFlow::Continue(())
    }

    fn pre_visit_query(&mut self, query: &Query) -> ControlFlow<()> {
        self.visit_set_expr(&query.body);
        ControlFlow::Continue(())
    }

    fn pre_visit_expr(&mut self, expr: &Expr) -> ControlFlow<()> {
        match expr {
            Expr::BinaryOp { left, op: BinaryOperator::Or, right } => {
                if constant(left) == Some(Const::Bool(true)) || constant(right) == Some(Const::Bool(true)) {
                    self.facts.push(Fact::OrBranchAlwaysTrue);
                }
            }
            Expr::Function(function) => {
                let name = function
                    .name
                    .0
                    .last()
                    .map(part_text)
                    .unwrap_or_default()
                    .to_lowercase();
                self.facts.push(Fact::FunctionCall(name));
            }
            _ => {}
        }
        ControlFlow::Continue(())
    }
}

impl Collector {
    fn visit_set_expr(&mut self, body: &SetExpr) {
        match body {
            SetExpr::Select(select) if select.into.is_some() => self.facts.push(Fact::SelectInto),
            SetExpr::SetOperation { op, left, right, .. } => {
                if *op == SetOperator::Union {
                    self.facts.push(Fact::Union);
                }
                self.visit_set_expr(left);
                self.visit_set_expr(right);
            }
            _ => {}
        }
    }

    fn visit_set(&mut self, set: &Set) {
        match set {
            Set::SingleAssignment { variable, values, .. } => {
                let value = if values.len() == 1 { constant_or_ident(&values[0]) } else { None };
                self.push_setting(&object_text(variable), value);
            }
            Set::MultipleAssignments { assignments } => {
                for assignment in assignments {
                    self.push_setting(&object_text(&assignment.name), constant_or_ident(&assignment.value));
                }
            }
            Set::ParenthesizedAssignments { variables, values } => {
                for (i, variable) in variables.iter().enumerate() {
                    self.push_setting(&object_text(variable), values.get(i).and_then(constant_or_ident));
                }
            }
            Set::SetNames { charset_name, .. } => {
                self.push_setting("names", Some(Const::Str(charset_name.value.clone())));
            }
            Set::SetNamesDefault {} => self.push_setting("names", None),
            Set::SetRole { .. } => self.push_setting("role", None),
            _ => {}
        }
    }

    fn push_setting(&mut self, name: &str, value: Option<Const>) {
        // `SET SESSION x` / `SET @@session.x` → `x`
        let name = name.to_lowercase();
        let name = name
            .trim_start_matches("@@")
            .trim_start_matches("session.")
            .trim_start_matches("global.")
            .trim_start_matches("local.")
            .to_string();
        self.facts.push(Fact::SetVariable {
            name,
            value: value.as_ref().map(Const::normalized),
            raw: value.as_ref().map(Const::raw),
        });
    }
}

fn constant(expr: &Expr) -> Option<Const> {
    match expr {
        Expr::Value(v) => match &v.value {
            Value::Number(n, _) => Some(n.parse::<i64>().map(Const::Int).unwrap_or_else(|_| Const::Float(n.clone()))),
            Value::SingleQuotedString(s) | Value::DoubleQuotedString(s) => Some(Const::Str(s.clone())),
            Value::Boolean(b) => Some(Const::Bool(*b)),
            _ => None,
        },
        Expr::Nested(inner) => constant(inner),
        Expr::Cast { expr, .. } => constant(expr),
        Expr::UnaryOp { op: UnaryOperator::Not, expr } => match constant(expr) {
            Some(Const::Bool(b)) => Some(Const::Bool(!b)),
            _ => None,
        },
        Expr::UnaryOp { op: UnaryOperator::Minus, expr } => match constant(expr) {
            Some(Const::Int(n)) => Some(Const::Int(-n)),
            _ => None,
        },
        Expr::BinaryOp { left, op, right } => {
            let (l, r) = (constant(left), constant(right));
            match op {
                BinaryOperator::Or => {
                    [l, r].iter().flatten().any(Const::truthy_eq_true).then_some(Const::Bool(true))
                }
                BinaryOperator::And => {
                    (l == Some(Const::Bool(true)) && r == Some(Const::Bool(true))).then_some(Const::Bool(true))
                }
                _ => {
                    let operator = match op {
                        BinaryOperator::Eq => "=",
                        BinaryOperator::NotEq => "<>",
                        BinaryOperator::Gt => ">",
                        BinaryOperator::Lt => "<",
                        BinaryOperator::GtEq => ">=",
                        BinaryOperator::LtEq => "<=",
                        _ => return None,
                    };
                    match (l, r) {
                        (Some(l), Some(r)) if l.same_type(&r) => compare(operator, &l, &r).map(Const::Bool),
                        _ => None,
                    }
                }
            }
        }
        _ => None,
    }
}

/// En `SET NAMES utf8mb4` o `SET sql_mode = TRADITIONAL` el valor llega como identificador.
fn constant_or_ident(expr: &Expr) -> Option<Const> {
    match expr {
        Expr::Identifier(ident) => Some(Const::Str(ident.value.clone())),
        other => constant(other),
    }
}

fn part_text(part: &ObjectNamePart) -> String {
    match part {
        ObjectNamePart::Identifier(ident) => ident.value.clone(),
        other => other.to_string(),
    }
}

fn object_text(name: &ObjectName) -> String {
    name.0.iter().map(part_text).collect::<Vec<_>>().join(".")
}

fn split_name(name: &ObjectName) -> (String, String) {
    let parts: Vec<String> = name.0.iter().map(part_text).collect();
    let table = parts.last().cloned().unwrap_or_default();
    let schema = if parts.len() > 1 { parts[parts.len() - 2].clone() } else { String::new() };
    (schema, table)
}

fn table_of(table: &TableWithJoins) -> (String, String) {
    match &table.relation {
        TableFactor::Table { name, .. } => split_name(name),
        _ => Default::default(),
    }
}
