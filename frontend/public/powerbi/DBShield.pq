// =====================================================================
//  DB-Shield → Power BI  (Power Query M)
//  Cada bloque es una consulta. En Power BI Desktop:
//  Inicio > Transformar datos > Nueva consulta > Consulta en blanco >
//  Editor avanzado, pega el bloque y renombra la consulta con el nombre
//  indicado en "CONSULTA:". Crea primero los dos parámetros.
//  Credencial del origen web: Anónimo (la clave viaja en X-API-Key).
// =====================================================================

// CONSULTA: DBShieldUrl   (Parámetro de texto)
"https://31.220.88.80" meta [IsParameterQuery = true, Type = "Text", IsParameterQueryRequired = true]

// CONSULTA: DBShieldClave (Parámetro de texto; pega tu clave dbr_...)
"" meta [IsParameterQuery = true, Type = "Text", IsParameterQueryRequired = true]

// CONSULTA: fnDBShield
(ruta as text, columnas as list, tipos as list) as table =>
let
    // URL base fija + RelativePath: necesario para la actualización programada en Power BI Service.
    Filas = Json.Document(Web.Contents(DBShieldUrl, [
        RelativePath = "api/v1/reports/" & ruta,
        Headers = [#"X-API-Key" = DBShieldClave, Accept = "application/json"]
    ])),
    Tabla = if List.IsEmpty(Filas) then #table(columnas, {}) else Table.FromRecords(Filas, columnas, MissingField.UseNull),
    Tipada = Table.TransformColumnTypes(Tabla, List.Zip({columnas, tipos}))
in
    Tipada

// CONSULTA: Bloqueos
fnDBShield("bloqueos",
    {"evento_id","fecha_hora","fecha","hora","dia_semana","conexion_id","conexion","regla","categoria","usuario_bd","origen"},
    {type text, type datetimezone, type date, Int64.Type, Int64.Type, Int64.Type, type text, type text, type text, type text, type text})

// CONSULTA: ResumenDiario
fnDBShield("resumen-diario",
    {"fecha","conexion_id","conexion","regla","categoria","total"},
    {type date, Int64.Type, type text, type text, type text, Int64.Type})

// CONSULTA: Conexiones
fnDBShield("conexiones",
    {"conexion_id","conexion","motor","propietario","activa","protegida_por_proxy"},
    {Int64.Type, type text, type text, type text, type logical, type logical})

// CONSULTA: Actividad
fnDBShield("actividad",
    {"fecha_hora","fecha","accion"},
    {type datetime, type date, type text})

// CONSULTA: Cuarentena
fnDBShield("cuarentena",
    {"conexion_id","tabla","columna","registro","tipo_amenaza","hash_sha256","en_cuarentena","detectado"},
    {Int64.Type, type text, type text, type text, type text, type text, type logical, type datetime})

// CONSULTA: Calendario (tabla de fechas para filtros por mes/semana)
let
    Inicio = Date.AddDays(Date.From(DateTime.LocalNow()), -180),
    Dias = List.Dates(Inicio, 181, #duration(1,0,0,0)),
    Tabla = Table.FromList(Dias, Splitter.SplitByNothing(), {"fecha"}),
    Tipada = Table.TransformColumnTypes(Tabla, {{"fecha", type date}}),
    ConMes = Table.AddColumn(Tipada, "mes", each Date.ToText([fecha], "yyyy-MM"), type text),
    ConSemana = Table.AddColumn(ConMes, "semana", each Date.WeekOfYear([fecha]), Int64.Type)
in
    ConSemana
