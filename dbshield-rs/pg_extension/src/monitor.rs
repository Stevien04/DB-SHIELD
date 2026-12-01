//! Monitoreo de salida: qué operación, sobre qué tablas, cuántas filas y cuánto tardó.
//!
//! Se engancha en `ExecutorStart`/`ExecutorEnd` y solo mide las sentencias del cliente
//! (no el SQL interno de funciones). Escribe un evento de actividad cuando:
//! - `dbshield.log_activity = on` (todas las sentencias), o
//! - un SELECT devuelve al menos `dbshield.large_read_rows` filas: alerta `LECTURA_MASIVA`,
//!   la señal típica de una extracción de datos (exfiltración).

use crate::events::{self, Activity};
use pgrx::pg_sys;
use pgrx::PgList;
use std::cell::RefCell;
use std::ffi::{c_int, CStr};
use std::time::Instant;

static mut PREVIOUS_START: pg_sys::ExecutorStart_hook_type = None;
static mut PREVIOUS_END: pg_sys::ExecutorEnd_hook_type = None;

thread_local! {
    /// Ejecuciones en curso (puntero del QueryDesc → inicio). Una ejecución abortada por un
    /// error no llega a ExecutorEnd; el tope evita que se acumulen.
    static RUNNING: RefCell<Vec<(usize, Instant)>> = const { RefCell::new(Vec::new()) };
}

pub fn install() {
    unsafe {
        PREVIOUS_START = pg_sys::ExecutorStart_hook;
        pg_sys::ExecutorStart_hook = Some(executor_start);
        PREVIOUS_END = pg_sys::ExecutorEnd_hook;
        pg_sys::ExecutorEnd_hook = Some(executor_end);
    }
}

fn wanted() -> bool {
    crate::ENABLED.get() && (crate::LOG_ACTIVITY.get() || crate::LARGE_READ_ROWS.get() > 0) && crate::events_dir().is_some()
}

#[pgrx::pg_guard]
unsafe extern "C-unwind" fn executor_start(query: *mut pg_sys::QueryDesc, eflags: c_int) {
    match PREVIOUS_START {
        Some(previous) => previous(query, eflags),
        None => pg_sys::standard_ExecutorStart(query, eflags),
    }
    let explain_only = eflags as u32 & pg_sys::EXEC_FLAG_EXPLAIN_ONLY != 0;
    if !explain_only
        && !(*query).sourceText.is_null()
        && (*query).sourceText == pg_sys::debug_query_string
        && wanted()
        && !crate::exempt()
    {
        RUNNING.with(|running| {
            let mut running = running.borrow_mut();
            if running.len() >= 32 {
                running.remove(0);
            }
            running.push((query as usize, Instant::now()));
        });
    }
}

#[pgrx::pg_guard]
unsafe extern "C-unwind" fn executor_end(query: *mut pg_sys::QueryDesc) {
    let started = RUNNING.with(|running| {
        let mut running = running.borrow_mut();
        let index = running.iter().position(|(q, _)| *q == query as usize)?;
        Some(running.remove(index).1)
    });
    // Se lee antes de ExecutorEnd, que libera el estado del ejecutor.
    if let Some(started) = started {
        if !(*query).estate.is_null() {
            report(query, (*(*query).estate).es_processed, started.elapsed().as_secs_f64() * 1000.0);
        }
    }
    match PREVIOUS_END {
        Some(previous) => previous(query),
        None => pg_sys::standard_ExecutorEnd(query),
    }
}

unsafe fn report(query: *mut pg_sys::QueryDesc, rows: u64, duration_ms: f64) {
    let operation = match (*query).operation {
        pg_sys::CmdType::CMD_SELECT => "SELECT",
        pg_sys::CmdType::CMD_INSERT => "INSERT",
        pg_sys::CmdType::CMD_UPDATE => "UPDATE",
        pg_sys::CmdType::CMD_DELETE => "DELETE",
        pg_sys::CmdType::CMD_MERGE => "MERGE",
        _ => "OTRA",
    };
    let threshold = crate::LARGE_READ_ROWS.get();
    let massive = operation == "SELECT" && threshold > 0 && rows >= threshold as u64;
    if !massive && !crate::LOG_ACTIVITY.get() {
        return;
    }
    let activity = Activity { operation, tables: tables(query), rows, duration_ms };
    let alert = massive.then_some("LECTURA_MASIVA");
    let Some(dir) = crate::events_dir() else { return };
    if let Err(error) = events::write_activity(&dir, alert, &crate::session_context(), &activity) {
        pgrx::warning!("dbshield: no se pudo registrar la actividad en {dir}: {error}");
    }
}

/// Tablas de usuario que toca la sentencia (`esquema.tabla`), sin repetir.
unsafe fn tables(query: *mut pg_sys::QueryDesc) -> Vec<String> {
    let plan = (*query).plannedstmt;
    if plan.is_null() || (*plan).rtable.is_null() {
        return Vec::new();
    }
    let mut names = Vec::new();
    for entry in PgList::<pg_sys::RangeTblEntry>::from_pg((*plan).rtable).iter_ptr() {
        if entry.is_null() || (*entry).rtekind != pg_sys::RTEKind::RTE_RELATION {
            continue;
        }
        let relation = (*entry).relid;
        let name = pg_sys::get_rel_name(relation);
        let schema = pg_sys::get_namespace_name(pg_sys::get_rel_namespace(relation));
        if name.is_null() || schema.is_null() {
            continue;
        }
        let schema = CStr::from_ptr(schema).to_string_lossy();
        if schema == "pg_catalog" || schema == "information_schema" {
            continue;
        }
        let full = format!("{schema}.{}", CStr::from_ptr(name).to_string_lossy());
        if !names.contains(&full) {
            names.push(full);
        }
    }
    names
}
