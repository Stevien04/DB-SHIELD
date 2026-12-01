//! Hechos neutrales: lo único que ven las reglas.

/// Tipo de sentencia de primer nivel.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum StatementKind {
    Select,
    Insert,
    Update,
    Delete,
    Transaction,
    Set,
    Show,
    Explain,
    Discard,
    Deallocate,
    /// Cualquier otra sentencia (DDL, COPY, DO, EXECUTE, CALL...). Lleva el nombre del nodo.
    Other(String),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WriteKind {
    Insert,
    Update,
    Delete,
}

/// Constante SQL plegada. Reproduce los tipos que distingue el proxy Python.
#[derive(Clone, Debug, PartialEq, PartialOrd)]
pub enum Const {
    Int(i64),
    /// Los decimales se comparan como texto, igual que pglast entrega `fval`.
    Float(String),
    Str(String),
    Bool(bool),
}

impl Const {
    /// Igualdad estilo Python con `True`: `1 == True`.
    pub fn truthy_eq_true(&self) -> bool {
        matches!(self, Const::Bool(true) | Const::Int(1))
    }

    pub fn same_type(&self, other: &Const) -> bool {
        std::mem::discriminant(self) == std::mem::discriminant(other)
    }

    /// Representación normalizada para comparar valores de `SET` (`str(x).upper()` sin guiones).
    pub fn normalized(&self) -> String {
        let text = match self {
            Const::Int(v) => v.to_string(),
            Const::Float(v) | Const::Str(v) => v.clone(),
            Const::Bool(true) => "TRUE".into(),
            Const::Bool(false) => "FALSE".into(),
        };
        text.to_uppercase().replace('-', "")
    }

    pub fn raw(&self) -> String {
        match self {
            Const::Int(v) => v.to_string(),
            Const::Float(v) | Const::Str(v) => v.clone(),
            Const::Bool(v) => v.to_string(),
        }
    }
}

/// Un hecho observado en la consulta, en el orden en que aparece.
#[derive(Clone, Debug, PartialEq)]
pub enum Fact {
    /// Inicio de una sentencia de primer nivel.
    Statement(StatementKind),
    /// Escritura (también dentro de un CTE `WITH x AS (DELETE ...)`).
    Write { kind: WriteKind, has_filter: bool, schema: String, table: String },
    /// `SELECT ... INTO tabla` o `INTO OUTFILE`.
    SelectInto,
    /// `UNION` / `UNION ALL`.
    Union,
    /// Una rama de un `OR` es constante y verdadera (`OR 1=1`, `OR 'a'='a'`, `OR true`).
    OrBranchAlwaysTrue,
    /// Llamada a función; el nombre va en minúsculas y sin esquema.
    FunctionCall(String),
    /// `SET nombre = valor` o `RESET nombre`. `value` está normalizado; `raw` es el texto original.
    SetVariable { name: String, value: Option<String>, raw: Option<String> },
}

/// Compara dos constantes del mismo tipo con un operador SQL.
pub fn compare(operator: &str, l: &Const, r: &Const) -> Option<bool> {
    Some(match operator {
        "=" => l == r,
        "<>" | "!=" => l != r,
        ">" => l > r,
        "<" => l < r,
        ">=" => l >= r,
        "<=" => l <= r,
        _ => return None,
    })
}
