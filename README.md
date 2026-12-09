# Entre Sitios · API Java

Backend Java 17 / Spring Boot de Entre Sitios: lugares privados, direcciones, categorias propias, visitas con cuatro valoraciones, rutas en coche/a pie, grupos, listas compartidas, presencias y backup administrativo.

Frontend y despliegue CasaOS: [mapa-react](https://github.com/lauraschoerken/mapa-react).

## Desarrollo

Requisitos: JDK 17 y Maven.

```powershell
mvn spring-boot:run
```

La API escucha en `http://127.0.0.1:8082/api`. H2 persiste en `data/mapa.mv.db`; no borres ese archivo. Las cinco migraciones Flyway conservan los datos anteriores. Puedes configurar `DATABASE_URL`, `DATABASE_USER` y `DATABASE_PASSWORD` para PostgreSQL.

Autenticacion por sesion HttpOnly/SameSite y CSRF. Cada operacion valida propietario o permiso compartido. Las contrasenas se almacenan con BCrypt.

## Administrador

Configura `ADMIN_EMAIL` antes del arranque. Si esa cuenta no existe, configura tambien `ADMIN_INITIAL_PASSWORD` (10-72 bytes); no hay una cuenta o contrasena publica predeterminada. El registro normal no puede reclamar el correo reservado.

La copia JSON incluye todas las tablas de datos, hashes de contrasenas y diarios privados. No esta cifrada: protege el archivo externamente. Revisa y confirma antes de combinar o reemplazar; la restauracion es transaccional y cierra todas las sesiones. Reemplazar exige conservar el administrador configurado.

La copia ZIP completa incluye `database.json` y los adjuntos en `files/`, hasta 500 MB (JSON hasta 50 MB). `GET /api/admin/backup/archive` exporta; POST multipart a `/archive/preview` o `/archive/restore` recibe `file`, y restaurar exige `mode` y `confirmation=RESTAURAR`. Se validan rutas, tamanos, formato y SHA-256 antes de instalar archivos. El JSON version 3 (18 tablas, con invitaciones) incluye metadatos de adjuntos, no sus bytes; restaurarlo exige que los archivos sigan en el servidor. Se admiten copias JSON anteriores, con iconos por defecto y sin adjuntos.

## Fotos, facturas e iconos

Cada visita admite hasta 40 archivos de 8 MB: fotos JPG/PNG y facturas JPG/PNG/PDF. Se guardan en `MEDIA_DIR` (por defecto `./data/media`), nunca en Git ni en servicios externos. Los enlaces `/api/attachments/{id}` requieren sesion y permiso de propietario, destinatario o miembro actual del grupo; los PDF se descargan, no se incrustan. Se conservan los bytes y metadatos originales.

Los endpoints de alta/edicion de visitas y de `/places/entry` admiten multipart con una parte JSON `visit` o `entry`, y partes `photos`/`receipts`. La visita, archivos y colaboracion se guardan en una transaccion; un fallo revierte los cambios y archivos nuevos. Compartir fotos y facturas requiere permisos independientes `includePhotos`/`includeReceipts`, desactivados por defecto. Las copias compartidas sobreviven a borrar la visita original; retirar la ultima referencia elimina el archivo.

Las listas aceptan `icon` de un conjunto de identificadores predefinidos. Omitirlo al renombrar conserva el icono. Las listas publicas solo exponen sitios e icono, nunca adjuntos de visitas.

## Contenedor

Imagen: `ghcr.io/lauraschoerken/mapa-java:latest`, para `linux/amd64` y `linux/arm64`. La publicacion se ejecuta tras las pruebas en `master`.

El proceso usa UID/GID 10001, puerto 8082 y `/app/data` como directorio persistente. El YAML del frontend conecta la API por una red privada y monta un volumen H2.
Ese mismo volumen conserva `/app/data/media`. No borres el volumen al actualizar.

`GET /api/health` es publico, comprueba la conexion a la base y no crea sesiones. El healthcheck del contenedor utiliza ese endpoint, no el de CSRF.

## Almacenamiento y copias del servidor

- `STORAGE_REQUIRE_MARKER=true` impide arrancar si falta `DATA_DIR`, su marca `.entre-sitios-storage` o `mapa.mv.db`, o si la base queda fuera de `DATA_DIR`. Un `MEDIA_DIR` separado debe existir, ser escribible y tener su propia marca `.entre-sitios-storage`. Una base nueva exige `ALLOW_NEW_DATABASE=true` solo en el primer arranque.
- `BACKUP_DIR` (con marca `.entre-sitios-backups`) recibe copias `entre-sitios-server-*.zip` + `.zip.sha256`. Cada copia contiene un `BACKUP TO` nativo de H2, los adjuntos del mismo instante y un manifiesto SHA-256, y se verifica antes de publicarse. Con `BACKUP_ENABLED=true` se programan con `BACKUP_CRON`/`BACKUP_ZONE` y se conservan `BACKUP_RETENTION` copias.
- `GET /api/admin/storage` (solo administrador) devuelve el estado de almacenamiento y de las copias.
- Comandos del operador: `java -jar /app/app.jar backup-now | backup-status | verify-backup <zip> [dir] | inspect-data <dir>`. Escriben JSON y salen con 0 (ok), 1 (fallo) o 2 (uso). `backup-now` y `backup-status` hablan con la API en marcha por un socket Unix local (`BACKUP_CONTROL_SOCKET`).

Guia de despliegue en el disco de 4 TB: [mapa-react/docs/GUIA-CASAOS-ALMACENAMIENTO-Y-BACKUPS.md](https://github.com/lauraschoerken/mapa-react/blob/master/docs/GUIA-CASAOS-ALMACENAMIENTO-Y-BACKUPS.md).

## Pruebas

```powershell
mvn verify -B -ntp
```

Las pruebas cubren seguridad, CSRF, aislamiento entre cuentas, direcciones y categorias, visitas y medias, migraciones, rutas y progreso, compartir, listas y revocacion, presencias precisas sin notas inventadas, importacion atomica, backup/combinacion/restauracion y rollback, comprobaciones de arranque y copias del servidor (captura con borrados simultaneos, destinos invalidos, paquetes manipulados, retencion y socket local). Los proveedores de mapas se prueban con un servidor HTTP local, sin peticiones externas. Las bases de prueba son H2 en memoria, salvo las de copias del servidor, que usan H2 en archivo en un directorio temporal.

GitHub Actions ejecuta esas pruebas, publica ambas arquitecturas y verifica las imagenes publicadas, su acceso HTTP, healthcheck sin cookies y usuario no root. La integracion completa con Nginx, datos persistentes y frontend se prueba en el repositorio `mapa-react`.
Las imagenes tambien se limitan a 20 megapixeles y 10.000 pixeles por lado para acotar el uso de memoria; no se redimensionan ni se eliminan sus metadatos.