//! Traductor PostgreSQL → hechos.
//!
//! Usa `pg_query_parse` de libpg_query, que devuelve el mismo JSON que
//! `pglast.parser.parse_sql_json` en el proxy Python (ambos sobre el analizador
//! real de PostgreSQL 17). Por eso las reglas se comportan igual que antes.

use crate::facts::{compare, Const, Fact, StatementKind, WriteKind};
use serde_json::{Map, Value};
use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_int};

// Fuerza el enlace de la librería estática libpg_query que compila el crate `pg_query`.
use pg_query as _;

#[repr(C)]
struct PgQueryError {
    message: *mut c_char,
    funcname: *mut c_char,
    filename: *mut c_char,
    lineno: c_int,
    cursorpos: c_int,
    context: *mut c_char,
}

#[repr(C)]
struct PgQueryParseResult {
    parse_tree: *mut c_char,
    stderr_buffer: *mut c_char,
    error: *mut PgQueryError,
}

extern "C" {
    fn pg_query_parse(input: *const c_char) -> PgQueryParseResult;
    fn pg_query_free_parse_result(result: PgQueryParseResult);
}

fn parse_json(sql: &str) -> Result<Value, ()> {
    let input = CString::new(sql).map_err(|_| ())?;
    // SAFETY: `input` vive durante la llamada; el resultado se libera con su función.
    unsafe {
        let result = pg_query_parse(input.as_ptr());
        let parsed = if !result.error.is_null() || result.parse_tree.is_null() {
            Err(())
        } else {
            CStr::from_ptr(result.parse_tree)
                .to_str()
                .map_err(|_| ())
                .and_then(|text| serde_json::from_str(text).map_err(|_| ()))
        };
        pg_query_free_parse_result(result);
        parsed
    }
}

pub(crate) fn facts(sql: &str) -> Result<Vec<Fact>, ()> {
    let tree = parse_json(sql)?;
    let mut out = Vec::new();
    let empty = Vec::new();
    for raw in tree.get("stmts").and_then(Value::as_array).unwrap_or(&empty) {
        let Some(statement) = raw.get("stmt").and_then(Value::as_object) else { continue };
        let root = statement.keys().next().map(String::as_str).unwrap_or("");
        out.push(Fact::Statement(statement_kind(root)));
        walk_map(statement, &mut out);
    }
    Ok(out)
}

fn statement_kind(root: &str) -> StatementKind {
    match root {
        "SelectStmt" => StatementKind::Select,
        "InsertStmt" => StatementKind::Insert,
        "UpdateStmt" => StatementKind::Update,
        "DeleteStmt" => StatementKind::Delete,
        "TransactionStmt" => StatementKind::Transaction,
        "VariableSetStmt" => StatementKind::Set,
        "VariableShowStmt" => StatementKind::Show,
        "ExplainStmt" => StatementKind::Explain,
        "DiscardStmt" => StatementKind::Discard,
        "DeallocateStmt" => StatementKind::Deallocate,
        other => StatementKind::Other(other.to_string()),
    }
}

/// Recorre el árbol en preorden, igual que `walk()` en `policy.py`.
fn walk(value: &Value, out: &mut Vec<Fact>) {
    match value {
        Value::Object(map) => walk_map(map, out),
        Value::Array(items) => items.iter().for_each(|item| walk(item, out)),
        _ => {}
    }
}

fn walk_map(map: &Map<String, Value>, out: &mut Vec<Fact>) {
    for (key, child) in map {
        visit(key, child, out);
        walk(child, out);
    }
}

