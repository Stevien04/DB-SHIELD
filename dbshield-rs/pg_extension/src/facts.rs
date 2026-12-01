//! Árbol sintáctico de PostgreSQL (el del propio servidor) → hechos de `dbshield-core`.
//!
//! Equivale a `core/src/postgres.rs`, pero en vez de libpg_query usa `raw_parser` del
//! servidor y `raw_expression_tree_walker`. Así la extensión no incrusta una segunda copia
//! del analizador de PostgreSQL dentro del propio PostgreSQL.

use dbshield_core::{compare, Const, Fact, StatementKind, WriteKind};
use pgrx::pg_sys::{self, NodeTag};
use pgrx::PgList;
use std::ffi::{c_void, CStr, CString};

/// Analiza `sql` con el analizador del servidor. `Err` si el SQL no es válido.
pub fn facts_from_sql(sql: &str) -> Result<Vec<Fact>, ()> {
    let text = CString::new(sql).map_err(|_| ())?;
    pgrx::PgTryBuilder::new(|| unsafe {
        let list = pg_sys::raw_parser(text.as_ptr(), pg_sys::RawParseMode::RAW_PARSE_DEFAULT);
        Ok(facts_from_raw_list(list))
    })
    .catch_others(|_| Err(()))
    .execute()
}

unsafe fn facts_from_raw_list(list: *mut pg_sys::List) -> Vec<Fact> {
    let mut facts = Vec::new();
    for raw in PgList::<pg_sys::RawStmt>::from_pg(list).iter_ptr() {
        let stmt = (*raw).stmt;
        if stmt.is_null() {
            continue;
        }
        facts.push(Fact::Statement(statement_kind(tag(stmt))));
        match tag(stmt) {
            NodeTag::T_SelectStmt | NodeTag::T_InsertStmt | NodeTag::T_UpdateStmt | NodeTag::T_DeleteStmt => {
                walk(stmt, &mut facts)
            }
            NodeTag::T_ExplainStmt => {
                let query = (*stmt.cast::<pg_sys::ExplainStmt>()).query;
                if !query.is_null() {
                    walk(query, &mut facts);
                }
            }
            NodeTag::T_VariableSetStmt => visit(stmt, &mut facts),
            _ => {}
        }
    }
    facts
}

fn statement_kind(tag: NodeTag) -> StatementKind {
    match tag {
        NodeTag::T_SelectStmt => StatementKind::Select,
        NodeTag::T_InsertStmt => StatementKind::Insert,
        NodeTag::T_UpdateStmt => StatementKind::Update,
        NodeTag::T_DeleteStmt => StatementKind::Delete,
        NodeTag::T_TransactionStmt => StatementKind::Transaction,
        NodeTag::T_VariableSetStmt => StatementKind::Set,
        NodeTag::T_VariableShowStmt => StatementKind::Show,
        NodeTag::T_ExplainStmt => StatementKind::Explain,
        NodeTag::T_DiscardStmt => StatementKind::Discard,
        NodeTag::T_DeallocateStmt => StatementKind::Deallocate,
        other => StatementKind::Other(format!("{other:?}")),
    }
}

unsafe fn tag(node: *mut pg_sys::Node) -> NodeTag {
    (*node).type_
}

unsafe fn walk(node: *mut pg_sys::Node, facts: &mut Vec<Fact>) {
    walker(node, (facts as *mut Vec<Fact>).cast());
}

/// Recorrido en preorden: primero el nodo, luego sus hijos (como `walk()` de policy.py).
#[pgrx::pg_guard]
unsafe extern "C-unwind" fn walker(node: *mut pg_sys::Node, context: *mut c_void) -> bool {
    if node.is_null() {
        return false;
    }
    let facts = &mut *context.cast::<Vec<Fact>>();
    visit(node, facts);
    // PostgreSQL 16 renombró la función (la de 15 es una macro en C 16+).
    #[cfg(feature = "pg15")]
    return pg_sys::raw_expression_tree_walker(node, Some(walker), context);
    #[cfg(not(feature = "pg15"))]
    pg_sys::raw_expression_tree_walker_impl(node, Some(walker), context)
}

