# Entre Sitios · API Java

Backend Java 17 / Spring Boot de Entre Sitios: lugares privados, direcciones, categorias propias, visitas con cuatro valoraciones, rutas en coche/a pie, grupos, listas compartidas, presencias y backup administrativo.

Frontend y despliegue CasaOS: [mapa-react](https://github.com/lauraschoerken/mapa-react).

## Desarrollo

Requisitos: JDK 17 y Maven.

```powershell
mvn spring-boot:run
```

La API escucha en `http://127.0.0.1:8082/api`. H2 persiste en `data/mapa.mv.db`; no borres ese archivo. Las cuatro migraciones Flyway conservan los datos anteriores. Puedes configurar `DATABASE_URL`, `DATABASE_USER` y `DATABASE_PASSWORD` para PostgreSQL.

Autenticacion por sesion HttpOnly/SameSite y CSRF. Cada operacion valida propietario o permiso compartido. Las contrasenas se almacenan con BCrypt.

## Administrador

Configura `ADMIN_EMAIL` antes del arranque. Si esa cuenta no existe, configura tambien `ADMIN_INITIAL_PASSWORD` (10-72 bytes); no hay una cuenta o contrasena publica predeterminada. El registro normal no puede reclamar el correo reservado.

La copia JSON incluye todas las tablas de datos, hashes de contrasenas y diarios privados. No esta cifrada: protege el archivo externamente. Revisa y confirma antes de combinar o reemplazar; la restauracion es transaccional y cierra todas las sesiones. Reemplazar exige conservar el administrador configurado.

## Contenedor

Imagen: `ghcr.io/lauraschoerken/mapa-java:latest`, para `linux/amd64` y `linux/arm64`. La publicacion se ejecuta tras las pruebas en `master`.

El proceso usa UID/GID 10001, puerto 8082 y `/app/data` como directorio persistente. El YAML del frontend conecta la API por una red privada y monta un volumen H2.

`GET /api/health` es publico, comprueba la conexion a la base y no crea sesiones. El healthcheck del contenedor utiliza ese endpoint, no el de CSRF.

## Pruebas

```powershell
mvn verify -B -ntp
```

31 pruebas cubren seguridad, CSRF, aislamiento entre cuentas, direcciones y categorias, visitas y medias, migraciones, rutas y progreso, compartir, listas y revocacion, presencias precisas sin notas inventadas, importacion atomica, backup/combinacion/restauracion y rollback. Los proveedores de mapas se prueban con un servidor HTTP local, sin peticiones externas. Todas las bases de prueba son H2 en memoria.

GitHub Actions ejecuta esas pruebas, publica ambas arquitecturas y verifica las imagenes publicadas, su acceso HTTP, healthcheck sin cookies y usuario no root. La integracion completa con Nginx, datos persistentes y frontend se prueba en el repositorio `mapa-react`.