fn visit(key: &str, value: &Value, out: &mut Vec<Fact>) {
    match key {
        "InsertStmt" | "UpdateStmt" | "DeleteStmt" => {
            let kind = match key {
                "InsertStmt" => WriteKind::Insert,
                "UpdateStmt" => WriteKind::Update,
                _ => WriteKind::Delete,
            };
            let relation = value.get("relation");
            out.push(Fact::Write {
                kind,
                has_filter: truthy(value.get("whereClause")),
                schema: text(relation.and_then(|r| r.get("schemaname"))),
                table: text(relation.and_then(|r| r.get("relname"))),
            });
        }
        "SelectStmt" => {
            if truthy(value.get("intoClause")) {
                out.push(Fact::SelectInto);
            }
            if value.get("op").and_then(Value::as_str) == Some("SETOP_UNION") {
                out.push(Fact::Union);
            }
        }
        "BoolExpr" if value.get("boolop").and_then(Value::as_str) == Some("OR_EXPR") => {
            let args = value.get("args").and_then(Value::as_array);
            if args.is_some_and(|args| args.iter().any(|arg| constant(arg) == Some(Const::Bool(true)))) {
                out.push(Fact::OrBranchAlwaysTrue);
            }
        }
        "FuncCall" => {
            let name = value
                .get("funcname")
                .and_then(Value::as_array)
                .and_then(|parts| parts.last())
                .map(|part| text(part.get("String").and_then(|s| s.get("sval"))).to_lowercase());
            if let Some(name) = name {
                out.push(Fact::FunctionCall(name));
            }
        }
        "VariableSetStmt" => {
            let name = text(value.get("name")).to_lowercase();
            let args = value.get("args").and_then(Value::as_array);
            let setting = match args {
                Some(args) if args.len() == 1 => constant(&args[0]),
                _ => None,
            };
            out.push(Fact::SetVariable {
                name,
                value: setting.as_ref().map(Const::normalized),
                raw: setting.as_ref().map(Const::raw),
            });
        }
        _ => {}
    }
}

/// Plegado de constantes, equivalente a `constant()` en `policy.py`.
fn constant(node: &Value) -> Option<Const> {
    let node = node.as_object()?;
    if let Some(value) = node.get("A_Const").and_then(Value::as_object) {
        if let Some(v) = value.get("ival") {
            return Some(Const::Int(v.get("ival").and_then(Value::as_i64).unwrap_or(0)));
        }
        if let Some(v) = value.get("fval") {
            return Some(Const::Float(text(v.get("fval"))));
        }
        if let Some(v) = value.get("sval") {
            return Some(Const::Str(text(v.get("sval"))));
        }
        if let Some(v) = value.get("boolval") {
            return Some(Const::Bool(v.get("boolval").and_then(Value::as_bool).unwrap_or(false)));
        }
    }
    if let Some(cast) = node.get("TypeCast") {
        return cast.get("arg").and_then(constant);
    }
    if let Some(expression) = node.get("BoolExpr") {
        let values: Vec<Option<Const>> = expression
            .get("args")
            .and_then(Value::as_array)
            .map(|args| args.iter().map(constant).collect())
            .unwrap_or_default();
        match expression.get("boolop").and_then(Value::as_str) {
            Some("OR_EXPR") if values.iter().flatten().any(Const::truthy_eq_true) => {
                return Some(Const::Bool(true))
            }
            Some("AND_EXPR")
                if !values.is_empty() && values.iter().all(|v| *v == Some(Const::Bool(true))) =>
            {
                return Some(Const::Bool(true))
            }
            Some("NOT_EXPR") if values.len() == 1 => {
                if let Some(Const::Bool(b)) = values[0] {
                    return Some(Const::Bool(!b));
                }
            }
            _ => {}
        }
    }
    if let Some(expression) = node.get("A_Expr") {
        let left = expression.get("lexpr").and_then(constant);
        let right = expression.get("rexpr").and_then(constant);
        let operator = expression
            .get("name")
            .and_then(Value::as_array)
            .and_then(|names| names.first())
            .map(|n| text(n.get("String").and_then(|s| s.get("sval"))))
            .unwrap_or_default();
        if let (Some(l), Some(r)) = (left, right) {
            if l.same_type(&r) {
                return compare(&operator, &l, &r).map(Const::Bool);
            }
        }
    }
    None
}

fn truthy(value: Option<&Value>) -> bool {
    match value {
        None | Some(Value::Null) => false,
        Some(Value::Object(m)) => !m.is_empty(),
        Some(Value::Array(a)) => !a.is_empty(),
        Some(Value::String(s)) => !s.is_empty(),
        Some(Value::Bool(b)) => *b,
        Some(Value::Number(_)) => true,
    }
}

fn text(value: Option<&Value>) -> String {
    value.and_then(Value::as_str).unwrap_or("").to_string()
}