unsafe fn visit(node: *mut pg_sys::Node, facts: &mut Vec<Fact>) {
    match tag(node) {
        NodeTag::T_InsertStmt => {
            let s = node.cast::<pg_sys::InsertStmt>();
            facts.push(write(WriteKind::Insert, true, (*s).relation));
        }
        NodeTag::T_UpdateStmt => {
            let s = node.cast::<pg_sys::UpdateStmt>();
            facts.push(write(WriteKind::Update, !(*s).whereClause.is_null(), (*s).relation));
        }
        NodeTag::T_DeleteStmt => {
            let s = node.cast::<pg_sys::DeleteStmt>();
            facts.push(write(WriteKind::Delete, !(*s).whereClause.is_null(), (*s).relation));
        }
        NodeTag::T_SelectStmt => {
            let s = node.cast::<pg_sys::SelectStmt>();
            if !(*s).intoClause.is_null() {
                facts.push(Fact::SelectInto);
            }
            if (*s).op == pg_sys::SetOperation::SETOP_UNION {
                facts.push(Fact::Union);
            }
        }
        NodeTag::T_BoolExpr => {
            let e = node.cast::<pg_sys::BoolExpr>();
            if (*e).boolop == pg_sys::BoolExprType::OR_EXPR
                && nodes((*e).args).into_iter().any(|arg| constant(arg) == Some(Const::Bool(true)))
            {
                facts.push(Fact::OrBranchAlwaysTrue);
            }
        }
        NodeTag::T_FuncCall => {
            let f = node.cast::<pg_sys::FuncCall>();
            if let Some(last) = nodes((*f).funcname).last() {
                facts.push(Fact::FunctionCall(string_node(*last).to_lowercase()));
            }
        }
        NodeTag::T_VariableSetStmt => {
            let s = node.cast::<pg_sys::VariableSetStmt>();
            let args = nodes((*s).args);
            let setting = if args.len() == 1 { constant(args[0]) } else { None };
            facts.push(Fact::SetVariable {
                name: cstr((*s).name).to_lowercase(),
                value: setting.as_ref().map(Const::normalized),
                raw: setting.as_ref().map(Const::raw),
            });
        }
        _ => {}
    }
}

unsafe fn write(kind: WriteKind, has_filter: bool, relation: *mut pg_sys::RangeVar) -> Fact {
    let (schema, table) = if relation.is_null() {
        (String::new(), String::new())
    } else {
        (cstr((*relation).schemaname), cstr((*relation).relname))
    };
    Fact::Write { kind, has_filter, schema, table }
}

/// Plegado de constantes, equivalente a `constant()` en policy.py.
unsafe fn constant(node: *mut pg_sys::Node) -> Option<Const> {
    if node.is_null() {
        return None;
    }
    match tag(node) {
        NodeTag::T_A_Const => {
            let c = node.cast::<pg_sys::A_Const>();
            if (*c).isnull {
                return None;
            }
            let val = &(*c).val;
            match val.node.type_ {
                NodeTag::T_Integer => Some(Const::Int(val.ival.ival as i64)),
                NodeTag::T_Float => Some(Const::Float(cstr(val.fval.fval))),
                NodeTag::T_String => Some(Const::Str(cstr(val.sval.sval))),
                NodeTag::T_Boolean => Some(Const::Bool(val.boolval.boolval)),
                _ => None,
            }
        }
        NodeTag::T_TypeCast => constant((*node.cast::<pg_sys::TypeCast>()).arg),
        NodeTag::T_BoolExpr => {
            let e = node.cast::<pg_sys::BoolExpr>();
            let values: Vec<Option<Const>> = nodes((*e).args).into_iter().map(|n| constant(n)).collect();
            match (*e).boolop {
                pg_sys::BoolExprType::OR_EXPR if values.iter().flatten().any(Const::truthy_eq_true) => {
                    Some(Const::Bool(true))
                }
                pg_sys::BoolExprType::AND_EXPR
                    if !values.is_empty() && values.iter().all(|v| *v == Some(Const::Bool(true))) =>
                {
                    Some(Const::Bool(true))
                }
                pg_sys::BoolExprType::NOT_EXPR if values.len() == 1 => match values[0] {
                    Some(Const::Bool(b)) => Some(Const::Bool(!b)),
                    _ => None,
                },
                _ => None,
            }
        }
        NodeTag::T_A_Expr => {
            let e = node.cast::<pg_sys::A_Expr>();
            let (left, right) = (constant((*e).lexpr), constant((*e).rexpr));
            let operator = nodes((*e).name).first().map(|n| string_node(*n)).unwrap_or_default();
            match (left, right) {
                (Some(l), Some(r)) if l.same_type(&r) => compare(&operator, &l, &r).map(Const::Bool),
                _ => None,
            }
        }
        _ => None,
    }
}

unsafe fn nodes(list: *mut pg_sys::List) -> Vec<*mut pg_sys::Node> {
    if list.is_null() {
        return Vec::new();
    }
    PgList::<pg_sys::Node>::from_pg(list).iter_ptr().collect()
}

unsafe fn string_node(node: *mut pg_sys::Node) -> String {
    if node.is_null() || tag(node) != NodeTag::T_String {
        return String::new();
    }
    cstr((*node.cast::<pg_sys::String>()).sval)
}

unsafe fn cstr(ptr: *const std::ffi::c_char) -> String {
    if ptr.is_null() {
        String::new()
    } else {
        CStr::from_ptr(ptr).to_string_lossy().into_owned()
    }
}
